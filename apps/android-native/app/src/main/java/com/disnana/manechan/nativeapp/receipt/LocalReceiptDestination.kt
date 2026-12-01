package com.disnana.manechan.nativeapp.receipt

internal sealed interface LocalReceiptDestination {
    data object History : LocalReceiptDestination
    data class Result(val id: String) : LocalReceiptDestination {
        init { require(receiptIdentifier.matches(id)) }
    }

    fun encode(ownerKey: String): String = when (this) {
        History -> "$ownerKey/history"
        is Result -> "$ownerKey/result/$id"
    }

    companion object {
        fun decode(value: String?, ownerKey: String?): LocalReceiptDestination? {
            if (value == null || ownerKey == null) return null
            val prefix = "$ownerKey/"
            if (!value.startsWith(prefix)) return null
            val destination = value.removePrefix(prefix)
            if (destination == "history") return History
            if (!destination.startsWith("result/")) return null
            val id = destination.removePrefix("result/")
            return if (receiptIdentifier.matches(id)) Result(id) else null
        }
    }
}
