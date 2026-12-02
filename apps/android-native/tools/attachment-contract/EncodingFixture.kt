package com.disnana.manechan.nativeapp.attachments

import java.io.File
import java.io.IOException
import java.security.MessageDigest

fun main() {
    val candidate = File.createTempFile("mane-attachment-encoding-", ".tmp")
    try {
        val expected = byteArrayOf(2, 3, 4, 17)
        val digest = encodeAttachmentCandidate(candidate) { output ->
            output.write(byteArrayOf(0, 1, 2, 3, 4, 5), 2, 3)
            output.write(17)
            // Keep these writes below the buffer size to exercise close-time flushing.
            true
        }
        check(candidate.readBytes().contentEquals(expected))
        check(digest?.contentEquals(MessageDigest.getInstance("SHA-256").digest(expected)) == true)

        check(encodeAttachmentCandidate(candidate) { output ->
            output.write(byteArrayOf(10, 11, 12))
            false
        } == null)
        val interrupted = runCatching {
            encodeAttachmentCandidate(candidate) { output ->
                output.write(99)
                throw IOException("synthetic write failure")
            }
        }
        check(interrupted.exceptionOrNull() is IOException)
        check(encodeAttachmentCandidate(candidate) { true } == null)
        check(encodeAttachmentCandidate(candidate) { output ->
            val block = ByteArray(8 * 1024)
            repeat((AttachmentMaxBytes / block.size).toInt()) { output.write(block) }
            output.write(1)
            true
        } == null)

        val next = encodeAttachmentCandidate(candidate) { output ->
            output.write(42)
            true
        }
        check(candidate.readBytes().contentEquals(byteArrayOf(42)))
        check(next?.contentEquals(MessageDigest.getInstance("SHA-256").digest(byteArrayOf(42))) == true)
        println("PASS attachment output digest matches persisted bytes and excludes failed candidates")
    } finally {
        candidate.delete()
    }
}
