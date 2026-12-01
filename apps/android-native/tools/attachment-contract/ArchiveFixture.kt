package com.disnana.manechan.nativeapp.attachments

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

fun main(args: Array<String>) {
    val fixture = File(args[0])
    val firstId = File(fixture, "id.txt").readText()
    val ids = setOf(firstId, "second")
    fun stage(name: String, allowedIds: Set<String> = ids): StagedAttachmentBackup {
        val directory = Files.createTempDirectory(fixture.toPath(), "staged-").toFile()
        return try {
            File(fixture, name).inputStream().use { AttachmentBackupFormat.stage(it, allowedIds, directory) }
        } catch (exception: Exception) {
            directory.deleteRecursively()
            throw exception
        }
    }
    stage("v1.dmmimages").use {
        check(it.linkCount == 1 && it.entries.single().transactionIds == listOf(firstId))
        AttachmentBackupFormat.verify(it.entries.single())
    }
    stage("v2.dmmimages").use {
        check(it.linkCount == 2 && it.entries.single().transactionIds == ids.toList())
        val part = AttachmentBackupFormat.prepareParts(it.entries).single()
        val result = ByteArrayOutputStream().apply { AttachmentBackupFormat.write(part, this) }.toByteArray()
        check(result.contentEquals(File(fixture, "v2.dmmimages").readBytes()))
        val large = it.entries.single().copy(transactionIds = (0..4096).map { id -> id.toString() })
        val split = AttachmentBackupFormat.prepareParts(listOf(large))
        check(split.map { it.linkCount } == listOf(4096, 1))
        val highMetadata = large.copy(transactionIds = (0..1000).map { "😸".repeat(300) + it })
        val metadataSplit = AttachmentBackupFormat.prepareParts(listOf(highMetadata))
        check(metadataSplit.size > 1 && metadataSplit.sumOf { it.linkCount } == highMetadata.transactionIds.size)
        for (metadataPart in metadataSplit) AttachmentBackupFormat.write(metadataPart, ByteArrayOutputStream())
        val imageSplit = AttachmentBackupFormat.prepareParts(List(1025) { index -> large.copy(transactionIds = listOf("$index")) })
        check(imageSplit.map { it.entries.size } == listOf(1024, 1))
        val fullImage = large.copy(bytes = AttachmentMaxBytes.toInt())
        val sizeSplit = AttachmentBackupFormat.prepareParts(List(17) { index -> fullImage.copy(transactionIds = listOf("$index")) })
        check(sizeSplit.map { it.entries.size } == listOf(16, 1))
    }
    for (name in listOf("bad-digest", "truncated", "trailing")) {
        check(runCatching { stage("$name.dmmimages") }.exceptionOrNull() is AttachmentException)
    }
    check(runCatching { stage("v2.dmmimages", setOf(firstId)) }.exceptionOrNull() is AttachmentException)
    println("PASS: Expo v1 import, byte-identical Expo v2, digest/trailing/truncation, ownership validation, and all four partition limits")
}
