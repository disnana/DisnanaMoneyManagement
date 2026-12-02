package com.disnana.manechan.nativeapp.flows

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.R

internal val LocalBackButtonHaptics = compositionLocalOf { false }

@Composable
internal fun ManeBackButton(onBack: () -> Unit, label: String = "戻る", outlined: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalBackButtonHaptics.current
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(if (outlined) 8.dp else 12.dp)
    val outline = if (colors.background.luminance() < 0.5f) colors.outlineVariant else colors.outline.copy(alpha = 112f / 255f)
    Box(
        Modifier.size(48.dp)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                if (outlined && haptics) runCatching {
                    val segmentWorked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                        view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                    if (!segmentWorked) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    Unit
                }
                onBack()
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(if (outlined) 32.dp else 44.dp)
                .background(if (pressed) colors.surfaceVariant else Color.Transparent, shape)
                .then(if (outlined) Modifier.border(1.dp, outline, shape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.mane_arrow_back), contentDescription = null,
                modifier = Modifier.size(if (outlined) 20.dp else 24.dp), tint = colors.onSurface)
        }
    }
}
