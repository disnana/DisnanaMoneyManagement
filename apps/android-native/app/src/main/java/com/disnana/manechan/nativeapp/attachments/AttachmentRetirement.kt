package com.disnana.manechan.nativeapp.attachments

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.disnana.manechan.nativeapp.data.FinanceRepository
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** All attachment screens live in the default process. A cold process starts with no old file readers. */
internal object AttachmentRetirement {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captured = false

    /** Call on the IO executor before handing a loaded ledger to any screen. */
    @Synchronized
    fun start(context: Context, repository: FinanceRepository, loaded: Boolean) {
        if (captured) return
        captured = true
        if (!loaded) return
        val candidates = runCatching { repository.retiredAttachmentGenerations() }.getOrNull().orEmpty()
        if (candidates.isEmpty()) return
        val application = context.applicationContext
        scope.launch {
            val parent = runCatching {
                File(application.noBackupFilesDir.canonicalFile, attachmentGenerationDirectory).toPath()
            }.getOrNull() ?: return@launch
            FinanceRepository(application).use { maintenance ->
                for (generation in candidates) {
                    runCatching {
                        if (!maintenance.canReclaimAttachments(generation)) return@runCatching
                        val removed = runCatching {
                            removeRetiredAttachmentDirectory(parent, generation, 2_048, ::syncDirectory)
                        }.getOrDefault(false)
                        maintenance.finishAttachmentReclamation(generation, removed)
                    }
                }
            }
        }
    }

    private fun syncDirectory(path: Path) {
        val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
        val descriptor = Os.open(path.toString(), flags, 0)
        try {
            check(OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode))
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }
}
