package com.disnana.manechan.nativeapp.receipt

internal data class ReceiptDocumentSelection(val groupId: String, val index: Int) {
    init {
        require(receiptIdentifier.matches(groupId) && index in 0 until maxResultDocuments)
    }

    fun resolve(job: ReceiptJob): ReceiptDocument? =
        job.groups.singleOrNull { it.id == groupId }?.documents?.getOrNull(index)
}

internal sealed interface LocalReceiptDestination {
    data object History : LocalReceiptDestination
    data class Result(val id: String, val document: ReceiptDocumentSelection? = null) : LocalReceiptDestination {
        init { require(receiptIdentifier.matches(id)) }
    }

    fun encode(ownerKey: String): String = when (this) {
        History -> "$ownerKey/history"
        is Result -> "$ownerKey/result/$id" + (document?.let { "/${it.groupId}/${it.index}" } ?: "")
    }

    companion object {
        fun decode(value: String?, ownerKey: String?): LocalReceiptDestination? {
            if (value == null || ownerKey == null) return null
            val prefix = "$ownerKey/"
            if (!value.startsWith(prefix)) return null
            val destination = value.removePrefix(prefix)
            if (destination == "history") return History
            if (!destination.startsWith("result/")) return null
            val parts = destination.removePrefix("result/").split('/', limit = 4)
            val id = parts[0]
            if (!receiptIdentifier.matches(id)) return null
            if (parts.size == 1) return Result(id)
            if (parts.size != 3 || !receiptIdentifier.matches(parts[1])) return null
            val index = parts[2].toIntOrNull()?.takeIf { it in 0 until maxResultDocuments && it.toString() == parts[2] }
                ?: return null
            return Result(id, ReceiptDocumentSelection(parts[1], index))
        }
    }
}
