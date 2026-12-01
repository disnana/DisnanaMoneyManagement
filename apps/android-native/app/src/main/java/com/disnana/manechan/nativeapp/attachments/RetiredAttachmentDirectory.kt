package com.disnana.manechan.nativeapp.attachments

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

internal const val attachmentGenerationDirectory = "transaction-attachment-generations"

/** A bounded run may leave a partially removed generation for the next process. */
internal fun removeRetiredAttachmentDirectory(
    parent: Path, generation: String, maxEntries: Int, syncParent: (Path) -> Unit,
): Boolean {
    require(UUID.fromString(generation).toString() == generation && maxEntries > 0)
    val root = parent.toAbsolutePath().normalize()
    val rootAttributes = attributes(root) ?: return true
    if (!rootAttributes.isDirectory) return false

    val candidate = root.resolve(generation)
    val candidateAttributes = attributes(candidate)
    if (candidateAttributes != null) {
        if (!candidateAttributes.isDirectory) return false
        var entries = 0
        var finished = true
        Files.walkFileTree(candidate, object : SimpleFileVisitor<Path>() {
            private fun stop(): FileVisitResult {
                finished = false
                return FileVisitResult.TERMINATE
            }

            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (++entries > maxEntries || candidate.relativize(dir).nameCount > 6) return stop()
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (++entries > maxEntries || !attrs.isRegularFile) return stop()
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
        if (!finished) return false
    }
    syncParent(root)
    return true
}

private fun attributes(path: Path): BasicFileAttributes? = try {
    Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
} catch (_: NoSuchFileException) {
    null
}
