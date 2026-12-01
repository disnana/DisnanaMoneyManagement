package com.disnana.manechan.nativeapp

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.disnana.manechan.nativeapp.flows.SettingsTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Preserve the existing exported launcher component on in-place upgrades.
 * Only this trampoline and its sibling aliases are ever enabled or disabled.
 */
class MainActivity : LauncherEntryActivity()

open class LauncherEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, ManeContentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}

class LauncherUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching { NativeLauncherIcons(context).recover() }
        }
    }
}

private const val defaultIcon = "smile_mint"
private const val dontKill = PackageManager.DONT_KILL_APP
private const val enabledState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
private const val disabledState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED

private data class IconChoice(
    val id: String,
    val label: String,
    @DrawableRes val preview: Int,
    @DrawableRes val darkPreview: Int? = null,
) {
    val automatic get() = darkPreview != null
    val family get() = id.substringBeforeLast('_')
}

private val choices = listOf(
    IconChoice("smile_mint", "にっこり・ミント固定", R.drawable.mane_launcher_smile_mint_preview),
    IconChoice("smile_teal", "にっこり・深い青緑固定", R.drawable.mane_launcher_smile_teal_preview),
    IconChoice("smile_auto", "にっこり・自動", R.drawable.mane_launcher_smile_mint_preview, R.drawable.mane_launcher_smile_teal_preview),
    IconChoice("smirk_mint", "得意げ・ミント固定", R.drawable.mane_launcher_smirk_mint_preview),
    IconChoice("smirk_teal", "得意げ・深い青緑固定", R.drawable.mane_launcher_smirk_teal_preview),
    IconChoice("smirk_auto", "得意げ・自動", R.drawable.mane_launcher_smirk_mint_preview, R.drawable.mane_launcher_smirk_teal_preview),
    IconChoice("ledger_mint", "家計簿・ミント固定", R.drawable.mane_launcher_ledger_mint_preview),
    IconChoice("ledger_teal", "家計簿・深い青緑固定", R.drawable.mane_launcher_ledger_teal_preview),
    IconChoice("ledger_auto", "家計簿・自動", R.drawable.mane_launcher_ledger_mint_preview, R.drawable.mane_launcher_ledger_teal_preview),
    IconChoice("classic", "クラシック", R.drawable.mane_icon),
)

internal data class LauncherSelection(val selected: String?, val available: Set<String>, val fixedTone: String)

internal class NativeLauncherIcons(context: Context) {
    private val application = context.applicationContext
    private val manager = application.packageManager
    private val preferences = application.getSharedPreferences("mane-native-launcher", Context.MODE_PRIVATE)

    private val known = choices.associate { choice ->
        val component = if (choice.id == defaultIcon) ComponentName(application, MainActivity::class.java)
            else ComponentName(application.packageName, "${application.packageName}.LauncherIcon_${choice.id}")
        choice.id to component
    }

    @Suppress("DEPRECATION")
    private fun launcherNames(flags: Int): Set<String> =
        manager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(application.packageName),
            flags,
        ).map { it.activityInfo.name }.toSet()

    private fun available(): Map<String, ComponentName> {
        val names = launcherNames(PackageManager.MATCH_DISABLED_COMPONENTS)
        return known.filterValues { it.className in names }
    }

    private fun enabled(components: Map<String, ComponentName>): List<String> {
        val names = launcherNames(0)
        return components.filterValues { it.className in names }.keys.toList()
    }

    private fun preferred(enabled: List<String>): String? {
        val remembered = preferences.getString("lastVerifiedSelection", null)
        return remembered?.takeIf { it in enabled } ?: enabled.firstOrNull()
    }

    private fun currentTone(selected: String?): String = when {
        selected?.endsWith("_teal") == true -> "teal"
        selected?.endsWith("_mint") == true -> "mint"
        preferences.getString("lastFixedTone", "mint") == "teal" -> "teal"
        else -> "mint"
    }

    fun read(): LauncherSelection = synchronized(componentLock) {
        val all = available()
        val selected = preferred(enabled(all))
        LauncherSelection(selected, all.keys, currentTone(selected))
    }

    /** Reconcile only OS state. A restored preference cannot switch a healthy launcher. */
    fun recover() = synchronized(componentLock) {
        val all = available()
        val active = enabled(all)
        when {
            active.size == 1 -> Unit
            active.isNotEmpty() -> {
                val target = preferred(active) ?: return@synchronized
                selectLocked(all, target)
            }
            defaultIcon in all -> selectLocked(all, defaultIcon)
        }
    }

    fun select(id: String): LauncherSelection = synchronized(componentLock) {
        val all = available()
        selectLocked(all, id)
        LauncherSelection(id, all.keys, currentTone(id))
    }

    private fun selectLocked(all: Map<String, ComponentName>, id: String) {
        val target = requireNotNull(all[id])
        if (enabled(all) != listOf(id)) {
            if (Build.VERSION.SDK_INT >= 33) {
                manager.setComponentEnabledSettings(all.values.map { component ->
                    PackageManager.ComponentEnabledSetting(component, if (component == target) enabledState else disabledState, dontKill)
                })
            } else {
                // A partial failure may leave both icons available. Never disable the last working entry.
                manager.setComponentEnabledSetting(target, enabledState, dontKill)
                check(id in enabled(all))
                all.values.filter { it != target }.forEach { component ->
                    manager.setComponentEnabledSetting(component, disabledState, dontKill)
                }
            }
            check(enabled(all) == listOf(id))
        }
        val tone = currentTone(id)
        preferences.edit().putString("lastVerifiedSelection", id).putString("lastFixedTone", tone).apply()
    }

    private companion object {
        val componentLock = Any()
    }
}

@Composable
internal fun LauncherIconSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val controller = remember(context) { NativeLauncherIcons(context) }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<LauncherSelection?>(null) }
    var failed by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    LaunchedEffect(controller) {
        val result = withContext(Dispatchers.IO) { runCatching(controller::read) }
        snapshot = result.getOrNull()
        failed = result.isFailure
    }
    BackHandler(enabled = working) {}

    fun select(id: String) {
        if (working || id == snapshot?.selected) return
        working = true
        failed = false
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    try {
                        controller.select(id) to false
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        runCatching(controller::read).getOrNull() to true
                    }
                }
                snapshot = result.first
                failed = result.second
            } finally {
                working = false
            }
        }
    }

    val available = snapshot?.let { state -> choices.filter { it.id in state.available } }.orEmpty()
    val current = available.find { it.id == snapshot?.selected }
    val auto = current?.automatic == true
    val availableAuto = available.any(IconChoice::automatic)
    val visible = available.filter { it.automatic == auto }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        val columns = if (maxWidth >= 295.dp && fontScale < 1.4) 2 else 1
        LazyColumn(Modifier.fillMaxSize().selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { SettingsTitle("アプリアイコン", { if (!working) onBack() }) }
            if (snapshot == null && !failed) item { CircularProgressIndicator() }
            if (failed) item { Text("アイコンを変更できませんでした", color = MaterialTheme.colorScheme.error) }
            if (availableAuto) item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("端末の明暗に合わせる", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (auto) "ホームアプリによっては色が切り替わらない場合があります。" else "好みの絵柄と色を固定します。",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = auto,
                            enabled = !working,
                            modifier = Modifier.semantics { contentDescription = "端末の明暗に合わせる" },
                            onCheckedChange = { checked ->
                                val suffix = if (checked) "auto" else snapshot?.fixedTone ?: "mint"
                                val next = available.find { it.id == "${current?.family}_$suffix" }
                                    ?: available.find { it.id.endsWith("_$suffix") }
                                if (next != null) select(next.id)
                            },
                        )
                    }
                }
            }
            if (snapshot != null && available.isEmpty()) item {
                Text("アプリアイコンの変更には対応するAndroid版が必要です。")
            }
            items(visible.chunked(columns), key = { row -> row.first().id }) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { choice ->
                        LauncherIconOption(choice, current?.id == choice.id, !working, Modifier.weight(1f)) { select(choice.id) }
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun LauncherIconOption(choice: IconChoice, active: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val scheme = MaterialTheme.colorScheme
    Card(
        modifier.clip(shape).border(1.dp, if (active) scheme.primary else scheme.outline, shape)
            .selectable(selected = active, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = choice.label },
        shape = shape, colors = CardDefaults.cardColors(containerColor = if (active) scheme.surfaceVariant else scheme.surface),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp).clearAndSetSemantics {},
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.heightIn(min = 58.dp), contentAlignment = Alignment.Center) {
                val dark = choice.darkPreview
                if (dark == null) {
                    Image(painterResource(choice.preview), contentDescription = null,
                        modifier = Modifier.size(58.dp).clip(RoundedCornerShape(13.dp)))
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Image(painterResource(choice.preview), contentDescription = null,
                            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
                        Image(painterResource(dark), contentDescription = null,
                            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
                    }
                }
            }
            Text(
                choice.label.substringBefore('・'), textAlign = TextAlign.Center,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            )
            if (!choice.automatic && '・' in choice.label) {
                Text(
                    choice.label.substringAfter('・').removeSuffix("固定"), textAlign = TextAlign.Center,
                    color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
