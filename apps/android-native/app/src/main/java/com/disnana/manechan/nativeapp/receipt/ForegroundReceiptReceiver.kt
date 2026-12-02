package com.disnana.manechan.nativeapp.receipt

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

internal class ReceiptReceiverBinding(val receiver: ReceiptReceiver, val archive: LocalReceiptResultStore)

@Composable
internal fun rememberForegroundReceiptReceiver(
    client: ReceiptClient?,
    accountId: String?,
    reviewing: Boolean,
    authorized: () -> Boolean,
): ReceiptReceiverBinding? {
    val context = LocalContext.current.applicationContext
    val binding = remember(context, client, accountId) {
        if (client == null || accountId == null || accountId.isBlank() || accountId.length > 255) null else {
            val archive = LocalReceiptResultStore(context, accountId)
            val workflow = ReceiptWorkflow(client, LocalReceiptPendingStore(context), accountId)
            ReceiptReceiverBinding(ReceiptReceiver(workflow, archive), archive)
        }
    } ?: return null
    val currentBinding by rememberUpdatedState(binding)
    val canReceive by rememberUpdatedState(authorized)
    val isReviewing by rememberUpdatedState(reviewing)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val receiving = lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && authorized()
    LaunchedEffect(binding, lifecycle, receiving) {
        if (!receiving) return@LaunchedEffect
        binding.receiver.watch(
            stillAuthorized = {
                currentBinding === binding && lifecycle.currentStateFlow.value.isAtLeast(Lifecycle.State.RESUMED) && canReceive()
            },
            reviewing = { isReviewing },
        )
    }
    return binding
}
