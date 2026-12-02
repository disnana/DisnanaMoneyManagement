package com.disnana.manechan.nativeapp.receipt

internal data class ReceiptConnection(
    val client: ReceiptClient,
    val accountId: String,
    val diagnostics: ReceiptDiagnostics? = null,
)

internal interface ReceiptConnectionOwner {
    val receiptConnection: ReceiptConnection
}
