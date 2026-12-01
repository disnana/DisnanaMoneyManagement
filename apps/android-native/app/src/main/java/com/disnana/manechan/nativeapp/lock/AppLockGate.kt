package com.disnana.manechan.nativeapp.lock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun AppLockGate(
    session: LockSession,
    unlock: () -> Unit,
    synchronizeWindow: () -> Unit,
    content: @Composable () -> Unit,
) {
    val state = session.state
    val notice = session.notice
    val saveableRoutes = rememberSaveableStateHolder()
    SideEffect { synchronizeWindow() }
    Box(Modifier.fillMaxSize()) {
        // Do not load or compose finance on cold start or after an actual relock.
        if (!state.locked) {
            val contentModifier = if (state.showCover) {
                Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { }
            } else Modifier
            Box(contentModifier.fillMaxSize()) {
                saveableRoutes.SaveableStateProvider("finance", content)
            }
        }

        if (state.showCover) {
            val coverModifier = if (!state.locked) {
                Modifier.pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            } else Modifier
            Surface(coverModifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null,
                            modifier = Modifier.size(42.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("ロック中", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        if (state.locked && state.visibility == LockVisibility.FOREGROUND) {
                            if (notice != null) Text(notice.detail, textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = unlock, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("ロックを解除")
                            }
                        }
                    }
                }
            }
        }
    }

    if (notice != null && !state.showCover && state.visibility == LockVisibility.FOREGROUND) {
        AlertDialog(
            onDismissRequest = session::clearNotice,
            title = { Text(notice.title) },
            text = { Text(notice.detail) },
            confirmButton = { TextButton(onClick = session::clearNotice) { Text("閉じる") } },
        )
    }
}
