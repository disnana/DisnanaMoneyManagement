package com.disnana.manechan.nativeapp.attachments

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

private const val ManifestLimit = 1024 * 1024
private const val ImageLimit = 1024
private const val LinkLimit = 4096
private const val BodyLimit = 128L * 1024 * 1024
private const val DigestBytes = 32
private const val ChunkBytes = 256 * 1024
private val MagicV2 = "DMMIMG2\n".toByteArray(Charsets.US_ASCII)

internal data class AttachmentBackupEntry(
    val transactionIds: List<String>,
    val bytes: Int,
    val type: String,
    val file: File,
    val sha256: String,
)

internal class AttachmentBackupPart internal constructor(val entries: List<AttachmentBackupEntry>) {
    val linkCount: Int get() = entries.sumOf { it.transactionIds.size }
}

internal class StagedAttachmentBackup internal constructor(
    internal val directory: File,
    internal val entries: List<AttachmentBackupEntry>,
) : Closeable {
    val imageCount: Int get() = entries.size
    val linkCount: Int get() = entries.sumOf { it.transactionIds.size }
    override fun close() {
        directory.deleteRecursively()
    }
}

internal data class AttachmentRestoreResult(val added: Int, val skipped: Int)

private data class ManifestAsset(val transactionIds: List<String>, val bytes: Int, val type: String)

internal object AttachmentBackupFormat {
    private fun malformed(): Nothing = throw AttachmentException("添付画像バックアップの形式が正しくありません。")

    fun prepareParts(entries: List<AttachmentBackupEntry>): List<AttachmentBackupPart> {
        if (entries.isEmpty()) throw AttachmentException("バックアップできる添付画像がありません。")
        val parts = mutableListOf<AttachmentBackupPart>()
        val current = mutableListOf<AttachmentBackupEntry>()
        var metadataBytes = 2
        var totalBytes = 0L
        var linkCount = 0

        fun sealPart() {
            parts += AttachmentBackupPart(current.toList())
            current.clear()
            metadataBytes = 2
            totalBytes = 0
            linkCount = 0
        }

        val counts = HashMap<String, Int>()
        for (entry in entries) {
            validateAssetInfo(entry.bytes, entry.type)
            val emptyAssetLength = assetJson(entry.copy(transactionIds = emptyList())).length
            val assigned = mutableListOf<String>()
            fun sealEntry() {
                if (assigned.isEmpty()) return
                current += entry.copy(transactionIds = assigned.toList())
                assigned.clear()
            }
            for (id in entry.transactionIds) {
                validateId(id)
                counts[id] = (counts[id] ?: 0) + 1
                if (counts.getValue(id) > AttachmentLimit) tooManyForTransaction()
                val idLength = asciiJsonString(id).length
                val additionalMetadata = idLength + if (assigned.isEmpty()) {
                    emptyAssetLength + if (current.isEmpty()) 0 else 1
                } else 1
                val newAsset = assigned.isEmpty()
                if (linkCount == LinkLimit || metadataBytes + additionalMetadata > ManifestLimit ||
                    (newAsset && (current.size == ImageLimit || totalBytes + entry.bytes > BodyLimit))
                ) {
                    sealEntry()
                    sealPart()
                }
                if (assigned.isEmpty()) {
                    metadataBytes += emptyAssetLength + if (current.isEmpty()) 0 else 1
                    totalBytes += entry.bytes
                }
                metadataBytes += idLength + if (assigned.isEmpty()) 0 else 1
                assigned += id
                linkCount++
            }
            sealEntry()
        }
        if (current.isNotEmpty()) sealPart()
        if (parts.isEmpty()) malformed()
        return parts
    }

    fun write(part: AttachmentBackupPart, destination: OutputStream) {
        val manifest = part.entries.joinToString(separator = ",", prefix = "[", postfix = "]", transform = ::assetJson)
            .toByteArray(Charsets.US_ASCII)
        if (manifest.size !in 2..ManifestLimit) malformed()
        // Revalidate the selected part even when parts were prepared before Android opened the file picker.
        parseManifest(manifest, 2)
        val prefix = ByteBuffer.allocate(12).put(MagicV2).putInt(manifest.size).array()
        val digest = MessageDigest.getInstance("SHA-256")
        fun emit(bytes: ByteArray, count: Int = bytes.size) {
            destination.write(bytes, 0, count)
            digest.update(bytes, 0, count)
        }
        emit(prefix)
        emit(manifest)
        for (entry in part.entries) {
            val bodyDigest = MessageDigest.getInstance("SHA-256")
            entry.file.inputStream().buffered().use { source ->
                val input = DataInputStream(source)
                transfer(input, entry.bytes, entry.type) { block, count ->
                    emit(block, count)
                    bodyDigest.update(block, 0, count)
                }
                if (input.read() != -1 || digestHex(bodyDigest.digest()) != entry.sha256) changedBody()
            }
        }
        destination.write(digest.digest())
    }

    fun stage(source: InputStream, transactionIds: Set<String>, directory: File): StagedAttachmentBackup {
        try {
            val input = DataInputStream(source)
            val prefix = ByteArray(12).also(input::readFully)
            val version = when (prefix[6].toInt()) {
                49 -> 1
                50 -> 2
                else -> malformed()
            }
            if (!MagicV2.indices.all { it == 6 || prefix[it] == MagicV2[it] }) malformed()
            val length = ByteBuffer.wrap(prefix, 8, 4).int
            if (length !in 2..ManifestLimit) malformed()
            val rawManifest = ByteArray(length).also(input::readFully)
            val manifest = parseManifest(rawManifest, version)
            if (manifest.any { asset -> asset.transactionIds.any { it !in transactionIds } }) missingTransactions()
            val archiveDigest = MessageDigest.getInstance("SHA-256").apply { update(prefix); update(rawManifest) }
            val entries = manifest.mapIndexed { index, asset ->
                val file = File(directory, "$index.${extension(asset.type)}")
                val bodyDigest = MessageDigest.getInstance("SHA-256")
                file.outputStream().buffered().use { output ->
                    transfer(input, asset.bytes, asset.type) { block, count ->
                        output.write(block, 0, count)
                        bodyDigest.update(block, 0, count)
                        archiveDigest.update(block, 0, count)
                    }
                }
                AttachmentBackupEntry(asset.transactionIds, asset.bytes, asset.type, file, digestHex(bodyDigest.digest()))
            }
            val expected = ByteArray(DigestBytes).also(input::readFully)
            if (!MessageDigest.isEqual(archiveDigest.digest(), expected) || input.read() != -1) {
                throw AttachmentException("バックアップが破損しているか、内容が変更されています。")
            }
            return StagedAttachmentBackup(directory, entries)
        } catch (_: EOFException) {
            throw AttachmentException("バックアップのデータが途中で途切れています。")
        }
    }

    fun bodyType(file: File): String {
        if (file.length() !in 8L..AttachmentMaxBytes) malformed()
        return DataInputStream(file.inputStream()).use { input ->
            mimeType(ByteArray(8).also(input::readFully)) ?: malformed()
        }
    }

    fun verify(entry: AttachmentBackupEntry, copyTo: OutputStream? = null) {
        val digest = MessageDigest.getInstance("SHA-256")
        DataInputStream(entry.file.inputStream().buffered()).use { input ->
            transfer(input, entry.bytes, entry.type) { block, length ->
                digest.update(block, 0, length)
                copyTo?.write(block, 0, length)
            }
            if (input.read() != -1 || digestHex(digest.digest()) != entry.sha256) changedBody()
        }
    }

    private fun transfer(input: DataInputStream, length: Int, mime: String, consume: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(minOf(ChunkBytes, length))
        var remaining = length
        while (remaining > 0) {
            val count = minOf(buffer.size, remaining)
            input.readFully(buffer, 0, count)
            if (remaining == length && mimeType(buffer) != mime) {
                throw AttachmentException("画像の形式がバックアップの情報と一致しません。")
            }
            consume(buffer, count)
            remaining -= count
        }
    }

    private fun mimeType(bytes: ByteArray): String? = when {
        bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> "image/jpeg"
        PngSignature.indices.all { bytes[it] == PngSignature[it] } -> "image/png"
        else -> null
    }

    fun extension(type: String): String = if (type == "image/png") "png" else "jpg"

    private fun parseManifest(raw: ByteArray, version: Int): List<ManifestAsset> {
        validateJsonShape(raw)
        val array = try {
            val parser = JSONTokener(raw.toString(Charsets.US_ASCII))
            val parsed = parser.nextValue()
            if (parser.nextClean() != '\u0000') malformed()
            parsed as? JSONArray ?: malformed()
        } catch (_: org.json.JSONException) {
            malformed()
        }
        if (array.length() !in 1..ImageLimit) malformed()
        val counts = HashMap<String, Int>()
        var links = 0
        var allBytes = 0L
        return List(array.length()) { index ->
            val value = array.opt(index) as? JSONObject ?: malformed()
            val type = value.opt("type") as? String ?: malformed()
            val number = (value.opt("bytes") as? Number)?.toDouble() ?: malformed()
            val bytes = number.toInt()
            if (number != bytes.toDouble()) malformed()
            validateAssetInfo(bytes, type)
            val ids = if (version == 1) {
                listOf(value.opt("transactionId") as? String ?: malformed())
            } else {
                val member = value.opt("transactionIds") as? JSONArray ?: malformed()
                if (member.length() !in 1..(LinkLimit - links)) malformed()
                List(member.length()) { member.opt(it) as? String ?: malformed() }
            }
            links += ids.size
            allBytes += bytes
            if (links > LinkLimit || allBytes > BodyLimit || ids.size != ids.toSet().size) malformed()
            for (id in ids) {
                validateId(id)
                counts[id] = (counts[id] ?: 0) + 1
                if (counts.getValue(id) > AttachmentLimit) tooManyForTransaction()
            }
            ManifestAsset(ids, bytes, type)
        }
    }

    private fun validateJsonShape(raw: ByteArray) {
        var depth = 0
        var inString = false
        var escape = false
        for (byte in raw) {
            if (byte < 0 || byte == 0.toByte()) malformed()
            val character = byte.toInt().toChar()
            if (inString) {
                if (escape) escape = false
                else if (character == '\\') escape = true
                else if (character == '"') inString = false
                else if (character.code < 32) malformed()
            } else {
                when (character) {
                    '"' -> inString = true
                    '[', '{' -> if (++depth > 8) malformed()
                    ']', '}' -> if (--depth < 0) malformed()
                    // The Android platform parser accepts JavaScript-style comments and alternate separators.
                    '/', '#', ';', '\'', '=', '\\' -> malformed()
                }
            }
        }
        if (depth != 0 || inString) malformed()
    }

    private fun validateAssetInfo(bytes: Int, type: String) {
        if (bytes.toLong() !in 8L..AttachmentMaxBytes || type != "image/jpeg" && type != "image/png") malformed()
    }

    private fun validateId(id: String) {
        if (id.length !in 1..1024) malformed()
    }

    fun tooManyForTransaction(): Nothing =
        throw AttachmentException("上限を超える取引があります。復元前にその取引の添付画像を確認してください。")

    fun missingTransactions(): Nothing =
        throw AttachmentException("対応する取引が見つかりません。同じ家計データのJSONを先に復元してください。")

    private fun changedBody(): Nothing =
        throw AttachmentException("添付画像の内容が変更されました。もう一度お試しください。")

    private fun assetJson(entry: AttachmentBackupEntry): String =
        "{\"transactionIds\":[${entry.transactionIds.joinToString(",") { asciiJsonString(it) }}]," +
            "\"bytes\":${entry.bytes},\"type\":${asciiJsonString(entry.type)}}"

    private fun asciiJsonString(value: String): String = buildString {
        append('"')
        for (character in value) {
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                in '\u0000'..'\u001f', in '\u007f'..'\uffff' ->
                    append("\\u").append(character.code.toString(16).padStart(4, '0'))
                else -> append(character)
            }
        }
        append('"')
    }
}

internal fun digestHex(bytes: ByteArray): String {
    val digits = "0123456789abcdef"
    return buildString(bytes.size * 2) {
        for (byte in bytes) {
            val number = byte.toInt() and 0xff
            append(digits[number shr 4])
            append(digits[number and 0x0f])
        }
    }
}
