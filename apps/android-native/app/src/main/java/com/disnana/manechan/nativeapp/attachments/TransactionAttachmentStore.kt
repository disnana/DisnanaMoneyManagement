package com.disnana.manechan.nativeapp.attachments

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal data class TransactionAttachment(val name: String, val file: File, val bytes: Long)

internal class TransactionAttachmentStore(context: Context) {
    private val application = context.applicationContext
    private val root = File(application.noBackupFilesDir, "transaction-attachments-v1")
    private val links = File(root, "links")
    private val images = File(root, "images")

    private companion object {
        val lock = Any()
        val transactionName = Regex("[0-9a-f]{64}")
        val storedImageName = Regex("[0-9a-f]{64}\\.(jpg|png)")
        val linkName = Regex("[0-9]{13}-([0-9a-f]{64}\\.(?:jpg|png))\\.ref")
        val hex = "0123456789abcdef"
    }

    fun list(transactionId: String): List<TransactionAttachment> = synchronized(lock) {
        readLinks(directoryFor(transactionId)).mapNotNull { link ->
            val body = bodyFor(link) ?: return@mapNotNull null
            val bytes = body.length()
            if (body.isFile && bytes in 1L..AttachmentMaxBytes) {
                TransactionAttachment(link.name, body, bytes)
            } else null
        }.sortedByDescending { it.name }
    }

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

                ensureDirectory(directory)
                val name = "${System.currentTimeMillis().toString().padStart(13, '0')}-$bodyName.ref"
                val link = File(directory, name)
                // An empty reference file is the commit marker. Its name contains the complete content address.
                if (!link.createNewFile()) throw IOException("Unable to commit attachment reference")
                return@synchronized TransactionAttachment(name, body, body.length())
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
        require(id.isNotBlank())
        return id.byteInputStream(Charsets.UTF_8).use(::digest)
    }

    private fun readLinks(directory: File): List<File> {
        if (!directory.exists()) return emptyList()
        val children = directory.listFiles() ?: throw IOException("Unable to read attachment references")
        return children.filter { it.isFile && linkName.matches(it.name) }
    }

    private fun bodyFor(link: File): File? =
        linkName.matchEntire(link.name)?.groupValues?.get(1)?.let { File(images, it) }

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
        return buildString(64) {
            for (byte in hash.digest()) {
                val value = byte.toInt() and 0xff
                append(hex[value shr 4])
                append(hex[value and 0x0f])
            }
        }
    }
}
