package com.disnana.manechan.nativeapp.credits

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.disnana.manechan.nativeapp.receipt.ReceiptDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CreditWalletRoute(source: CreditWalletSource, onBack: () -> Unit, diagnostics: ReceiptDiagnostics? = null) {
    val scope = rememberCoroutineScope()
    var wallet by remember { mutableStateOf<CreditWallet?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshFailed by remember { mutableStateOf(false) }
    var historyLoad by remember { mutableStateOf(CreditHistoryLoad.Idle) }

    suspend fun refresh() {
        if (refreshing || historyLoad == CreditHistoryLoad.Loading) return
        refreshing = true
        refreshFailed = false
        try {
            wallet = withContext(Dispatchers.IO) { readCreditWallet(source.summary()) }
            historyLoad = CreditHistoryLoad.Idle
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            refreshFailed = true
        } finally {
            refreshing = false
        }
    }

    LaunchedEffect(Unit) { refresh() }
    CreditWalletScreen(
        source, wallet, onBack,
        onLoadMore = { cursor ->
            val initial = wallet
            if (!refreshing && historyLoad != CreditHistoryLoad.Loading && initial != null && initial.historyCursor == cursor) {
                historyLoad = CreditHistoryLoad.Loading
                scope.launch {
                    try {
                        val next = withContext(Dispatchers.IO) { initial.appendPage(cursor, source.history(cursor)) }
                        if (wallet === initial) wallet = next
                        historyLoad = CreditHistoryLoad.Idle
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        historyLoad = CreditHistoryLoad.Failed
                    }
                }
            }
        },
        historyLoad = historyLoad,
        refreshing = refreshing,
        refreshFailed = refreshFailed,
        onRefresh = { scope.launch { refresh() } },
        diagnostics = diagnostics,
    )
}
