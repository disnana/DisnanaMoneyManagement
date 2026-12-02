package com.disnana.manechan.nativeapp.flows

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.R
import com.disnana.manechan.nativeapp.data.FinanceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject

private const val ledgerChoiceSearchLabel = "家計グループ名を検索"
private const val ledgerChoiceSearchMinimum = 8

private data class LedgerChoice(val id: String, val label: String, val ledger: JSONObject?)

private fun interface LedgerOrderWriter {
    suspend fun write(ids: List<String>, expectedIds: List<String>)
}

private val LocalLedgerOrderWriter = staticCompositionLocalOf<LedgerOrderWriter?> { null }

@Composable
internal fun LedgerOrderSurface(repository: FinanceRepository, onChanged: (JSONObject) -> Unit, content: @Composable () -> Unit) {
    val publish by rememberUpdatedState(onChanged)
    val writer = remember(repository) {
        LedgerOrderWriter { ids, expectedIds ->
            val updated = withContext(Dispatchers.IO) { repository.reorderLedgers(ids, expectedIds) }
            publish(updated)
        }
    }
    CompositionLocalProvider(LocalLedgerOrderWriter provides writer) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
    }
}

private fun normalizeLedgerChoiceText(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LedgerChoiceSheet(
    ledgers: List<JSONObject>,
    selectedId: String?,
    onClose: () -> Unit,
    allLabel: String? = null,
    onSelect: (String) -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val writer = LocalLedgerOrderWriter.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var search by rememberSaveable { mutableStateOf("") }
    var originalOrder by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var draftOrder by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveError by rememberSaveable { mutableStateOf(false) }
    val searchable = ledgers.size >= ledgerChoiceSearchMinimum
    val options = remember(ledgers, allLabel) {
        buildList {
            if (allLabel != null) add(LedgerChoice("", allLabel, null))
            for (ledger in ledgers) add(LedgerChoice(ledger.field("id"), ledger.field("name"), ledger))
        }.map { option -> option to normalizeLedgerChoiceText(option.label) }
    }
    val visible = remember(options, searchable, search) {
        val query = if (searchable) normalizeLedgerChoiceText(search.trim()) else ""
        options.mapNotNull { (option, searchableLabel) -> option.takeIf { searchableLabel.contains(query) } }
    }
    val draft = draftOrder
    val draftRows = remember(options, draft) {
        if (draft == null) emptyList()
        else {
            val byId = options.associate { (option, _) -> option.id to option }
            draft.mapNotNull(byId::get)
        }
    }
    val height = LocalConfiguration.current.screenHeightDp.dp * 0.76f
    val isSaving by rememberUpdatedState(saving)

    fun cancelOrder() {
        originalOrder = null
        draftOrder = null
        saveError = false
    }

    fun saveOrder() {
        val original = originalOrder ?: return
        val proposed = draftOrder ?: return
        if (writer == null || saving) return
        if (proposed == original) {
            cancelOrder()
            return
        }
        saving = true
        saveError = false
        scope.launch {
            try {
                writer.write(proposed, original)
                cancelOrder()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                saveError = true
            } finally {
                saving = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!saving) onClose() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
            confirmValueChange = { !isSaving || it != SheetValue.Hidden }),
        sheetMaxWidth = Dp.Unspecified,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = palette.surface,
        scrimColor = Color.Black.copy(alpha = 0.42f),
        dragHandle = {
            Box(Modifier.fillMaxWidth().height(26.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(34.dp, 4.dp).background(palette.onSurfaceVariant.copy(alpha = 0.6f), CircleShape))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().height((height - 26.dp).coerceAtLeast(0.dp))) {
            Row(Modifier.fillMaxWidth().heightIn(min = 57.dp).padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (draft == null) "家計グループ" else "家計グループの並べ替え",
                    Modifier.weight(1f).semantics { heading() },
                    fontSize = 19.sp, fontWeight = FontWeight.Bold)
                if (draft == null) {
                    if (writer != null && ledgers.size > 1) TextButton(onClick = {
                        focus.clearFocus()
                        search = ""
                        val ids = ledgers.map { it.getString("id") }
                        originalOrder = ArrayList(ids)
                        draftOrder = ArrayList(ids)
                    }) { Text("並べ替え", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                    IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                        Icon(painterResource(R.drawable.ledger_choice_close), "閉じる", Modifier.size(19.dp),
                            tint = palette.onSurface)
                    }
                } else {
                    TextButton(onClick = ::cancelOrder, enabled = !saving) {
                        Text("キャンセル", color = palette.onSurfaceVariant, fontSize = 14.sp)
                    }
                    TextButton(onClick = ::saveOrder, enabled = !saving && draftRows.size == draft.size) {
                        Text("完了", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (draft != null) {
                Text("行を長押しして上下に移動", Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                    color = palette.onSurfaceVariant, fontSize = 13.sp)
                if (saveError) Text("並べ替えを保存できませんでした",
                    Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                    color = palette.error, fontSize = 13.sp)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    FinanceOrderList(draftRows, LedgerChoice::id, LedgerChoice::label,
                        enabled = !saving && draftRows.size == draft.size, onMove = { from, to ->
                            draftOrder = ArrayList(draft).apply { add(to, removeAt(from)) }
                        }) { choice ->
                        Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LedgerChoiceContent(choice, selected = choice.id == selectedId.orEmpty())
                        }
                    }
                }
            } else {
                if (searchable) LedgerChoiceSearch(search) { search = it }
                if (visible.isEmpty()) {
                    Text("一致する候補がありません", Modifier.padding(horizontal = 32.dp, vertical = 16.dp),
                        color = palette.onSurfaceVariant, fontSize = 14.sp)
                } else LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 10.dp),
                ) {
                    itemsIndexed(visible, key = { _, choice -> choice.id }) { index, choice ->
                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 10.dp),
                            thickness = Dp.Hairline, color = palette.outline)
                        LedgerChoiceRow(choice, selected = choice.id == selectedId.orEmpty()) {
                            onClose()
                            onSelect(choice.id)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerChoiceSearch(value: String, onChange: (String) -> Unit) {
    val palette = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, color = palette.onSurface)
    BasicTextField(
        value, onChange, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .semantics { contentDescription = ledgerChoiceSearchLabel },
        textStyle = style, cursorBrush = SolidColor(palette.primary), singleLine = true,
        decorationBox = { field ->
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).background(palette.surfaceVariant, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(ledgerChoiceSearchLabel, style = style, color = palette.onSurfaceVariant)
                field()
            }
        },
    )
}

@Composable
private fun LedgerChoiceRow(choice: LedgerChoice, selected: Boolean, onClick: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill = when {
        pressed -> palette.surfaceVariant
        selected -> palette.primary.copy(alpha = 13f / 255f)
        else -> Color.Transparent
    }
    Box(
        Modifier.fillMaxWidth().background(fill, RoundedCornerShape(12.dp))
            .selectable(selected, interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        if (selected) {
            Box(Modifier.matchParentSize().padding(vertical = 10.dp)) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(palette.primary.copy(alpha = 0.5f), CircleShape))
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LedgerChoiceContent(choice, selected)
        }
    }
}

@Composable
private fun RowScope.LedgerChoiceContent(choice: LedgerChoice, selected: Boolean) {
    val palette = MaterialTheme.colorScheme
    val tint = ledgerColor(choice.ledger?.field("color")) ?: palette.primary
    val filled = palette.background.luminance() < 0.5f
    val ink = if (!filled) tint else if (tint.luminance() > 0.179f) Color.Black else Color.White
    Box(Modifier.size(36.dp).background(if (filled) tint else tint.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center) {
        val ledger = choice.ledger
        if (ledger == null) Icon(painterResource(R.drawable.ledger_choice_grid_view), null,
            Modifier.size(17.3.dp), tint = ink)
        else LedgerIcon(ledgerSymbol(ledger.field("kind"), ledger.field("icon")), ink, Modifier.size(17.3.dp))
    }
    Text(choice.label, Modifier.weight(1f), fontSize = 16.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (selected) Icon(painterResource(R.drawable.account_editor_check), null,
        Modifier.size(18.dp), tint = palette.primary)
}
