package com.disnana.manechan.nativeapp.attachments

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

internal data class TransactionAttachment(val name: String, val file: File, val bytes: Long)

internal class TransactionAttachmentStore(context: Context, generation: String? = null) {
    private val application = context.applicationContext
    private val root = if (generation == null) File(application.noBackupFilesDir, "transaction-attachments-v1")
    else File(File(application.noBackupFilesDir, "transaction-attachment-generations"), checkedGeneration(generation))
    private val links = File(root, "links")
    private val images = File(root, "images")

    private companion object {
        val lock = Any()
        val transactionName = Regex("[0-9a-f]{64}")
        val storedImageName = Regex("[0-9a-f]{64}\\.(jpg|png)")
        val linkName = Regex("[0-9]{13}-([0-9a-f]{64}\\.(?:jpg|png))\\.ref")
        var lastLinkStamp = 0L
        fun checkedGeneration(generation: String): String = generation.also {
            require(UUID.fromString(it).toString() == it)
        }
    }

    fun list(transactionId: String): List<TransactionAttachment> = synchronized(lock) {
        listDirectory(directoryFor(transactionId))
    }

    private fun listDirectory(directory: File): List<TransactionAttachment> =
        readLinks(directory).mapNotNull { link ->
            val body = bodyFor(link) ?: return@mapNotNull null
            val bytes = body.length()
            if (body.isFile && bytes in 1L..AttachmentMaxBytes) {
                TransactionAttachment(link.name, body, bytes)
            } else null
        }.sortedByDescending { it.name }

    /** Only a committed ledger transaction may be supplied by the caller. */
    fun save(transactionId: String, sourceUri: Uri): TransactionAttachment = synchronized(lock) {
        require(sourceUri.scheme == "content")
        val directory = directoryFor(transactionId)
        val existing = readLinks(directory)
        if (existing.size >= AttachmentLimit) throw AttachmentException("画像は1件の取引につき4枚まで追加できます。")

        val source = File.createTempFile("attachment-source-", null, application.cacheDir)
        try {
            application.contentResolver.openInputStream(sourceUri)?.use { input ->
                source.outputStream().buffered().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var bytes = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        bytes += read
                        if (bytes > AttachmentSourceLimit) throw AttachmentException("32 MiB以下の画像を選んでください。")
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw AttachmentException("選んだ画像を読み取れませんでした。")

            ensureDirectory(images)
            val encoded = File.createTempFile(".writing-", ".tmp", images)
            try {
                val format = compressAttachment(source, encoded, AttachmentCompressionSettings.load(application))
                val bodyName = encoded.inputStream().buffered().use(::digest) + "." + format.extension
                val body = File(images, bodyName)
                val existingLink = existing.firstOrNull { bodyFor(it) == body }
                if (!body.isFile || body.length() !in 1L..AttachmentMaxBytes) {
                    java.io.FileOutputStream(encoded, true).use { it.fd.sync() }
                    if (!encoded.renameTo(body)) throw IOException("Unable to commit attachment data")
                }
                if (existingLink != null) return@synchronized TransactionAttachment(existingLink.name, body, body.length())

                val link = createLink(directory, bodyName)
                return@synchronized TransactionAttachment(link.name, body, body.length())
            } finally {
                encoded.delete()
            }
        } finally {
            source.delete()
        }
    }

    fun remove(transactionId: String, name: String): Unit = synchronized(lock) {
        require(linkName.matches(name))
        val directory = directoryFor(transactionId)
        val link = File(directory, name)
        val image = bodyFor(link)
        if (link.exists() && !link.delete()) throw IOException("Unable to remove attachment reference")
        directory.delete() // Java only removes empty directories.
        if (image != null && image.isFile && referencedBodies()?.contains(image.name) == false) image.delete()
    }

    fun export(transactionId: String, name: String, destination: Uri): Unit = synchronized(lock) {
        require(destination.scheme == "content")
        val attachment = list(transactionId).firstOrNull { it.name == name }
            ?: throw AttachmentException("この添付画像は見つかりませんでした。")
        application.contentResolver.openOutputStream(destination, "wt")?.use { output ->
            attachment.file.inputStream().use { input -> input.copyTo(output) }
        } ?: throw AttachmentException("選んだ場所に画像を保存できませんでした。")
    }

    fun prepareBackup(transactionIds: Set<String>): List<AttachmentBackupPart> = synchronized(lock) {
        val directories = transactionDirectories()?.associateByTo(HashMap()) { it.name }
            ?: throw IOException("Unable to read attachment directories")
        val unique = LinkedHashMap<File, MutableList<String>>()
        for (id in transactionIds) {
            if (directories.isEmpty()) break
            val directory = directories.remove(transactionDirectoryName(id)) ?: continue
            for (attachment in listDirectory(directory).asReversed()) {
                unique.getOrPut(attachment.file, ::mutableListOf).add(id)
            }
        }
        val entries = unique.map { (file, ids) ->
            val type = AttachmentBackupFormat.bodyType(file)
            AttachmentBackupEntry(ids, file.length().toInt(), type, file, file.nameWithoutExtension)
        }
        AttachmentBackupFormat.prepareParts(entries)
    }

    fun writeBackup(part: AttachmentBackupPart, destination: OutputStream): Unit = synchronized(lock) {
        AttachmentBackupFormat.write(part, destination)
    }

    fun stageBackup(source: InputStream, transactionIds: Set<String>): StagedAttachmentBackup {
        val directory = Files.createTempDirectory(application.cacheDir.toPath(), "attachment-restore-").toFile()
        try {
            return AttachmentBackupFormat.stage(source, transactionIds, directory)
        } catch (exception: Exception) {
            directory.deleteRecursively()
            throw exception
        }
    }

    fun restoreBackup(staged: StagedAttachmentBackup, transactionIds: Set<String>): AttachmentRestoreResult = synchronized(lock) {
        val created = mutableListOf<File>()
        val linkedBodies = HashMap<String, MutableSet<String>>()
        val repairs = LinkedHashMap<String, AttachmentBackupEntry>()
        val additions = ArrayList<Pair<String, String>>()
        var incomingLinks = 0
        for (entry in staged.entries) {
            val name = "${entry.sha256}.${AttachmentBackupFormat.extension(entry.type)}"
            AttachmentBackupFormat.verify(entry)
            repairs.putIfAbsent(name, entry)
            for (id in entry.transactionIds) {
                if (id !in transactionIds) AttachmentBackupFormat.missingTransactions()
                incomingLinks++
                val linked = linkedBodies.getOrPut(id) {
                    readLinks(directoryFor(id)).mapNotNull { bodyFor(it)?.name }.toMutableSet()
                }
                if (name in linked) continue
                if (linked.size >= AttachmentLimit) AttachmentBackupFormat.tooManyForTransaction()
                linked += name
                additions += id to name
            }
        }

        val newBodies = mutableListOf<File>()
        try {
            ensureDirectory(images)
            for ((name, entry) in repairs) {
                val body = File(images, name)
                val present = body.isFile
                val valid = present && body.length() == entry.bytes.toLong() &&
                    body.inputStream().buffered().use(::digest) == entry.sha256
                if (valid) continue
                val encoded = File.createTempFile(".writing-", ".tmp", images)
                try {
                    java.io.FileOutputStream(encoded).use { output ->
                        AttachmentBackupFormat.verify(entry, output)
                        output.fd.sync()
                    }
                    if (!encoded.renameTo(body)) throw IOException("Unable to commit restored attachment data")
                    if (!present) newBodies += body
                } finally {
                    encoded.delete()
                }
            }
            for ((id, name) in additions) created += createLink(directoryFor(id), name)
        } catch (exception: Exception) {
            created.asReversed().forEach { it.delete() }
            val retained = runCatching { referencedBodies() }.getOrNull()
            if (retained != null) newBodies.filter { it.name !in retained }.forEach { it.delete() }
            throw exception
        }
        AttachmentRestoreResult(created.size, incomingLinks - created.size)
    }

    fun removeTransaction(transactionId: String): Unit = synchronized(lock) {
        val directory = directoryFor(transactionId)
        val removed = readLinks(directory).mapNotNull(::bodyFor)
        removeReferences(directory)
        val retained = referencedBodies() ?: return@synchronized
        removed.filter { it.name !in retained }.forEach { it.delete() }
    }

    /** Call against the complete transaction set after restoring or clearing the ledger. */
    fun pruneTransactions(activeTransactionIds: Set<String>): Unit = synchronized(lock) {
        val activeDirectories = activeTransactionIds.mapTo(HashSet(), ::transactionDirectoryName)
        val directories = transactionDirectories() ?: return@synchronized
        directories.filter { it.name !in activeDirectories }.forEach(::removeReferences)
        val retained = referencedBodies() ?: return@synchronized
        images.listFiles()?.filter {
            it.isFile && ((storedImageName.matches(it.name) && it.name !in retained) ||
                (it.name.startsWith(".writing-") && it.name.endsWith(".tmp")))
        }?.forEach { it.delete() }
    }

    private fun directoryFor(id: String): File = File(links, transactionDirectoryName(id))

    private fun transactionDirectoryName(id: String): String {
        require(id.isNotEmpty())
        val hasher = MessageDigest.getInstance("SHA-256")
        val utf8 = id.toByteArray(Charsets.UTF_8)
        if (utf8.toString(Charsets.UTF_8) == id) return digestHex(hasher.digest(utf8))
        // Preserve escaped lone surrogate IDs without colliding with a valid UTF-8 identifier.
        val raw = java.nio.ByteBuffer.allocate(1 + id.length * 2).put(0xff.toByte())
        for (character in id) raw.putChar(character)
        return digestHex(hasher.digest(raw.array()))
    }

    private fun readLinks(directory: File): List<File> {
        if (!directory.exists()) return emptyList()
        val children = directory.listFiles() ?: throw IOException("Unable to read attachment references")
        return children.filter { it.isFile && linkName.matches(it.name) }
    }

    private fun bodyFor(link: File): File? =
        linkName.matchEntire(link.name)?.groupValues?.get(1)?.let { File(images, it) }

    private fun createLink(directory: File, name: String): File {
        ensureDirectory(directory)
        val latest = readLinks(directory).maxOfOrNull { it.name.substringBefore('-').toLong() } ?: 0L
        lastLinkStamp = maxOf(System.currentTimeMillis(), latest + 1, lastLinkStamp + 1)
        val stamp = lastLinkStamp.toString().padStart(13, '0')
        val link = File(directory, "$stamp-$name.ref")
        // An empty reference file commits a link, with its name carrying the complete content address.
        if (!link.createNewFile()) throw IOException("Unable to commit attachment reference")
        return link
    }

    private fun removeReferences(directory: File) {
        for (reference in readLinks(directory)) {
            if (!reference.delete()) throw IOException("Unable to remove attachment reference")
        }
        directory.delete()
    }

    private fun transactionDirectories(): List<File>? =
        if (!links.exists()) emptyList()
        else links.listFiles()?.filter { it.isDirectory && transactionName.matches(it.name) }

    private fun referencedBodies(): Set<String>? {
        val directories = transactionDirectories() ?: return null
        val retained = HashSet<String>()
        for (directory in directories) {
            for (reference in readLinks(directory)) bodyFor(reference)?.let { retained.add(it.name) }
        }
        return retained
    }

    private fun ensureDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Unable to create attachment directory")
    }

    private fun digest(input: InputStream): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            hash.update(buffer, 0, count)
        }
        return digestHex(hash.digest())
    }
}
