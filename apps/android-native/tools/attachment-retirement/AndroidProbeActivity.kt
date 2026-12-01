package dev.dmm.attachmentretirementqa

import android.app.Activity
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import com.disnana.manechan.nativeapp.attachments.AttachmentRetirement
import com.disnana.manechan.nativeapp.attachments.attachmentGenerationDirectory
import com.disnana.manechan.nativeapp.data.FinanceRepository
import java.io.File

class AndroidProbeActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        check(packageName == "dev.dmm.attachmentretirementqa")
        val phase = intent.getStringExtra("phase")
        Thread {
            try {
                FinanceRepository(applicationContext).use { repo ->
                    when (phase) {
                        "prepare" -> prepare(repo)
                        "verify" -> verify(repo)
                        else -> error("Use prepare or verify")
                    }
                }
                Log.i(tag, "PASS $phase")
            } catch (error: Exception) {
                Log.e(tag, "FAIL $phase", error)
            }
        }.start()
    }

    private val marker get() = File(filesDir, "probe-generations")
    private val parent get() = File(noBackupFilesDir, attachmentGenerationDirectory)
    private val legacy get() = File(noBackupFilesDir, "transaction-attachments-v1")
    private val untracked get() = File(parent, "8bbe436e-aa9c-4d98-ab0a-bbeb786d03cb")

    private fun prepare(repo: FinanceRepository) {
        check(!marker.exists())
        repo.load()
        AttachmentRetirement.start(applicationContext, repo, loaded = true)
        repo.reset()
        val old = checkNotNull(repo.attachmentGeneration())
        putProof(File(parent, old))
        repo.reset()
        val active = checkNotNull(repo.attachmentGeneration())
        check(active != old)
        putProof(File(parent, active))
        putProof(legacy)
        putProof(untracked)
        check(repo.retiredAttachmentGenerations() == listOf(old))

        val db = File(filesDir, "SQLite/dmm-finance.db")
        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("""
                CREATE TRIGGER fail_generation_probe BEFORE INSERT ON native_attachment_generation BEGIN
                    SELECT RAISE(ABORT, 'synthetic rotation failure');
                END
            """.trimIndent())
        }
        check(runCatching { repo.reset() }.exceptionOrNull() is SQLiteConstraintException)
        check(repo.attachmentGeneration() == active && repo.retiredAttachmentGenerations() == listOf(old))
        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TRIGGER fail_generation_probe")
        }

        AttachmentRetirement.start(applicationContext, repo, loaded = true)
        check(keptProof(File(parent, old)))
        marker.writeText("$old\n$active\n")
    }

    private fun verify(repo: FinanceRepository) {
        val (old, active) = marker.readLines()
        repo.load()
        check(repo.retiredAttachmentGenerations() == listOf(old))
        check(keptProof(File(parent, old)))
        AttachmentRetirement.start(applicationContext, repo, loaded = true)
        val until = SystemClock.elapsedRealtime() + 30_000L
        while (repo.retiredAttachmentGenerations().isNotEmpty() && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(250)
        }
        check(repo.retiredAttachmentGenerations().isEmpty())
        check(!File(parent, old).exists())
        check(repo.attachmentGeneration() == active && keptProof(File(parent, active)))
        check(keptProof(legacy) && keptProof(untracked))
    }

    private fun putProof(directory: File) {
        val images = File(directory, "images")
        check(images.mkdirs())
        File(images, "proof").writeText("synthetic")
    }

    private fun keptProof(directory: File) =
        File(directory, "images/proof").takeIf { it.isFile }?.readText() == "synthetic"

    private companion object {
        const val tag = "ManeRetirementProbe"
    }
}
