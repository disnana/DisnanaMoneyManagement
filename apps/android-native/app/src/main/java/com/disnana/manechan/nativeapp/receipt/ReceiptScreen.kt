package com.disnana.manechan.nativeapp.receipt

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.disnana.manechan.nativeapp.credits.CreditWalletOwner
import com.disnana.manechan.nativeapp.data.FinanceConflictException
import com.disnana.manechan.nativeapp.data.ReceiptExpenseAlreadyPostedException
import com.disnana.manechan.nativeapp.flows.FinanceToolbar
import com.disnana.manechan.nativeapp.lock.ImagePickerRequest
import com.disnana.manechan.nativeapp.lock.ManeImageSelection
import com.disnana.manechan.nativeapp.lock.ManeImageSource
import com.disnana.manechan.nativeapp.lock.rememberOpenManeImages
import java.io.IOException
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Composable
fun ReceiptScreen(client: ReceiptClient?, onBack: () -> Unit) = ReceiptScreen(client, null, onBack)

/** The account ID must come from the verified session represented by the injected client. */
@Composable
fun ReceiptScreen(client: ReceiptClient?, accountId: String?, onBack: () -> Unit) =
    ReceiptScreen(client, accountId, null, onBack = onBack)

@Composable
internal fun ReceiptScreen(
    client: ReceiptClient?, accountId: String?, finance: ReceiptFinanceTarget?,
    diagnostics: ReceiptDiagnostics? = null, onBack: () -> Unit,
) {
    if (client == null) {
        ReceiptPage("AIレシート", onBack = onBack) {
            ReceiptSection {
                ReceiptCopy("このネイティブ版では、レシートを送信するためのアカウント接続を利用できません。")
            }
        }
    } else {
        val ownerKey = remember(accountId) { accountId?.let(::receiptOwnerKey) }
        key(ownerKey) {
            ConnectedReceipt(client, accountId, ownerKey, finance, diagnostics, onBack)
        }
    }
}

@Composable
internal fun ReceiptPage(
    title: String,
    scrollState: ScrollState = rememberScrollState(),
    onBack: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        FinanceToolbar(title, onBack)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(scrollState)
                .padding(horizontal = 16.dp).padding(top = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { content() }
        footer?.invoke()
    }
}

private data class ReceiptCropSelection(val groupId: String, val kind: ManeImageSource, val media: ReceiptCropMedia)
private data class ReceiptImageSource(val groupId: String, val image: ManeImageSelection, val kind: ManeImageSource)
private data class ReceiptImageTarget(
    val groupId: String?, val request: ImagePickerRequest, val replacement: ReceiptCropSelection?,
)
private data class ReceiptImageMenu(val groupId: String?)
private data class ReceiptDraftSelection(val image: ReceiptImageInput, val label: String)
private val receiptCropBitmapWork = Mutex()

@Composable
private fun ReceiptImageSourceButtons(enabled: Boolean, onChoose: (ManeImageSource) -> Unit) {
    Button(onClick = { onChoose(ManeImageSource.Camera) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text("カメラで撮影")
    }
    OutlinedButton(onClick = { onChoose(ManeImageSource.Gallery) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text("写真から選ぶ")
    }
    OutlinedButton(onClick = { onChoose(ManeImageSource.File) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text("ファイルから選ぶ")
    }
}

@Composable
private fun ConnectedReceipt(
    client: ReceiptClient, accountId: String?, ownerKey: String?, finance: ReceiptFinanceTarget?,
    diagnostics: ReceiptDiagnostics?, onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val scope = rememberCoroutineScope()
    val workflow = remember(client, accountId) {
        accountId?.takeIf { it.isNotBlank() && it.length <= 255 }?.let {
            ReceiptWorkflow(client, LocalReceiptPendingStore(context), it)
        }
    }
    val localResults = remember(workflow) { if (workflow == null || accountId == null) null else LocalReceiptResultStore(context, accountId) }
    var savedDestination by rememberSaveable { mutableStateOf<String?>(null) }
    val routeState = rememberSaveableStateHolder()
    fun openLocal(destination: LocalReceiptDestination?) {
        savedDestination = ownerKey?.let { destination?.encode(it) }
    }
    var config by remember(client, accountId) { mutableStateOf<ReceiptConfig?>(null) }
    var configLoading by remember(client, accountId) { mutableStateOf(true) }
    var configError by remember(client, accountId) { mutableStateOf<String?>(null) }
    var reload by remember(client, accountId) { mutableIntStateOf(0) }
    var recheck by remember(workflow) { mutableIntStateOf(0) }
    var pendingLoaded by remember(workflow) { mutableStateOf(false) }
    var pending by remember(workflow) { mutableStateOf<PendingReceipt?>(null) }
    var progress by remember(workflow) { mutableStateOf<ReceiptProgress?>(null) }
    var closing by remember(workflow, pending?.id) { mutableStateOf<ReceiptProgress?>(null) }
    var draft by remember(workflow) { mutableStateOf(ReceiptDraft()) }
    val draftScroll = rememberScrollState()
    var mode by remember(workflow) { mutableStateOf(ReceiptMode.Standard) }
    var busy by remember(workflow) { mutableStateOf(false) }
    var message by remember(workflow) { mutableStateOf<String?>(null) }
    var confirming by remember(workflow) { mutableStateOf(false) }
    var discard by remember(workflow) { mutableStateOf(false) }
    var imageTarget by remember(workflow) { mutableStateOf<ReceiptImageTarget?>(null) }
    var imageMenu by remember(workflow) { mutableStateOf<ReceiptImageMenu?>(null) }
    var imageQueue by remember(workflow) { mutableStateOf(emptyList<ReceiptImageSource>()) }
    var draftPreview by remember(workflow) { mutableStateOf<ReceiptDraftSelection?>(null) }
    var crop by remember(workflow) { mutableStateOf<ReceiptCropSelection?>(null) }
    var cropError by remember(workflow) { mutableStateOf<String?>(null) }
    val ownsCrop = remember(workflow) { AtomicBoolean(true) }

    DisposableEffect(workflow) {
        onDispose {
            ownsCrop.set(false)
            crop?.media?.close()
            imageQueue.forEach { it.image.close() }
        }
    }

    fun CoroutineScope.checkCropOwner() {
        ensureActive()
        if (!ownsCrop.get()) throw CancellationException("Receipt editor closed")
    }

    fun closeCrop() {
        val image = crop
        crop = null
        cropError = null
        image?.media?.close()
    }

    LaunchedEffect(client, accountId, reload) {
        configLoading = true
        configError = null
        try {
            val latest = withContext(Dispatchers.IO) { client.fetchConfig() }
            config = latest
            if (latest.modes.none { it.mode == mode }) mode = latest.modes.first().mode
        } catch (error: ReceiptApiException) {
            config = null
            configError = messageFor(error)
        } finally {
            configLoading = false
        }
    }

    LaunchedEffect(workflow) {
        if (workflow != null) {
            try {
                pending = withContext(Dispatchers.IO) { workflow.pending() }
                pendingLoaded = true
            } catch (_: IOException) {
                message = "保存した受付番号を確認できません。再起動後に確認してください。"
            }
        }
    }

    LaunchedEffect(workflow, pending, recheck, foreground) {
        if (!foreground || workflow == null || localResults == null || pending == null) return@LaunchedEffect
        var interval = 2_500L
        var maximum = 15_000L
        var failures = 0
        while (isActive) {
            try {
                val recovery = withContext(Dispatchers.IO) { workflow.recover(localResults) { isActive } }
                if (recovery == null) {
                    pending = withContext(Dispatchers.IO) { workflow.pending() }
                    return@LaunchedEffect
                }
                val next = recovery.progress
                if (recovery.archived) {
                    if (LocalReceiptDestination.decode(savedDestination, ownerKey) == null) {
                        openLocal(LocalReceiptDestination.Result(next.pending.id))
                    }
                    pending = withContext(Dispatchers.IO) { workflow.pending() }
                    progress = null
                    message = null
                    reload += 1
                    return@LaunchedEffect
                }
                progress = next
                message = null
                failures = 0
                if (!workflow.needsPolling(next)) return@LaunchedEffect
                when ((next as? ReceiptProgress.Observed)?.job?.mode) {
                    ReceiptMode.Background -> { interval = maxOf(interval, 30_000L); maximum = 60_000L }
                    ReceiptMode.Batch -> { interval = maxOf(interval, 60_000L); maximum = 120_000L }
                    else -> Unit
                }
            } catch (error: ReceiptApiException) {
                failures += 1
                message = messageFor(error)
                if (error.status == 401 || error.status == 403 || failures >= 6) return@LaunchedEffect
            } catch (_: IOException) {
                message = "受付状況を読み込めませんでした。"
                return@LaunchedEffect
            }
            delay(interval)
            interval = minOf(interval * 2, maximum)
        }
    }

    suspend fun CoroutineScope.openCrop(source: ReceiptImageSource, replacement: ReceiptCropSelection? = null) {
        var opened: ReceiptCropMedia? = null
        fun report(text: String) {
            if (replacement == null) message = text else cropError = text
        }
        try {
            withContext(Dispatchers.IO) {
                receiptCropBitmapWork.withLock {
                    opened = ReceiptCropMedia.open(context, source.image.uri, source.kind == ManeImageSource.Gallery) {
                        checkCropOwner()
                    }
                }
            }
            checkCropOwner()
            if (pending != null || crop !== replacement) return
            crop = ReceiptCropSelection(source.groupId, source.kind, checkNotNull(opened))
            opened = null
            cropError = null
            replacement?.media?.close()
        } catch (error: ReceiptApiException) {
            report(messageFor(error))
        } catch (_: IOException) {
            report(when (source.kind) {
                ManeImageSource.Camera -> "撮影した画像を開けませんでした。もう一度撮影してください。"
                ManeImageSource.Gallery -> "開けない写真がありました。端末で対応している静止画像を選んでください。"
                ManeImageSource.File -> "開けない画像がありました。JPEGまたはPNGの静止画像を選んでください。"
            })
        } catch (_: SecurityException) {
            report("開く権限がない画像がありました。選び直してください。")
        } finally {
            opened?.close()
            source.image.close()
        }
    }

    fun openNextImage() {
        if (!busy && imageQueue.isNotEmpty()) {
            busy = true
            scope.launch {
                try {
                    while (pending == null && crop == null && imageQueue.isNotEmpty()) {
                        val source = imageQueue.first()
                        imageQueue = imageQueue.drop(1)
                        openCrop(source)
                    }
                } finally {
                    if (pending != null) {
                        imageQueue.forEach { it.image.close() }
                        imageQueue = emptyList()
                    }
                    busy = false
                }
            }
        }
    }

    val picker = rememberOpenManeImages { selected ->
        val target = imageTarget
        imageTarget = null
        val limits = config?.limits
        val replacement = target?.replacement
        if (replacement != null && crop === replacement && !busy && pending == null && ownsCrop.get()) {
            val image = selected.singleOrNull()
            if (image != null) {
                busy = true
                val source = ReceiptImageSource(replacement.groupId, image, replacement.kind)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        openCrop(source, replacement)
                    } finally {
                        busy = false
                    }
                }
                return@rememberOpenManeImages
            }
        }
        if (target != null && replacement == null && limits != null && selected.isNotEmpty() && !busy &&
            pending == null && crop == null && ownsCrop.get()
        ) {
            val limit = minOf(target.request.limit, draft.remainingImages(limits, target.groupId))
            if (selected.size > limit) {
                message = "一度に追加できる画像はあと ${limit} 枚です。"
            } else {
                message = null
                imageQueue = selected.map {
                    ReceiptImageSource(target.groupId ?: UUID.randomUUID().toString(), it, target.request.source)
                }
                openNextImage()
                return@rememberOpenManeImages
            }
        }
        selected.forEach(ManeImageSelection::close)
    }

    fun chooseImages(
        source: ManeImageSource, groupId: String? = null, replacement: ReceiptCropSelection? = null,
    ) {
        val limits = config?.limits ?: return
        if (imageTarget != null || busy || pending != null || (replacement == null && imageQueue.isNotEmpty())) return
        val limit = if (replacement == null) draft.remainingImages(limits, groupId) else 1
        if (limit == 0) return
        val request = ImagePickerRequest(source, limit)
        imageMenu = null
        if (replacement != null) cropError = null
        imageTarget = ReceiptImageTarget(groupId, request, replacement)
        if (!picker.launch(request)) imageTarget = null
    }

    draftPreview?.let { selection ->
        BackHandler { draftPreview = null }
        ReceiptDraftPreview(selection.image, selection.label) { draftPreview = null }
        return
    }

    crop?.let { selection ->
        val preview = remember(selection) { selection.media.preview.asImageBitmap() }
        key(selection) {
            ReceiptCropEditor(
                image = preview,
                imageSize = selection.media.workingSize,
                busy = busy || imageTarget?.replacement === selection,
                error = cropError,
                replaceLabel = if (selection.kind == ManeImageSource.Camera) "撮り直す" else "選び直す",
                onReplace = { chooseImages(selection.kind, replacement = selection) },
                onCancel = {
                    if (!busy) {
                        closeCrop()
                        openNextImage()
                    }
                },
                onConfirm = confirm@{ frame ->
                    val limits = config?.limits ?: return@confirm
                    if (busy || pending != null || crop !== selection) return@confirm
                    val current = draft
                    val remainingBytes = limits.maxTotalImageBytes - current.imageBytes
                    busy = true
                    cropError = null
                    scope.launch {
                        try {
                            val page = withContext(Dispatchers.IO) {
                                receiptCropBitmapWork.withLock {
                                    selection.media.encode(frame, limits, remainingBytes) { checkCropOwner() }
                                }
                            }
                            checkCropOwner()
                            if (pending != null || crop !== selection) return@launch
                            draft = current.addPage(selection.groupId, page, config?.limits ?: limits)
                            closeCrop()
                        } catch (error: ReceiptApiException) {
                            cropError = messageFor(error)
                        } catch (_: IOException) {
                            cropError = "画像を準備できません。範囲を変えるか、画像を選び直してください。"
                        } finally {
                            busy = false
                        }
                        if (crop == null) openNextImage()
                    }
                },
            )
        }
        return
    }

    if (localResults != null && accountId != null) {
        when (val destination = LocalReceiptDestination.decode(savedDestination, ownerKey)) {
            LocalReceiptDestination.History -> {
                routeState.SaveableStateProvider("history") {
                    LocalReceiptHistoryScreen(localResults, revision = reload, onBack = { openLocal(null) }) { id ->
                        openLocal(LocalReceiptDestination.Result(id))
                    }
                }
                return
            }
            is LocalReceiptDestination.Result -> {
                LocalReceiptJobScreen(
                    localResults, destination, accountId, finance,
                    onOpenDocument = { openLocal(destination.copy(document = it)) },
                    onBack = {
                        openLocal(if (destination.document == null) LocalReceiptDestination.History
                            else destination.copy(document = null))
                    },
                )
                return
            }
            null -> Unit
        }
    }

    if (confirming && workflow != null && pendingLoaded && pending == null && draft.imageCount > 0) {
        val walletSource = remember(context, accountId) {
            (context as? CreditWalletOwner)?.creditWalletSource?.takeIf { it.accountId == accountId }
        }
        ReceiptConfirmation(draft, config, mode, configLoading, configError, message, busy, walletSource, diagnostics,
            onMode = { mode = it }, onRefresh = { reload++ }, onBack = { confirming = false },
            onSend = send@{ approvedConfig, approvedQuote ->
                if (busy || configLoading || config !== approvedConfig || mode != approvedQuote.mode ||
                    pending != null || !pendingLoaded
                ) return@send
                busy = true
                val snapshot = draft.groups
                scope.launch {
                    try {
                        val next = withContext(Dispatchers.IO) { workflow.submit(approvedConfig, approvedQuote, snapshot) }
                        progress = next
                        pending = next.pending
                        draft = ReceiptDraft()
                        confirming = false
                        message = null
                    } catch (error: ReceiptApiException) {
                        message = messageFor(error)
                        if (error.code == "receipt_already_pending") {
                            try {
                                pending = withContext(Dispatchers.IO) { workflow.pending() }
                                if (pending != null) confirming = false
                            } catch (_: IOException) {
                                pendingLoaded = false
                                message = "保存した受付番号を確認できません。再起動後に確認してください。"
                            }
                        }
                        if (error.status == 409 || error.code == "receipt_intake_paused") {
                            configLoading = true
                            reload++
                        }
                    } catch (_: IOException) {
                        message = "受付番号の保存を確認できませんでした。送信前に受付状況を確認してください。"
                        try {
                            pending = withContext(Dispatchers.IO) { workflow.pending() }
                            if (pending != null) confirming = false
                        } catch (_: IOException) {
                            pendingLoaded = false
                        }
                    } finally {
                        busy = false
                    }
                }
            },
        )
        return
    }

    fun goBack() {
        if (busy) return
        if (draft.imageCount > 0) discard = true else onBack()
    }

    BackHandler(enabled = busy || draft.imageCount > 0) { goBack() }
    val confirmationFooter: (@Composable () -> Unit)? = if (workflow != null && pending == null &&
        draft.imageCount > 0 && pendingLoaded
    ) {
        {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Button(
                    onClick = {
                        if (!busy && !configLoading && config?.intakePaused == false && pendingLoaded && pending == null) {
                            confirming = true
                        }
                    },
                    enabled = !busy && !configLoading && config?.intakePaused == false,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp).heightIn(min = 48.dp),
                ) { Text("送信内容を確認") }
            }
        }
    } else null
    ReceiptPage("AIレシート", draftScroll, ::goBack, confirmationFooter) {
        message?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            if (diagnostics != null && pending == null) ReceiptDiagnosticsPanel(diagnostics)
        }
        if (busy) CircularProgressIndicator()

        val currentPending = pending
        if (currentPending != null && workflow != null) {
            val current = progress?.takeIf { it.pending == currentPending }
            Text("受付状況", style = MaterialTheme.typography.titleLarge)
            when (current) {
                null, is ReceiptProgress.Awaiting -> Text("受付の結果を確認しています。同じ画像を送信し直す必要はありません。")
                is ReceiptProgress.Absent -> Text("サーバーで受付を確認できませんでした。再確認するか、この受付を閉じます。")
                is ReceiptProgress.Observed -> ReceiptJobReview(current.job, accountId, finance, busy) { busy = it }
            }
            OutlinedButton(onClick = { recheck += 1 }, enabled = !busy) { Text("受付状況を再確認") }
            if (current != null && (current is ReceiptProgress.Absent ||
                current is ReceiptProgress.Observed && current.job.state.terminal && current.job.settled)
            ) {
                Button(enabled = !busy, onClick = { closing = current }) { Text("受付を閉じる") }
            }
            closing?.let { confirmed ->
                AlertDialog(
                    onDismissRequest = { closing = null },
                    title = { Text("受付の確認を終了しますか？") },
                    text = {
                        Text(if (confirmed is ReceiptProgress.Absent) {
                            "サーバーで受付を確認できなかったため、この受付番号の確認を終了します。"
                        } else {
                            "確認できる解析結果を端末に保存します。"
                        })
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            closing = null
                            if (busy) return@TextButton
                            busy = true
                            scope.launch {
                                try {
                                    val finished = withContext(Dispatchers.IO) {
                                        workflow.finish(confirmed, localResults)
                                    }
                                    if (finished) {
                                        pending = null
                                        progress = null
                                        message = null
                                        reload += 1
                                    } else {
                                        message = "受付状況を再確認してください。"
                                    }
                                } catch (_: IOException) {
                                    message = "受付状況を保存できませんでした。"
                                } finally {
                                    busy = false
                                }
                            }
                        }) { Text("終了する") }
                    },
                    dismissButton = { TextButton(onClick = { closing = null }) { Text("戻る") } },
                )
            }
            if (localResults != null) ReceiptSecondaryAction("端末に保存した結果", !busy) {
                openLocal(LocalReceiptDestination.History)
            }
            return@ReceiptPage
        }

        val currentConfig = config
        if (configLoading && !busy) CircularProgressIndicator()
        if (configError != null || currentConfig?.intakePaused == true) ReceiptSection {
            Text(configError ?: "新しい画像の受付を一時停止しています。", color = MaterialTheme.colorScheme.error)
            ReceiptSecondaryAction("受付設定を再確認", !busy && !configLoading) { reload++ }
        }
        ReceiptSection {
            if (draft.groups.isEmpty()) {
                ReceiptHeading("画像を追加")
                ReceiptCopy("長いレシートは、続きが少し重なるように分けて撮影できます。")
            } else {
                ReceiptHeading("送る書類")
                ReceiptCopy("書類 ${draft.groups.size}件 · 画像 ${draft.imageCount}枚")
            }
        }
        if (workflow == null) Text("画像を送信するには、本人確認済みのアカウントが必要です。")

        val editable = !busy && !configLoading && currentConfig?.intakePaused == false && pendingLoaded
        for ((groupIndex, group) in draft.groups.withIndex()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("書類 ${groupIndex + 1} · ${group.images.size}枚", style = MaterialTheme.typography.titleMedium)
                    for ((pageIndex, page) in group.images.withIndex()) {
                        key(page.id) {
                            val pageLabel = "書類 ${groupIndex + 1}のページ ${pageIndex + 1}"
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    Modifier.weight(1f)
                                        .clickable(enabled = !busy, role = Role.Button) {
                                            draftPreview = ReceiptDraftSelection(page, pageLabel)
                                        }
                                        .semantics { contentDescription = "${pageLabel}を拡大" },
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ReceiptDraftThumbnail(page)
                                    Column(Modifier.weight(1f)) {
                                        Text("ページ ${pageIndex + 1}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${page.width} × ${page.height}",
                                            style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (pageIndex > 0) {
                                    TextButton(onClick = { draft = draft.movePageUp(group.id, pageIndex) }, enabled = editable) {
                                        Text("上へ")
                                    }
                                }
                                TextButton(onClick = { draft = draft.removePage(group.id, page.id) }, enabled = editable) {
                                    Text("外す")
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = { imageMenu = ReceiptImageMenu(group.id) },
                        enabled = editable && currentConfig != null && draft.remainingImages(currentConfig.limits, group.id) > 0,
                    ) { Text("同じ書類のページを追加") }
                }
            }
        }
        val canAddDocument = editable && currentConfig != null && draft.remainingImages(currentConfig.limits, null) > 0
        if (draft.groups.isEmpty()) {
            ReceiptSection { ReceiptImageSourceButtons(canAddDocument) { chooseImages(it) } }
        } else {
            ReceiptSecondaryAction("別の書類を追加", canAddDocument) { imageMenu = ReceiptImageMenu(null) }
            ReceiptCopy("別の書類はそれぞれの書類としてまとめて送信します。")
        }
        if (localResults != null) ReceiptSection {
            ReceiptSecondaryAction("端末に保存した結果", !busy) { openLocal(LocalReceiptDestination.History) }
        }
        imageMenu?.let { menu ->
            AlertDialog(
                onDismissRequest = { imageMenu = null },
                title = { Text(if (menu.groupId == null) "別の書類を追加" else "同じ書類のページを追加") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReceiptImageSourceButtons(editable) { chooseImages(it, menu.groupId) }
                    }
                },
                confirmButton = { TextButton(onClick = { imageMenu = null }) { Text("キャンセル") } },
            )
        }
        if (discard) {
            AlertDialog(
                onDismissRequest = { discard = false },
                title = { Text("選んだ画像を破棄しますか？") },
                text = { Text("まだ送信していない画像と並び順を削除します。") },
                confirmButton = { TextButton(onClick = onBack) { Text("破棄して戻る") } },
                dismissButton = { TextButton(onClick = { discard = false }) { Text("キャンセル") } },
            )
        }
    }
}

@Composable
internal fun ReceiptJobSummary(job: ReceiptJob) {
    Text(when (job.state) {
        ReceiptJobState.COMPLETED -> "解析が完了しました。"
        ReceiptJobState.PARTIAL -> "一部の画像を解析できました。"
        ReceiptJobState.FAILED, ReceiptJobState.CANCELLED, ReceiptJobState.EXPIRED -> "解析を完了できませんでした。"
        else -> "解析中です。戻っても、この画面から受付状況を確認できます。"
    })
    Text(if (job.finalCredit == null) "最大 ${job.maximumCredit} CR" else "使用 ${job.finalCredit} CR")
    if (job.resultExpired) Text("結果を取得できる期間が終了しました。")
}

@Composable
internal fun ReceiptJobReview(
    job: ReceiptJob,
    accountId: String?,
    finance: ReceiptFinanceTarget?,
    busy: Boolean,
    selectedDocument: ReceiptDocumentSelection? = null,
    onPosting: (Boolean) -> Unit,
) {
    if (selectedDocument == null) ReceiptJobSummary(job)
    var expanded by remember(job.id) { mutableStateOf<Pair<String, Int>?>(null) }
    var edits by remember(job.id, job.groups) { mutableStateOf<Map<Pair<String, Int>, ReceiptReviewEdits>>(emptyMap()) }
    var posting by remember(job.id) { mutableStateOf(false) }
    var posted by remember(job.id) { mutableStateOf<Set<Pair<String, Int>>>(emptySet()) }
    var postError by remember(job.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = posting) {}
    postError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    for ((index, group) in job.groups.withIndex()) {
        if (selectedDocument != null && selectedDocument.groupId != group.id) continue
        val documents = group.documents ?: continue
        if (selectedDocument == null) Text("レシート ${index + 1}", style = MaterialTheme.typography.titleMedium)
        for ((documentIndex, document) in documents.withIndex()) {
            if (selectedDocument != null && selectedDocument.index != documentIndex) continue
            val key = group.id to documentIndex
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${documentTypeName(document.documentType)} · ${receiptDocumentStatus(document.status)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp)
                    val pages = document.sourceImageIds.mapNotNull { receiptPageId.matchEntire(it)?.groupValues?.get(1) }
                    if (pages.isNotEmpty()) ReceiptCopy("対象ページ ${pages.joinToString("・")}")
                    when (document.quality) {
                        ReceiptQuality.Blur -> ReceiptCopy("ぼけのため読み取れませんでした。")
                        ReceiptQuality.Glare -> ReceiptCopy("反射のため読み取れませんでした。")
                        null -> Unit
                    }
                    document.merchant?.let { ReceiptHeading(it) }
                    document.date?.let { ReceiptCopy(it) }
                    document.totalMinor?.let { ReceiptCopy("合計 ${receiptAmount(document.currency, it)}") }
                    val canPost = finance != null && accountId != null && job.state.terminal && job.settled && !job.resultExpired &&
                        canImportReceipt(document) && (document.items.isNotEmpty() || document.totalMinor?.let { it > 0 } == true)
                    if (selectedDocument == null && (canPost || document.items.isNotEmpty() || document.payments.isNotEmpty())) {
                        TextButton(enabled = !busy, onClick = { expanded = if (expanded == key) null else key }) {
                            Text(if (expanded == key) "明細を閉じる" else "明細を表示")
                        }
                    }
                    if (selectedDocument != null || expanded == key) {
                        if (!canPost) {
                            for (item in document.items) ReceiptCopy(
                                "${item.name ?: "品目不明"} · ${receiptAmount(document.currency, item.amountMinor)}",
                            )
                        }
                        for (payment in document.payments) {
                            val lastFour = payment.lastFour?.takeIf(receiptCardLastFour::matches)
                            val method = payment.label ?: payment.brand ?: payment.method ?: "支払い方法不明"
                            val masked = lastFour?.let { "（下4桁 $it）" }.orEmpty()
                            ReceiptCopy("$method$masked · ${receiptAmount(document.currency, payment.amountMinor)}")
                        }
                        if (canPost && finance != null && accountId != null) {
                            if (key in posted) Text("登録済みです。") else androidx.compose.runtime.key(key, document) {
                                ReceiptExpenseReview(
                                    document, finance, edits[key] ?: ReceiptReviewEdits(initialReceiptItems(document)),
                                    onEdits = { edits = edits + (key to it) }, busy = busy || posting,
                                ) { rows, selectedAccount, ledger, categories ->
                                    if (posting) return@ReceiptExpenseReview
                                    posting = true
                                    onPosting(true)
                                    postError = null
                                    val importId = "tx_receipt_${receiptOwnerKey("$accountId\n${job.id}\n${group.id}\n$documentIndex")}"
                                    rows.forEachIndexed { rowIndex, row -> row.put("id", "${importId}_$rowIndex") }
                                    scope.launch {
                                        try {
                                            val changed = withContext(Dispatchers.IO) {
                                                finance.repository.postReceiptExpenses(rows, importId, selectedAccount, ledger, categories)
                                            }
                                            finance.onChanged(changed)
                                            edits = edits - key
                                            posted = posted + key
                                        } catch (_: ReceiptExpenseAlreadyPostedException) {
                                            posted = posted + key
                                        } catch (_: FinanceConflictException) {
                                            postError = "口座やカテゴリが変更されました。選択を確認してください。"
                                            try {
                                                finance.onChanged(withContext(Dispatchers.IO) { finance.repository.load() })
                                            } catch (_: android.database.sqlite.SQLiteException) {
                                                postError = "家計データを読み込み直せませんでした。"
                                            }
                                        } catch (_: IllegalArgumentException) {
                                            postError = "登録内容を確認してください。"
                                        } catch (_: android.database.sqlite.SQLiteException) {
                                            postError = "支出を保存できませんでした。もう一度お試しください。"
                                        } finally {
                                            posting = false
                                            onPosting(false)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (selectedDocument == null && job.state.terminal) Text("この画面で結果を確認できます。取引は自動で登録されません。")
}

private val receiptPageId = Regex("g\\d+-p(\\d+)")

internal fun receiptAmount(currency: String?, amount: Long?): String = when {
    amount == null || currency.isNullOrEmpty() -> "不明"
    currency == "JPY" -> "¥" + NumberFormat.getIntegerInstance(Locale.JAPAN).format(amount)
    else -> "日本円以外"
}

private fun messageFor(error: ReceiptApiException): String = when (error.code) {
    "login_required", "account_changed" -> "同じアカウントでログインを確認してください。"
    "receipt_intake_paused" -> "現在、新しいレシートの受付を停止しています。"
    "invalid_receipt_request" -> "画像の種類・容量・枚数を確認してください。"
    "quote_changed" -> "解析料金が変わりました。更新後の見積もりを確認してください。"
    "receipt_already_pending" -> "受付済みのレシートがあります。先に状況を確認してください。"
    "insufficient_credit" -> "クレジット残高が不足しています。"
    else -> "レシートの処理状況を取得できませんでした。"
}

internal val ReceiptMode.title: String
    get() = when (this) {
        ReceiptMode.Standard -> "通常"
        ReceiptMode.Background -> "おまかせ"
        ReceiptMode.Batch -> "一括"
    }
