package com.disnana.manechan.nativeapp.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.DateTimeException
import java.time.LocalDate

internal data class MonemyRow(
    val fingerprint: String,
    val categoryKey: String,
    val type: String,
    val amount: Long,
    val date: String,
    val category: String,
    val title: String,
    val memo: String,
)

internal data class MonemyPlan(
    val source: JSONObject,
    val transactions: List<JSONObject>,
    val customCategories: List<JSONObject>,
    val duplicates: Int,
    val income: Long,
    val expense: Long,
    val startDate: String?,
    val endDate: String?,
) {
    val added: Int get() = transactions.size
}

internal class MonemyImportException(message: String) : IllegalArgumentException(message)

internal object MonemyImport {
    const val MaxInput = 2_000_000
    const val MaxRows = 10_000
    private const val MaxSafeInteger = 9_007_199_254_740_991L
    private const val Hex = "0123456789abcdef"
    private const val UpperHex = "0123456789ABCDEF"
    private val header = listOf("日付", "区分", "項目", "収入金額", "支出金額", "内容", "メモ")
    private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val yenPattern = Regex("[0-9]+(?:\\.0+)?")

    /** Read from the Android document provider without trusting its size hint or copying the whole URI. */
    fun read(input: InputStream): List<MonemyRow> {
        val bytes = ByteArrayOutputStream()
        val chunk = ByteArray(32 * 1024)
        while (true) {
            val size = input.read(chunk, 0, minOf(chunk.size, MaxInput + 1 - bytes.size()))
            if (size < 0) break
            if (size > MaxInput - bytes.size()) tooLarge()
            bytes.write(chunk, 0, size)
        }
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (_: CharacterCodingException) {
            invalidEncoding()
        }
        return parse(text)
    }

    fun parse(text: String): List<MonemyRow> {
        if (text.length > MaxInput) tooLarge()
        if ('\uFFFD' in text || '\u0000' in text) invalidEncoding()
        val records = splitCsv(text.removePrefix("\uFEFF"))
        if (records.isEmpty() || records[0].size != header.size ||
            records[0].map { it.trim(::javascriptWhitespace) } != header) {
            throw MonemyImportException("Monemy CSVの列が一致しません。UTF-8のCSVを選択してください。")
        }
        if (records.size == 1) throw MonemyImportException("取引がありません。")

        data class Occurrence(val digest: String, var count: Int)
        val occurrences = HashMap<String, Occurrence>()
        val categoryKeys = HashMap<String, String>()
        return records.drop(1).mapIndexed { index, columns ->
            try {
                if (columns.size != header.size) throw MonemyImportException("列数が一致しません。")
                val date = columns[0]
                if (!validDate(date)) throw MonemyImportException("日付が不正です。")
                val type = when (columns[1]) {
                    "収入" -> "income"
                    "支出" -> "expense"
                    else -> throw MonemyImportException("収入・支出以外には対応していません。")
                }
                val category = columns[2]
                val income = columns[3]
                val expense = columns[4]
                val title = columns[5]
                val memo = columns[6]
                if ((if (type == "income") expense else income).isNotEmpty()) {
                    throw MonemyImportException("反対側の金額欄は空欄にしてください。")
                }
                val amount = yen(if (type == "income") income else expense)
                val canonical = canonicalRow(date, type, category, amount, title, memo)
                val occurrence = occurrences.getOrPut(canonical) { Occurrence(hash(canonical), 0) }
                val fingerprint = "${occurrence.digest}:${++occurrence.count}"
                val identity = "[${jsonString(type)},${jsonString(category.ifEmpty { "未分類" })}]"
                val categoryKey = categoryKeys.getOrPut(identity) { "custom_monemy_sha256_${hash(identity)}" }
                MonemyRow(fingerprint, categoryKey, type, amount, date, category, title, memo)
            } catch (exception: MonemyImportException) {
                throw MonemyImportException("${index + 2}行目: ${exception.message}")
            }
        }
    }

    fun eligibleAccounts(state: JSONObject): List<JSONObject> =
        objects(state.optJSONArray("accounts")).filter { account ->
            val currency = account.opt("currency")
            (currency == null || currency == JSONObject.NULL || currency == "" || currency == "JPY") &&
                account.opt("type") != "debit"
        }.toList()

    fun plan(state: JSONObject, rows: List<MonemyRow>, accountId: String): MonemyPlan {
        val account = eligibleAccounts(state).firstOrNull { it.opt("id") == accountId }
            ?: throw MonemyImportException("取り込み先は円建ての口座を選んでください（デビットカードは対象外）。")
        val imported = HashSet<String>()
        val legacyIds = HashSet<String>()
        for (transaction in objects(state.optJSONArray("transactions"))) {
            val source = transaction.optJSONObject("monemySource")
            if (source?.opt("accountId") == accountId) {
                (source.opt("fingerprint") as? String)?.let(imported::add)
            } else {
                val id = transaction.opt("id") as? String
                if (id?.startsWith("tx_monemy_%5B") == true) legacyIds += id
            }
        }
        val categories = objects(state.optJSONArray("customCategories"))
            .associateByTo(LinkedHashMap()) { it.getString("id") }
        val transactions = ArrayList<JSONObject>()
        var duplicates = 0
        var income = 0L
        var expense = 0L
        var start = rows.firstOrNull()?.date
        var end = start
        for (row in rows) {
            if (start == null || row.date < start) start = row.date
            if (end == null || row.date > end) end = row.date
            if (row.fingerprint in imported || (legacyIds.isNotEmpty() && legacyId(row, accountId) in legacyIds)) {
                duplicates++
                continue
            }
            imported += row.fingerprint
            val name = row.category.ifEmpty { "未分類" }
            val oldCategoryId = "custom_monemy_${row.type}_${uriComponent(name)}"
            val categoryId = if (oldCategoryId in categories) oldCategoryId else row.categoryKey
            categories.getOrPut(categoryId) {
                JSONObject().put("id", categoryId).put("name", name).put("type", row.type).put("color", "#64748B")
            }
            val tx = JSONObject().put("type", row.type).put("amount", row.amount).put("date", row.date)
                .put("categoryId", categoryId).put("accountId", accountId)
                .put("title", row.title.ifEmpty { row.category.ifEmpty { "Monemy取引" } }).put("memo", row.memo)
                .put("scope", if (account.opt("usageScope") == "business") "business" else "personal")
                .put("monemySource", JSONObject().put("accountId", accountId).put("fingerprint", row.fingerprint))
            (account.opt("ledgerId") as? String)?.let { tx.put("ledgerId", it) }
            transactions += tx
            if (row.type == "income") income += row.amount else expense += row.amount
            if (income > MaxSafeInteger || expense > MaxSafeInteger) {
                throw MonemyImportException("合計金額が安全に扱える範囲を超えています。")
            }
        }
        return MonemyPlan(state, transactions, categories.values.toList(), duplicates, income, expense, start, end)
    }

    private fun splitCsv(text: String): List<List<String>> {
        val records = ArrayList<List<String>>()
        val fields = ArrayList<String>(header.size)
        val field = StringBuilder()
        var columns = 0
        var nonEmpty = false
        var quoted = false
        var closed = false

        fun endField() {
            // Empty rows of any width are ignored by Expo. Retain at most one excess column for diagnosis.
            nonEmpty = nonEmpty || field.isNotEmpty()
            if (columns <= header.size) fields += field.toString()
            columns++
            field.setLength(0)
            closed = false
        }

        fun endRow() {
            endField()
            if (nonEmpty) {
                if (records.size > MaxRows) throw MonemyImportException("1回の取り込みは10,000件までです。")
                records += fields.toList()
            }
            fields.clear()
            columns = 0
            nonEmpty = false
        }

        var index = 0
        while (index < text.length) {
            val character = text[index++]
            if (quoted) {
                if (character != '"') field.append(character)
                else if (index < text.length && text[index] == '"') {
                    field.append('"')
                    index++
                } else {
                    quoted = false
                    closed = true
                }
            } else when {
                character == ',' -> endField()
                character == '\r' || character == '\n' -> {
                    if (character == '\r' && index < text.length && text[index] == '\n') index++
                    endRow()
                }
                character == '"' && field.isEmpty() && !closed -> quoted = true
                character == '"' || closed -> throw MonemyImportException("CSVの引用符が不正です。")
                else -> field.append(character)
            }
        }
        if (quoted) throw MonemyImportException("CSVの引用符が閉じられていません。")
        if (field.isNotEmpty() || columns > 0 || closed) endRow()
        return records
    }

    private fun validDate(value: String): Boolean {
        if (!datePattern.matches(value)) return false
        return try { LocalDate.parse(value).toString() == value } catch (_: DateTimeException) { false }
    }

    private fun yen(value: String): Long {
        if (!yenPattern.matches(value)) throw MonemyImportException("金額は0以上の整数円のみ対応しています。")
        val integer = value.substringBefore('.').trimStart('0')
        if (integer.isEmpty()) return 0
        return integer.toLongOrNull()?.takeIf { it <= MaxSafeInteger }
            ?: throw MonemyImportException("金額が安全に扱える範囲を超えています。")
    }

    private fun canonicalRow(date: String, type: String, category: String, amount: Long, title: String, memo: String): String =
        "[${jsonString(date)},${jsonString(type)},${jsonString(category)},$amount,${jsonString(title)},${jsonString(memo)}]"

    private fun legacyId(row: MonemyRow, accountId: String): String {
        val canonical = canonicalRow(row.date, row.type, row.category, row.amount, row.title, row.memo)
        return "tx_monemy_${uriComponent(canonical)}_${row.fingerprint.substringAfter(':')}_${uriComponent(accountId)}"
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        for ((index, character) in value.withIndex()) {
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\r' -> append("\\r")
                '\n' -> append("\\n")
                '\t' -> append("\\t")
                in '\u0000'..'\u001f' -> append("\\u").append(character.code.toString(16).padStart(4, '0'))
                in '\ud800'..'\udbff' -> {
                    if (value.getOrNull(index + 1)?.isLowSurrogate() == true) append(character)
                    else append("\\u").append(character.code.toString(16))
                }
                in '\udc00'..'\udfff' -> {
                    if (value.getOrNull(index - 1)?.isHighSurrogate() == true) append(character)
                    else append("\\u").append(character.code.toString(16))
                }
                else -> append(character)
            }
        }
        append('"')
    }

    private fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_16LE))
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val number = byte.toInt() and 255
                append(Hex[number shr 4])
                append(Hex[number and 15])
            }
        }
    }

    private fun uriComponent(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 255
            val character = code.toChar()
            if (character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9' ||
                character in "-_.!~*'()") append(character)
            else append('%').append(UpperHex[code shr 4]).append(UpperHex[code and 15])
        }
    }

    private fun objects(array: JSONArray?): Sequence<JSONObject> =
        if (array == null) emptySequence() else (0 until array.length()).asSequence().map(array::getJSONObject)

    private fun javascriptWhitespace(value: Char): Boolean = value in '\u0009'..'\u000d' ||
        value == '\u0020' || value == '\u00a0' || value == '\u1680' || value in '\u2000'..'\u200a' ||
        value == '\u2028' || value == '\u2029' || value == '\u202f' || value == '\u205f' ||
        value == '\u3000' || value == '\ufeff'

    private fun tooLarge(): Nothing = throw MonemyImportException("CSVは2MB以下にしてください。")
    private fun invalidEncoding(): Nothing = throw MonemyImportException("UTF-8のCSVを選択してください。")
}
