package com.disnana.manechan.nativeapp.attachments

import java.io.IOException
import java.nio.file.Files
import java.util.UUID

fun main() {
    val temp = Files.createTempDirectory("retired-attachment-test")
    try {
        val parent = temp.resolve("generations")
        val oldId = UUID.randomUUID().toString()
        val activeId = UUID.randomUUID().toString()
        val unknownId = UUID.randomUUID().toString()
        val old = parent.resolve(oldId)
        val active = parent.resolve(activeId)
        val untracked = parent.resolve(unknownId)
        val legacy = temp.resolve("transaction-attachments-v1")
        val sentinel = temp.resolve("outside")
        for (path in listOf(old, active, untracked, legacy, sentinel)) {
            Files.createDirectories(path)
            Files.writeString(path.resolve("proof"), path.fileName.toString())
        }
        repeat(3) { Files.writeString(old.resolve("body-$it"), "synthetic") }
        var syncs = 0
        fun sync(path: java.nio.file.Path) { check(path == parent); syncs++ }

        check(!removeRetiredAttachmentDirectory(parent, oldId, 2, ::sync))
        check(Files.isDirectory(old) && syncs == 0)
        Files.createSymbolicLink(old.resolve("would-escape"), sentinel)
        check(!removeRetiredAttachmentDirectory(parent, oldId, 20, ::sync))
        check(Files.readString(sentinel.resolve("proof")) == "outside" && syncs == 0)
        Files.delete(old.resolve("would-escape"))
        check(removeRetiredAttachmentDirectory(parent, oldId, 20, ::sync))
        check(Files.notExists(old) && syncs == 1)
        check(removeRetiredAttachmentDirectory(parent, oldId, 20, ::sync) && syncs == 2)

        val target = parent.resolve(oldId)
        Files.createSymbolicLink(target, sentinel)
        check(!removeRetiredAttachmentDirectory(parent, oldId, 20, ::sync))
        check(Files.isSymbolicLink(target))
        check(runCatching { removeRetiredAttachmentDirectory(parent, "../active", 20, ::sync) }.isFailure)
        val fakeParent = temp.resolve("redirected-parent")
        Files.createSymbolicLink(fakeParent, parent)
        check(!removeRetiredAttachmentDirectory(fakeParent, activeId, 20, ::sync))
        check(runCatching {
            Files.delete(target)
            removeRetiredAttachmentDirectory(parent, oldId, 20) { throw IOException("synthetic fsync failure") }
        }.exceptionOrNull() is IOException)
        for (path in listOf(active, untracked, legacy, sentinel)) {
            check(Files.readString(path.resolve("proof")) == path.fileName.toString())
        }
        println("PASS bounded deletion, retry, validated path, symlink refusal, sync failure and unrelated files")
    } finally {
        temp.toFile().deleteRecursively()
    }
}
