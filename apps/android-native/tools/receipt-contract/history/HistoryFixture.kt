package com.disnana.manechan.nativeapp.receipt

import android.content.Context
import java.io.File
import java.nio.file.Files

fun main() {
    val root = Files.createTempDirectory("native-receipt-history").toFile()
    try {
        val context = Context(root)
        var now = 5000L
        val first = LocalReceiptResultStore(context, "account-one") { now }
        val second = LocalReceiptResultStore(context, "account-two") { now }
        val firstJob = job("job1", "みどり文具")
        val secondJob = job("job2", "書店\n\u007f😺")
        val thirdJob = job("job3", "お茶")
        val old = File(File(root, "receipt-results-v1").apply { mkdir() }, receiptOwnerKey("account-one"))
        val legacy = receiptLocalResultJson(firstJob)
        legacy.getJSONArray("groups").getJSONObject(0).getJSONObject("result")
            .getJSONArray("documents").getJSONObject(0).put("payments", org.json.JSONArray())
        old.writeText("${firstJob.id}\n$legacy")
        check(old.setLastModified(4000L))
        check(first.list().map { it.id } == listOf("job1") && !old.exists())
        check(first.list().single().savedAt == 4000L)
        check(second.list().isEmpty())
        check(first.save(secondJob))
        check(second.save(firstJob))
        now = 6000L
        check(first.save(thirdJob))
        check(first.list().map { it.id } == listOf("job3", "job2", "job1"))
        check(first.list()[1].merchant == "書店  😺")
        check(first.read("job1")?.groups?.single()?.documents?.single()?.payments?.isEmpty() == true)
        check(first.read("job2")?.groups?.single()?.documents?.single()?.payments?.single()?.lastFour == "4321")
        check(first.save(secondJob.copy(resultExpired = true, groups = emptyList())))
        check(first.read("job2")?.groups?.single()?.documents?.single()?.merchant == "書店\n\u007f😺")
        check(!first.save(job("expired", "expired").copy(resultExpired = true)))
        check(!first.save(job("unsettled", "unsettled").copy(settled = false)))
        check(!first.save(job("empty", "empty").copy(groups = emptyList())))
        check(first.list()[1].savedAt == 5000L && second.list().map { it.id } == listOf("job1"))
        check(LocalReceiptResultStore(context, "account-one").list().size == 3)
        first.delete("job1")
        check(first.read("job1") == null && second.read("job1") != null)
        val ownerDir = File(File(root, "receipt-results-v2"), receiptOwnerKey("account-one"))
        File(ownerDir, "broken.result").writeText("broken")
        check(first.list().map { it.id } == listOf("job3", "job2"))
        check(first.read("job3")?.id == "job3")
        check(runCatching { first.delete("../job2") }.isFailure)
        val blocked = File(File(root, "receipt-results-v2"), receiptOwnerKey("blocked-account"))
        blocked.writeText("simulates an unavailable output directory")
        val storedLegacy = File(File(root, "receipt-results-v1"), receiptOwnerKey("blocked-account"))
        storedLegacy.writeText("${firstJob.id}\n${receiptLocalResultJson(firstJob)}")
        val unavailable = LocalReceiptResultStore(context, "blocked-account")
        check(unavailable.read(firstJob.id)?.id == firstJob.id && storedLegacy.exists())
        check(unavailable.list().map { it.id } == listOf(firstJob.id))
        check(runCatching { unavailable.save(secondJob) }.isFailure && storedLegacy.exists())
        println("PASS account-scoped history, legacy migration, local retention, one-job delete and corruption isolation")
    } finally {
        root.deleteRecursively()
    }
}

private fun job(id: String, merchant: String): ReceiptJob {
    val document = ReceiptDocument(listOf("g1-p1"), "itemized_receipt", ReceiptDocumentStatus.Partial,
        ReceiptQuality.Blur, merchant, "2026-11-24", "JPY", 800L, null, 50L, 850L,
        listOf(ReceiptItem("ノート", 540)), listOf(ReceiptPayment("card", "bank", null, "4321", "カード", 850)))
    return ReceiptJob(id, ReceiptJobState.COMPLETED, true, true, "example-price", 1, 1,
        ReceiptMode.Standard, null, null, false,
        listOf(ReceiptGroupResult("group-1", ReceiptJobState.COMPLETED, listOf(document), null)))
}
