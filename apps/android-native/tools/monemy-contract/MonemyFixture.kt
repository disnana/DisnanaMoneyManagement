package com.disnana.manechan.nativeapp.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset

fun main(args: Array<String>) {
    val directory = File(args[0])
    val reference = JSONObject(File(directory, "expected.json").readText())
    val header = reference.getString("header")
    val state = reference.getJSONObject("state")
    val account = reference.getString("accountId")
    val expected = reference.getJSONObject("preview")
    val rows = File(directory, "sample.csv").inputStream().use(MonemyImport::read)
    fun compareRows(actual: List<MonemyRow>, wanted: JSONArray) {
        check(actual.size == wanted.length())
        actual.forEachIndexed { index, item ->
            val row = wanted.getJSONObject(index)
            check(row.getString("date") == item.date && row.getString("type") == item.type &&
                row.getLong("amount") == item.amount && row.getString("category") == item.category &&
                row.getString("title") == item.title && row.getString("memo") == item.memo &&
                row.getString("fingerprint") == item.fingerprint && row.getString("categoryKey") == item.categoryKey)
        }
    }
    compareRows(rows, reference.getJSONArray("rows"))
    val max = File(directory, "maximum.csv").inputStream().use(MonemyImport::read)
    compareRows(max, reference.getJSONArray("max"))
    val before = state.toString()
    val plan = MonemyImport.plan(state, rows, account)
    check(plan.source === state && before == state.toString())
    check(plan.added == expected.getInt("added") && plan.duplicates == expected.getInt("duplicates"))
    check(plan.income == expected.getLong("income") && plan.expense == expected.getLong("expense"))
    check(plan.startDate == expected.getString("startDate") && plan.endDate == expected.getString("endDate"))
    check(JSONArray(plan.transactions).similar(expected.getJSONArray("transactions")))
    check(JSONArray(plan.customCategories).similar(expected.getJSONArray("customCategories")))
    check(MonemyImport.eligibleAccounts(state).map { it.getString("id") } == listOf(account, "second"))
    val stored = JSONObject(before).put("transactions", JSONArray(listOf(state.getJSONArray("transactions").get(0)) + plan.transactions))
    check(MonemyImport.plan(stored, rows, account).let { it.added == 0 && it.duplicates == rows.size })
    check(MonemyImport.plan(stored, rows, "second").let { it.added == rows.size && it.duplicates == 0 })
    for (unsupported in listOf("foreign", "debit", "missing")) {
        check(runCatching { MonemyImport.plan(state, rows, unsupported) }.exceptionOrNull() is MonemyImportException)
    }
    val invalidRows = listOf(
        "2026-02-30,支出,,,1,,",
        "2026-02-28,振替,,,1,,",
        "2026-02-28,支出,,1,1,,",
        "2026-02-28,支出,,,1e3,,",
        "2026-02-28,支出,,,-1,,",
        "2026-02-28,支出,,,1.5,,",
        "2026-02-28,支出,,,9007199254740992,,",
        "2026-02-28,支出,,,1,\"error",
        "2026-02-28,支出,,,1,\"error\"x,",
        "2026-02-28,支出,,,1,,,excess",
        "2026-02-28,支出,,,1,\u0000,",
        "2026-02-28,支出,,,1,\ufffd,",
    )
    for (invalid in invalidRows) {
        check(runCatching { MonemyImport.parse("$header\n$invalid") }.exceptionOrNull() is MonemyImportException)
    }
    val tooMuch = "$header\n2026-02-28,収入,,9007199254740991,,,\n2026-02-27,収入,,1,,,"
    check(runCatching { MonemyImport.plan(state, MonemyImport.parse(tooMuch), account) }.exceptionOrNull() is MonemyImportException)
    val repeated = "2026-02-28,支出,,,1,,\n"
    check(MonemyImport.parse("$header\n" + repeated.repeat(10_000)).size == 10_000)
    check(runCatching { MonemyImport.parse("$header\n" + repeated.repeat(10_001)) }.exceptionOrNull() is MonemyImportException)
    val nearCap = "$header\n2026-02-28,支出,,,1,,"
    val maxBytes = nearCap + "x".repeat(MonemyImport.MaxInput - nearCap.toByteArray().size)
    check(MonemyImport.read(ByteArrayInputStream(maxBytes.toByteArray())).size == 1)
    check(runCatching { MonemyImport.read(ByteArrayInputStream((maxBytes + "x").toByteArray())) }.exceptionOrNull() is MonemyImportException)
    check(runCatching { MonemyImport.read(ByteArrayInputStream((nearCap + "円").toByteArray(Charset.forName("Shift_JIS")))) }
        .exceptionOrNull() is MonemyImportException)
    println("PASS: exact Expo Monemy parser rows/fingerprints and planner JSON, legacy/current dedupe, valid boundaries and invalid input")
}
