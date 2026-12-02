package com.disnana.manechan.nativeapp.receipt

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ReceiptDraftThumbnail(page: ReceiptImageInput) {
    ReceiptDraftImage(
        page, maximumEdge = 128, description = null, showFeedback = false,
        modifier = Modifier.width(48.dp).height(60.dp).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

@Composable
internal fun ReceiptDraftPreview(page: ReceiptImageInput, description: String, onClose: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ReceiptDraftImage(
                page, maximumEdge = 1280, description = description, showFeedback = true,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("閉じる") }
        }
    }
}

@Composable
private fun ReceiptDraftImage(
    page: ReceiptImageInput, maximumEdge: Int, description: String?, showFeedback: Boolean, modifier: Modifier,
) {
    val preview by produceState<Pair<Boolean, ImageBitmap?>>(false to null, page, maximumEdge) {
        value = false to null
        val bitmap = withContext(Dispatchers.IO) {
            val longest = maxOf(page.width, page.height)
            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                while ((longest + inSampleSize - 1) / inSampleSize > maximumEdge) {
                    inSampleSize *= 2
                }
            }
            BitmapFactory.decodeByteArray(page.bytes, 0, page.bytes.size, options)?.asImageBitmap()
        }
        value = true to bitmap
    }
    val (loaded, bitmap) = preview
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            bitmap != null -> Image(bitmap, contentDescription = description, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            showFeedback && !loaded -> CircularProgressIndicator()
            showFeedback -> Text("画像を表示できませんでした。")
        }
    }
}
