package com.disnana.manechan.nativeapp.lock

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.Closeable
import java.io.File
import java.io.IOException

internal const val receiptCameraGrantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

class ReceiptCameraFileProvider : FileProvider()

internal class ReceiptCameraCapture private constructor(
    private val context: Context,
    private val file: File,
    val uri: Uri,
) : Closeable {
    fun revokeGrant() {
        try {
            context.revokeUriPermission(uri, receiptCameraGrantFlags)
        } catch (_: SecurityException) {
            // The receiving activity may already have revoked its temporary access.
        }
    }

    override fun close() {
        try {
            revokeGrant()
        } finally {
            file.delete()
        }
    }

    companion object {
        private var initialized = false

        /** Called on the UI thread, immediately before launching the system camera. */
        fun create(context: Context): ReceiptCameraCapture {
            val app = context.applicationContext
            val directory = File(app.cacheDir, "receipt-camera")
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Camera cache unavailable")
            if (!initialized) {
                directory.listFiles()?.forEach { file ->
                    if (file.isFile && file.name.startsWith("capture-") && file.extension == "jpg") file.delete()
                }
                initialized = true
            }
            val output = File.createTempFile("capture-", ".jpg", directory)
            try {
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.receipt-camera", output)
                return ReceiptCameraCapture(app, output, uri)
            } catch (error: RuntimeException) {
                output.delete()
                throw error
            }
        }
    }
}
