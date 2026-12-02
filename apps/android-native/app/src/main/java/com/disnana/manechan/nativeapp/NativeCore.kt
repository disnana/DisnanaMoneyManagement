package com.disnana.manechan.nativeapp

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

enum class NativeTransactionType(internal val wireCode: Int) {
    INCOME(1),
    EXPENSE(2),
    TRANSFER(3),
}

/** Exact integer money values in the same unit. The caller keeps a fractional ledger on its original path. */
data class NativeFinanceRow(
    val date: String,
    val type: NativeTransactionType,
    val amount: Long,
    val transferFee: Long = 0,
    val platformTransferFee: Long = 0,
    val fxConversionFee: Long = 0,
    val isAdvance: Boolean = false,
    val isReimbursement: Boolean = false,
    val title: String = "",
    val memo: String = "",
    val counterparty: String = "",
    val accountingSubject: String = "",
    val categoryName: String = "",
    val accountName: String = "",
    val destinationName: String = "",
)

data class NativeCashFlow(val income: Long, val expense: Long, val net: Long)

/**
 * Immutable index of caller-selected ledger rows. Rebuild it when rows or their resolved
 * labels change, and close the old index. Build and search can run off the UI thread.
 */
class NativeCore(rows: List<NativeFinanceRow>) : AutoCloseable {
    private var handle = NativeCoreBridge.create(rows)

    @Synchronized
    fun cashFlow(from: String? = null, through: String? = null): NativeCashFlow {
        ensureOpen()
        val totals = NativeCoreBridge.cashFlowNative(handle, from.orEmpty(), through.orEmpty())
        return NativeCashFlow(totals[0], totals[1], totals[2])
    }

    /** Returns zero-based positions into the original list, in input order. Both dates are inclusive. */
    @Synchronized
    fun search(
        query: String,
        type: NativeTransactionType? = null,
        from: String? = null,
        through: String? = null,
        offset: Int = 0,
        limit: Int = Int.MAX_VALUE,
    ): IntArray {
        ensureOpen()
        require(offset >= 0 && limit >= 0) { "Search pagination must be nonnegative." }
        return NativeCoreBridge.searchNative(
            handle, query, type?.wireCode ?: 0, from.orEmpty(), through.orEmpty(), offset, limit,
        )
    }

    @Synchronized
    override fun close() {
        if (handle == 0L) return
        NativeCoreBridge.releaseNative(handle)
        handle = 0L
    }

    private fun ensureOpen() {
        check(handle != 0L) { "Native finance index is closed." }
    }

    companion object {
        val isAvailable: Boolean get() = NativeCoreBridge.loadFailure == null
    }
}

/** The JNI ABI copies one packet per snapshot and retains the parsed index until close. */
private object NativeCoreBridge {
    val loadFailure: UnsatisfiedLinkError? = try {
        System.loadLibrary("mane_finance")
        null
    } catch (failure: UnsatisfiedLinkError) {
        failure
    }

    fun create(rows: List<NativeFinanceRow>): Long {
        loadFailure?.let { throw IllegalStateException("Native finance library is unavailable.", it) }
        val bytes = ByteArrayOutputStream()
        val repeatedText = HashMap<String, ByteArray>()
        DataOutputStream(bytes).use { stream ->
            stream.writeInt(0x4d464931) // MFI1
            stream.writeInt(rows.size)
            for (row in rows) {
                stream.writeByte(row.type.wireCode)
                stream.writeByte((if (row.isAdvance) 1 else 0) or (if (row.isReimbursement) 2 else 0))
                stream.writeLong(row.amount)
                stream.writeLong(row.transferFee)
                stream.writeLong(row.platformTransferFee)
                stream.writeLong(row.fxConversionFee)
                stream.writeText(row.date, repeatedText)
                stream.writeText(row.title)
                stream.writeText(row.memo)
                stream.writeText(row.counterparty)
                stream.writeText(row.accountingSubject)
                stream.writeText(row.categoryName, repeatedText)
                stream.writeText(row.accountName, repeatedText)
                stream.writeText(row.destinationName, repeatedText)
            }
        }
        return buildNative(bytes.toByteArray()).also { check(it != 0L) }
    }

    private fun DataOutputStream.writeText(value: String, cache: MutableMap<String, ByteArray>? = null) {
        if (value.isEmpty()) {
            writeInt(0)
            return
        }
        // Only reuse short labels in this packet. Unique and long labels still use the same encoding.
        val reusable = cache?.takeIf { value.length <= 128 }
        val bytes = reusable?.get(value) ?: value.toByteArray(Charsets.UTF_8).also {
            if (reusable != null && reusable.size < 512) reusable[value] = it
        }
        writeInt(bytes.size)
        write(bytes)
    }

    @JvmStatic private external fun buildNative(packet: ByteArray): Long
    @JvmStatic external fun releaseNative(handle: Long)
    @JvmStatic external fun cashFlowNative(handle: Long, from: String, through: String): LongArray
    @JvmStatic external fun searchNative(
        handle: Long, query: String, type: Int, from: String, through: String, offset: Int, limit: Int,
    ): IntArray
}
