package com.disnana.manechan.nativeapp.data

import java.io.File
import org.json.JSONArray

fun main(args: Array<String>) {
    val fixtures = JSONArray(File(args.single()).readText())
    for (index in 0 until fixtures.length()) {
        val fixture = fixtures.getJSONObject(index)
        val state = fixture.getJSONObject("state")
        val original = state.toString()
        val ledgerId = fixture.getString("ledgerId")
        val result = when (fixture.getString("mode")) {
            "remove" -> FinanceDomain.removeLedger(state, ledgerId, fixture.getString("destinationId")).also {
                check((it === state) == fixture.getBoolean("unchanged"))
            }
            "rename" -> FinanceDomain.updateLedger(state, ledgerId, fixture.getJSONObject("changes"))
            else -> error("unknown migration fixture")
        }
        val name = fixture.getString("name")
        check(result.similar(fixture.getJSONObject("expected"))) { "Native result differed from Expo: $name" }
        val expectedOrder = fixture.getJSONArray("expectedOrder")
        val orderedIds = FinanceDomain.orderedLedgers(result).map { it.getString("id") }
        check(orderedIds == List(expectedOrder.length(), expectedOrder::getString)) { "Ledger order differed from Expo: $name" }
        check(state.toString() == original) { "Migration mutated input: $name" }
        check(FinanceDomain.balances(result) == FinanceDomain.balances(state)) { "Migration changed value: $name" }
        println("PASS $name")
    }
}
