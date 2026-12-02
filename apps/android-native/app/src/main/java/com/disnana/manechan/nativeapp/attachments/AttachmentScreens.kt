package com.disnana.manechan.nativeapp.attachments

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.disnana.manechan.nativeapp.lock.DocumentDestination
import com.disnana.manechan.nativeapp.lock.DocumentOperation
import com.disnana.manechan.nativeapp.lock.DocumentPurpose
import com.disnana.manechan.nativeapp.lock.DocumentScope
import com.disnana.manechan.nativeapp.lock.rememberCreateManeDocument
import com.disnana.manechan.nativeapp.lock.rememberOpenManeDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransactionAttachmentsScreen(
    transactionId: String,
    title: String,
    onBack: () -> Unit,
    generation: String? = null,
    documentVisit: String,
    withOwner: (() -> Unit) -> Unit = { it() },
) {
    val context = LocalContext.current
    val store = remember(context, generation) { TransactionAttachmentStore(context, generation) }
    val scope = rememberCoroutineScope()
    var attachments by remember(transactionId, generation) { mutableStateOf<List<TransactionAttachment>>(emptyList()) }
    var busy by remember(transactionId, generation) { mutableStateOf(true) }
    var error by remember(transactionId, generation) { mutableStateOf<String?>(null) }
    var requestRevision by remember(transactionId, generation) { mutableIntStateOf(0) }
    var expandedName by rememberSaveable(transactionId, generation) { mutableStateOf<String?>(null) }
    var confirmRemoval by rememberSaveable(transactionId, generation) { mutableStateOf<String?>(null) }
    var exportName by remember(transactionId, generation) { mutableStateOf<String?>(null) }
    var documentOwner by remember { mutableStateOf<String?>(null) }
    val ownerToken = "${generation ?: "legacy"}:$transactionId"

    fun update(operation: () -> Unit = {}) {
        val revision = ++requestRevision
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var loaded = emptyList<TransactionAttachment>()
                    withOwner {
                        operation()
                        loaded = store.list(transactionId)
                    }
                    loaded
                }
            }
            if (requestRevision != revision) return@launch
            result.onSuccess { attachments = it }.onFailure {
                error = (it as? AttachmentException)?.message ?: "画像を処理できませんでした。空き容量とファイルを確認してください。"
            }
            busy = false
        }
    }

    LaunchedEffect(transactionId, generation) {
        if (requestRevision == 0) update()
    }
    val picker = rememberOpenManeDocument(
        DocumentDestination(documentVisit, DocumentPurpose.ADD_IMAGE, DocumentScope.Attachment(generation, transactionId)),
    ) { uri ->
        if (uri != null) update { store.save(transactionId, uri) }
    }
    val onExport = { uri: android.net.Uri? ->
        val name = exportName
        val matchesOwner = documentOwner == ownerToken
        exportName = null
        documentOwner = null
        if (matchesOwner && name != null && uri != null) update { store.export(transactionId, name, uri) }
    }
    val exportPng = rememberCreateManeDocument(DocumentOperation.SAVE_PNG, onExport)
    val exportJpeg = rememberCreateManeDocument(DocumentOperation.SAVE_JPEG, onExport)
    BackHandler(enabled = busy) {}

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("添付画像") },
            navigationIcon = {
                IconButton(onClick = onBack, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            windowInsets = WindowInsets(0),
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "${attachments.size} / ${AttachmentLimit}枚 · JPEG・PNG",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            error?.let { message ->
                item { Text(message, color = MaterialTheme.colorScheme.error) }
            }
            if (!busy && attachments.isEmpty()) {
                item { Text("取引にレシートや明細の画像を追加できます。") }
            }
            items(attachments, key = { it.name }) { attachment ->
                val index = attachments.indexOf(attachment) + 1
                ListItem(
                    modifier = Modifier.clickable(enabled = !busy, role = Role.Button) { expandedName = attachment.name },
                    leadingContent = {
                        AttachmentBitmap(attachment, 160, "添付画像 $index", Modifier.size(56.dp))
                    },
                    headlineContent = { Text("添付画像 $index") },
                    supportingContent = {
                        val sizeKiB = (attachment.bytes + 1023) / 1024
                        Text("${attachment.file.extension.uppercase()} · ${sizeKiB} KiB")
                    },
                    trailingContent = {
                        TextButton(
                            onClick = { confirmRemoval = attachment.name },
                            enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "画像 $index を削除" },
                        ) {
                            Text("削除", Modifier.clearAndSetSemantics {})
                        }
                    },
                )
                HorizontalDivider()
            }
            item {
                Button(
                    onClick = { picker.launch(arrayOf("image/jpeg", "image/png")) },
                    enabled = !busy && attachments.size < AttachmentLimit,
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("画像を追加")
                }
            }
        }
    }

    attachments.firstOrNull { it.name == expandedName }?.let { attachment ->
        AttachmentPreview(attachment, onClose = { expandedName = null }) {
            expandedName = null
            exportName = attachment.name
            documentOwner = ownerToken
            val fileName = "mane-attachment.${attachment.file.extension}"
            if (attachment.file.extension == "png") exportPng.launch(fileName) else exportJpeg.launch(fileName)
        }
    }
    confirmRemoval?.let { name ->
        AlertDialog(
            onDismissRequest = { confirmRemoval = null },
            title = { Text("添付画像を削除しますか？") },
            text = { Text("この取引に保存された画像を削除します。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoval = null
                    update { store.remove(transactionId, name) }
                }) { Text("削除する") }
            },
            dismissButton = { TextButton(onClick = { confirmRemoval = null }) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun AttachmentPreview(attachment: TransactionAttachment, onClose: () -> Unit, onSave: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = onClose,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("閉じる")
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onSave) { Text("画像を保存") }
                    }
                }
                AttachmentBitmap(attachment, 1600, "添付画像", Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun AttachmentBitmap(attachment: TransactionAttachment, maxEdge: Int, label: String, modifier: Modifier) {
    var finished by remember(attachment) { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, attachment, maxEdge) {
        value = withContext(Dispatchers.IO) {
            runCatching { BoundedAttachmentBitmap.decode(attachment.file, maxEdge).asImageBitmap() }.getOrNull()
        }
        finished = true
    }
    val image = bitmap
    if (image != null) {
        Image(image, contentDescription = label, modifier = modifier, contentScale = ContentScale.Fit)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            if (finished) Text("画像を表示できません", style = MaterialTheme.typography.bodySmall)
            else CircularProgressIndicator(Modifier.size(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AttachmentCompressionSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var settings by remember(context) { mutableStateOf(AttachmentCompressionSettings.load(context)) }
    fun change(value: AttachmentCompressionSettings) {
        value.save(context)
        settings = value
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("添付画像の圧縮") },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            windowInsets = WindowInsets(0),
        )
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            item {
                Text(
                    "新しく添付する画像に適用されます。保存できるサイズは1枚につき8 MiBまでです。",
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(CompressionMode.entries) { mode ->
                val selected = settings.mode == mode
                ListItem(
                    modifier = Modifier.selectable(selected = selected, role = Role.RadioButton) { change(settings.copy(mode = mode)) },
                    leadingContent = { RadioButton(selected = selected, onClick = null) },
                    headlineContent = { Text(mode.title) },
                    supportingContent = { Text(mode.detail) },
                )
            }
            if (settings.mode == CompressionMode.Lossy) {
                item {
                    HorizontalDivider()
                    Text("圧縮の優先項目", Modifier.padding(16.dp), style = MaterialTheme.typography.titleSmall)
                }
                items(CompressionPreset.entries) { preset ->
                    val selected = settings.preset == preset
                    ListItem(
                        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton) { change(settings.copy(preset = preset)) },
                        leadingContent = { RadioButton(selected = selected, onClick = null) },
                        headlineContent = { Text(preset.title) },
                    )
                }
            }
        }
    }
}
