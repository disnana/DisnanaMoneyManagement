private fun TaxSummary.toJson() = JSONObject()
    .put("totalIncome", totalIncome).put("totalWithholding", withholding)
    .put("businessAndMiscIncome", businessIncome).put("totalDeductibleExpense", deductibleExpense)
    .put("estimatedBusinessNet", businessNet)
    .put("incomeByTaxCategory", JSONArray(incomeByCategory.map { (key, value) ->
        JSONObject().put("key", key).put("amount", value.amount).put("count", value.count).put("withholding", value.withholding)
    }))
    .put("expenseBySubject", JSONArray(expensesBySubject.map { (subject, value) ->
        JSONObject().put("subject", subject).put("gross", value.gross).put("deductible", value.deductible).put("count", value.count)
    }))

fun main(args: Array<String>) {
    val directory = File(args.single())
    val state = JSONObject(File(directory, "fixture.json").readText())
    val expected = JSONObject(File(directory, "expected.json").readText())
    val all = taxSnapshot(state, null, 2026)
    val business = taxSnapshot(state, "business", 2026)
    check(all.summary.toJson().similar(expected.getJSONObject("summary"))) { all.summary.toJson().toString() }
    check(business.summary.toJson().similar(expected.getJSONObject("business"))) { business.summary.toJson().toString() }
    val projected = taxExemption(FinanceDomain.ledgers(state).first { it.optString("id") == "business" }, 2026)
    val expectedExemption = expected.getJSONObject("exemption")
    check(projected.amount == expectedExemption.getLong("amount") && projected.year == expectedExemption.getInt("sourceYear"))
    val csv = StringWriter().also { writeTaxCsv(it, state, all.rows) }.toString().toByteArray(Charsets.UTF_8)
    val csvReference = File(directory, "expected.csv").readBytes()
    check(csv.contentEquals(csvReference)) {
        File(directory, "actual.csv").writeBytes(csv)
        "CSV differed; wrote actual.csv for debugging"
    }
    println("PASS_NATIVE_TAX: year and ledger filters, Expo summary/detail, exemption inherited zero, CSV exact bytes (" +
             csv.size + " bytes), " + all.rows.size + " transactions")
}
