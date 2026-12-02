package dev.dmm.monemyrepositoryprobe

import android.app.Activity
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.util.Log
import com.disnana.manechan.nativeapp.data.FinanceConflictException
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import com.disnana.manechan.nativeapp.data.MonemyImport
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Isolated Android-only fixture to exercise the actual repository and framework SQLite. */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread {
            try {
                checkImport()
                Log.i("ManeMonemyProbe", "MONEMY_REPOSITORY_OK")
            } catch (error: Throwable) {
                Log.e("ManeMonemyProbe", "MONEMY_REPOSITORY_FAILED", error)
            }
        }.start()
    }

    private fun checkImport() {
        val accountId = "acc_default_wallet"
        val encodedLegacyId =
            "tx_monemy_%5B%222026-12-02%22%2C%22expense%22%2C%22%E9%A3%9F%E8%B2%BB%22%2C125%2C%22existing%22%2C%22%22%5D_1_acc_default_wallet"
        val csv = """
            日付,区分,項目,収入金額,支出金額,内容,メモ
            2026-12-02,支出,食費,,125,existing,
            2026-12-03,支出,日用品,,0,無料試供品,ゼロ円
            2026-12-04,収入,売上,52,,テスト,追加
        """.trimIndent()
        FinanceRepository(this).use { repository ->
            repository.reset()
            val generation = checkNotNull(repository.attachmentGeneration())
            val existing = JSONObject()
                .put("id", encodedLegacyId).put("type", "expense").put("amount", 125)
                .put("date", "2026-12-02").put("accountId", accountId)
                .put("categoryId", "food").put("title", "既存の取引")
            repository.upsertTransaction(existing)
            val rows = MonemyImport.parse(csv)
            val plan = repository.previewMonemy(rows, accountId)
            check(plan.added == 2 && plan.duplicates == 1 && plan.expense == 0L && plan.income == 52L)
            check(plan.startDate == "2026-12-02" && plan.endDate == "2026-12-04")
            val userZero = JSONObject(existing.toString()).put("id", "ordinary-zero").put("amount", 0)
            check(runCatching { repository.upsertTransaction(userZero) }.isFailure)
            Log.i("ManeMonemyProbe", "MONEMY_LEGACY_DEDUP_AND_ZERO_PREVIEW_OK")

            val path = File(filesDir, "SQLite/dmm-finance.db")
            SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("""
                    CREATE TRIGGER reject_monemy_metadata BEFORE INSERT ON finance_snapshot
                    WHEN instr(NEW.data, 'custom_monemy_sha256') > 0
                    BEGIN SELECT RAISE(ABORT, 'forced metadata write failure'); END
                """.trimIndent())
            }
            check(runCatching { repository.applyMonemy(plan) }.isFailure)
            val rolledBack = repository.load()
            check(FinanceDomain.rows(rolledBack, "transactions").single().getString("id") == encodedLegacyId)
            check(FinanceDomain.rows(rolledBack, "customCategories").isEmpty())
            check(repository.attachmentGeneration() == generation)
            SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("DROP TRIGGER reject_monemy_metadata")
            }
            Log.i("ManeMonemyProbe", "MONEMY_EXPENSE_AND_CATEGORY_ROLLBACK_OK")

            val imported = repository.applyMonemy(plan)
            val saved = FinanceDomain.rows(imported, "transactions")
            check(saved.map { it.getLong("amount") } == listOf(0L, 52L, 125L))
            check(saved[0].getString("memo") == "ゼロ円")
            check(saved.last().getString("id") == encodedLegacyId)
            check(repository.withAttachments(generation) { it.contains(encodedLegacyId) })
            check(repository.attachmentGeneration() == generation)
            check(runCatching { repository.applyMonemy(plan) }.exceptionOrNull() is FinanceConflictException)
            check(repository.previewMonemy(rows, accountId).duplicates == 3)

            val more = MonemyImport.parse("""
                日付,区分,項目,収入金額,支出金額,内容,メモ
                2026-12-05,支出,日用品,,1,再確認,
            """.trimIndent())
            val staleLedger = repository.previewMonemy(more, accountId)
            val updated = repository.saveMetadata(
                JSONObject().put("testMarker", "changed").put("transactions", JSONArray()), imported,
            )
            check(updated.getString("testMarker") == "changed")
            check(updated.getJSONArray("transactions").toString() == imported.getJSONArray("transactions").toString())
            check(repository.load().getJSONArray("transactions").toString() == imported.getJSONArray("transactions").toString())
            check(runCatching { repository.applyMonemy(staleLedger) }.exceptionOrNull() is FinanceConflictException)
            val staleGeneration = repository.previewMonemy(more, accountId)
            repository.restoreState(updated)
            check(repository.attachmentGeneration() != generation)
            check(runCatching { repository.applyMonemy(staleGeneration) }.exceptionOrNull() is FinanceConflictException)
            check(FinanceDomain.rows(repository.load(), "transactions").size == 3)
            Log.i("ManeMonemyProbe", "MONEMY_LEDGER_AND_GENERATION_STALE_PREVIEW_OK")
        }
    }
}
