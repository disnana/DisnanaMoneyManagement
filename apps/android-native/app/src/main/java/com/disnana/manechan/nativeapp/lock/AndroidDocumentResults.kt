package com.disnana.manechan.nativeapp.lock

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.fragment.app.FragmentActivity
import java.io.Closeable
import java.io.IOException

internal val LocalDocumentResults = compositionLocalOf<AndroidDocumentResults> {
    error("Document operations require the Mane content Activity.")
}

internal class DocumentLaunch<Input>(val launch: (Input) -> Boolean)

internal enum class ManeImageSource { Camera, Gallery, File }

internal data class ImagePickerRequest(val source: ManeImageSource, val limit: Int)

internal class ManeImageSelection(val uri: Uri, private val capture: ReceiptCameraCapture? = null) : Closeable {
    override fun close() { capture?.close() }
}

internal class AndroidDocumentResults(
    activity: FragmentActivity,
    private val session: LockSession,
) {
    private var activityResumed = false
    var resumeRevision by mutableLongStateOf(0L)
        private set
    private var wasAuthorized = false
    private val gate = session.documents
    private val registry = activity.activityResultRegistry
    private val application = activity.applicationContext

    private val pick = registry.register(
        DocumentOperation.OPEN.registryKey,
        activity,
        ActivityResultContracts.OpenDocument(),
    ) { selected -> receive(DocumentOperation.OPEN, selected?.let(::listOf)) }

    private val pickMultiple = registry.register(
        DocumentOperation.OPEN_MULTIPLE.registryKey,
        activity,
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { selected -> receive(DocumentOperation.OPEN_MULTIPLE, selected.takeIf { it.isNotEmpty() }) }

    private val pickPhoto = registry.register(
        DocumentOperation.PICK_PHOTO.registryKey,
        activity,
        ActivityResultContracts.PickVisualMedia(),
    ) { selected -> receive(DocumentOperation.PICK_PHOTO, selected?.let(::listOf)) }

    private val pickMultiplePhotos = registry.register(
        DocumentOperation.PICK_MULTIPLE_PHOTOS.registryKey,
        activity,
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { selected -> receive(DocumentOperation.PICK_MULTIPLE_PHOTOS, selected.takeIf { it.isNotEmpty() }) }

    private val camera = registry.register(
        DocumentOperation.TAKE_PHOTO.registryKey,
        activity,
        object : ActivityResultContracts.TakePicture() {
            override fun createIntent(context: Context, input: Uri): Intent =
                super.createIntent(context, input).apply {
                    clipData = ClipData.newRawUri("receipt photo", input)
                    addFlags(receiptCameraGrantFlags)
                }
        },
    ) { taken ->
        val capture = session.cameraCapture
        session.cameraCapture = null
        if (taken && capture != null) {
            capture.revokeGrant()
            receive(DocumentOperation.TAKE_PHOTO, listOf(capture.uri), capture::close)
        } else {
            capture?.close()
            receive(DocumentOperation.TAKE_PHOTO, null)
            if (taken) session.showNotice("撮影結果を開けませんでした", "もう一度撮影してください。")
        }
    }

    private val create = DocumentOperation.entries.mapNotNull { operation ->
        operation.mimeType?.let { mime ->
            operation to registry.register(
                operation.registryKey, activity, ActivityResultContracts.CreateDocument(mime),
            ) { selected -> receive(operation, selected?.let(::listOf)) }
        }
    }.toMap()

    init {
        gate.pause()
    }

    fun paused() {
        activityResumed = false
        gate.pause()
    }

    /** Call after the lock state has processed the trusted post-resume timestamp. */
    fun resumed(lockedAtResume: Boolean) {
        activityResumed = true
        gate.resumed(authorized = foregroundAuthorized(), relocked = lockedAtResume)
        resumeRevision++
        reportReselection()
    }

    fun synchronizeAuthorization() {
        val authorized = foregroundAuthorized()
        gate.authorizationChanged(authorized)
        if (authorized != wasAuthorized) {
            wasAuthorized = authorized
            resumeRevision++
        }
        reportReselection()
    }

    fun closeOwner(owner: Any) {
        gate.ownerClosed(owner)
        reportReselection()
    }

    fun currentVisit(visit: String, unavailablePurpose: DocumentPurpose?) {
        gate.currentVisit(visit, unavailablePurpose)
        reportReselection()
    }

    fun reconnect(destination: DocumentDestination, owner: Any, onResult: (Uri?) -> Unit) {
        gate.reconnect(destination, owner) { onResult(it?.singleOrNull()) }
        reportReselection()
    }

    fun open(owner: Any, types: Array<String>, destination: DocumentDestination?, onResult: (Uri?) -> Unit): Boolean =
        launch(DocumentOperation.OPEN, owner, { onResult(it?.singleOrNull()) }, destination) { pick.launch(types) }

    fun openImages(owner: Any, request: ImagePickerRequest, onResult: (List<ManeImageSelection>) -> Unit): Boolean {
        if (request.source == ManeImageSource.Camera) return takePhoto(owner, onResult)
        val deliver: (List<Uri>?) -> Unit = { selection -> onResult(selection.orEmpty().map { ManeImageSelection(it) }) }
        val multiple = request.limit > 1
        if (request.source == ManeImageSource.Gallery) {
            val operation = if (multiple) DocumentOperation.PICK_MULTIPLE_PHOTOS else DocumentOperation.PICK_PHOTO
            val picker = if (multiple) pickMultiplePhotos else pickPhoto
            val images = PickVisualMediaRequest.Builder()
                .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                .apply { if (multiple) setMaxItems(request.limit) }
                .build()
            return launch(operation, owner, deliver) { picker.launch(images) }
        }
        val types = arrayOf("image/jpeg", "image/png")
        return if (multiple) {
            launch(DocumentOperation.OPEN_MULTIPLE, owner, deliver) { pickMultiple.launch(types) }
        } else {
            open(owner, types, null) { deliver(it?.let(::listOf)) }
        }
    }

    private fun takePhoto(owner: Any, onResult: (List<ManeImageSelection>) -> Unit): Boolean {
        var capture: ReceiptCameraCapture? = null
        val started = launch(DocumentOperation.TAKE_PHOTO, owner, { selection ->
            val uri = selection?.singleOrNull()
            onResult(if (uri == null) emptyList() else listOf(ManeImageSelection(uri, checkNotNull(capture))))
        }) {
            capture = ReceiptCameraCapture.create(application)
            session.cameraCapture = capture
            camera.launch(checkNotNull(capture).uri)
        }
        if (!started && capture != null) {
            session.cameraCapture = null
            capture?.close()
        }
        return started
    }

    fun create(operation: DocumentOperation, owner: Any, fileName: String, onResult: (Uri?) -> Unit): Boolean =
        launch(operation, owner, { onResult(it?.singleOrNull()) }) { create.getValue(operation).launch(fileName) }

    private fun foregroundAuthorized() = activityResumed &&
        session.state.visibility == LockVisibility.FOREGROUND && !session.state.showCover

    private fun receive(operation: DocumentOperation, selected: List<Uri>?, onDiscard: (() -> Unit)? = null) {
        // ActivityResultRegistry can call here before this Activity reaches onPostResume.
        gate.authorizationChanged(foregroundAuthorized())
        gate.receive(operation, selected, onDiscard)
        reportReselection()
    }

    private fun launch(
        operation: DocumentOperation,
        owner: Any,
        onResult: (List<Uri>?) -> Unit,
        destination: DocumentDestination? = null,
        start: () -> Unit,
    ): Boolean {
        val id = gate.begin(operation, owner, destination, onResult)
        if (id == null) {
            if (foregroundAuthorized()) {
                onResult(null)
                session.showNotice("ファイル選択は実行中です", "現在のファイル操作が終わってから、もう一度お試しください。")
            }
            return false
        }
        return try {
            start()
            true
        } catch (error: Exception) {
            if (error !is RuntimeException && error !is IOException) throw error
            gate.launchFailed(id)
            if (operation == DocumentOperation.TAKE_PHOTO) {
                session.showNotice("カメラを起動できませんでした", "写真かファイルから画像を選べます。")
            } else {
                session.showNotice("ファイル選択を開けませんでした", "端末のファイルアプリを確認してください。")
            }
            false
        }
    }

    private fun reportReselection() {
        if (foregroundAuthorized() && session.notice == null && gate.takeReselection()) {
            session.showNotice("ファイルを選び直してください", "画面の保護や再起動の後は、もう一度ファイルを選ぶか、書き出しを開始してください。")
        }
    }
}

@Composable
internal fun rememberOpenManeImages(onResult: (List<ManeImageSelection>) -> Unit): DocumentLaunch<ImagePickerRequest> {
    val broker = LocalDocumentResults.current
    val owner = rememberDocumentOwner(broker)
    val handler = rememberUpdatedState(onResult)
    return remember(broker, owner) {
        DocumentLaunch { request -> broker.openImages(owner, request) { handler.value(it) } }
    }
}

@Composable
internal fun rememberOpenManeDocument(
    destination: DocumentDestination? = null,
    onResult: (Uri?) -> Unit,
): DocumentLaunch<Array<String>> {
    val broker = LocalDocumentResults.current
    val owner = rememberDocumentOwner(broker)
    val handler = rememberUpdatedState(onResult)
    if (destination != null) {
        LaunchedEffect(broker, owner, destination, broker.resumeRevision) {
            broker.reconnect(destination, owner) { handler.value(it) }
        }
    }
    val currentDestination = rememberUpdatedState(destination)
    return remember(broker, owner) {
        DocumentLaunch { types -> broker.open(owner, types, currentDestination.value) { handler.value(it) } }
    }
}

@Composable
internal fun rememberCreateManeDocument(
    operation: DocumentOperation,
    onResult: (Uri?) -> Unit,
): DocumentLaunch<String> {
    val broker = LocalDocumentResults.current
    val owner = rememberDocumentOwner(broker)
    val handler = rememberUpdatedState(onResult)
    return remember(broker, owner, operation) {
        DocumentLaunch { name -> broker.create(operation, owner, name) { handler.value(it) } }
    }
}

@Composable
private fun rememberDocumentOwner(broker: AndroidDocumentResults): Any {
    val owner = remember(broker) { Any() }
    DisposableEffect(broker, owner) { onDispose { broker.closeOwner(owner) } }
    return owner
}
