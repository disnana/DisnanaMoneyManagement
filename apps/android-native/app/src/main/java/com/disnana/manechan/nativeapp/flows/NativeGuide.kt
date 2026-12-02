package com.disnana.manechan.nativeapp.flows

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.R
import org.json.JSONObject

private const val startGuideDone = "startGuideDone"
private val guideInstructionStyle = TextStyle(
    letterSpacing = 0.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = true),
    lineBreak = LineBreak.Paragraph,
)

internal fun shouldShowNativeGuide(preferences: SharedPreferences, loadedState: JSONObject?): Boolean =
    loadedState?.optJSONArray("transactions")?.length() == 0 && !preferences.getBoolean(startGuideDone, false)

internal fun finishNativeGuide(preferences: SharedPreferences) {
    if (!preferences.getBoolean(startGuideDone, false)) {
        preferences.edit().putBoolean(startGuideDone, true).apply()
    }
}

private data class GuideStep(val instruction: String, @DrawableRes val light: Int, @DrawableRes val dark: Int)

private data class GuideTopic(val title: String, val listTitle: String, @DrawableRes val icon: Int, val steps: List<GuideStep>)

private val topics = mapOf(
    "record" to GuideTopic("支出や収入を記録する", "取引を記録", R.drawable.guide_add, listOf(
        GuideStep("どのタブからでも、画面下の中央にある＋を押します。", R.drawable.guide_record, R.drawable.guide_record_dark),
    )),
    "vibration" to GuideTopic("操作時の振動を止める", "振動をオフ", R.drawable.guide_vibration, listOf(
        GuideStep("ホームの右上にある歯車を押す", R.drawable.guide_settings_open, R.drawable.guide_settings_open_dark),
        GuideStep("設定の「操作」で「操作時の振動」をオフにする", R.drawable.guide_settings_vibration_off, R.drawable.guide_settings_vibration_off_dark),
    )),
    "analysis" to GuideTopic("支出の内訳を見る", "支出の内訳", R.drawable.guide_pie_chart, listOf(
        GuideStep("画面下の「分析」を押すと、カテゴリ別の支出を確認できます。", R.drawable.guide_analysis, R.drawable.guide_analysis_dark),
    )),
    "card" to GuideTopic("カードの未払い・ポイントを確認", "カード未払い・ポイント", R.drawable.guide_credit_card, listOf(
        GuideStep("未払いは「口座」でカードを選んで確認できます。ポイント払いは支出入力の「うちポイント充当」に記録します。", R.drawable.guide_card, R.drawable.guide_card_dark),
    )),
    "savings" to GuideTopic("貯金目標を立てる", "貯金目標", R.drawable.guide_flag, listOf(
        GuideStep("ホーム右上の「予算・計画」を開き、「貯金」を選びます。", R.drawable.guide_savings, R.drawable.guide_savings_dark),
    )),
    "search" to GuideTopic("過去の取引を探す", "取引を検索", R.drawable.guide_search, listOf(
        GuideStep("画面下の「取引」を開き、右上の虫眼鏡を押します。", R.drawable.guide_transaction_search, R.drawable.guide_transaction_search_dark),
    )),
    "planning" to GuideTopic("予算や買い物を計画する", "予算・買い物試算", R.drawable.guide_calendar_month, listOf(
        GuideStep("ホーム右上の「予算・計画」を開き、「予算」か「買い物試算」を選びます。", R.drawable.guide_planning, R.drawable.guide_planning_dark),
    )),
    "categories" to GuideTopic("カテゴリ・家計グループを変える", "カテゴリ・家計グループ", R.drawable.guide_label, listOf(
        GuideStep("ホーム右上の歯車を押し、設定の「事業・精算」を探します。", R.drawable.guide_categories_ledgers, R.drawable.guide_categories_ledgers_dark),
    )),
    "backups" to GuideTopic("バックアップ・CSVを取り込む", "バックアップ・CSV取り込み", R.drawable.guide_file_download, listOf(
        GuideStep("ホーム右上の歯車を押し、設定から「データ管理」を開きます。", R.drawable.guide_data_management, R.drawable.guide_data_management_dark),
    )),
)

private val introduction = listOf("record", "vibration", "analysis", "card", "savings")
private val topicGroups = listOf(
    "記録・確認" to listOf("record", "search", "analysis", "card"),
    "設定・データ" to listOf("vibration", "categories", "backups"),
    "予算・貯金" to listOf("planning", "savings"),
)

@Composable
internal fun NativeGuide(
    review: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var index by rememberSaveable(review) { mutableStateOf(0) }
    var reviewedTopic by rememberSaveable(review) { mutableStateOf<String?>(null) }
    var previewIndex by rememberSaveable(review) { mutableStateOf<Int?>(null) }
    val topicId = if (review) reviewedTopic else introduction[index.coerceIn(introduction.indices)]
    val topic = topicId?.let(topics::get)
    val preview = previewIndex?.let { topic?.steps?.getOrNull(it) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val fontScale = LocalDensity.current.fontScale

    fun back() {
        when {
            preview != null -> previewIndex = null
            review && reviewedTopic != null -> reviewedTopic = null
            else -> onClose()
        }
    }
    BackHandler(onBack = ::back)

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxSize().padding(horizontal = if (review && topic == null) 16.dp else 24.dp),
        ) {
            when {
                review && (preview != null || topic == null) -> Box(Modifier.padding(top = 6.dp)) {
                    ManeBackButton(::back, label = if (preview != null) "手順へ戻る" else "設定へ戻る")
                }
                preview != null -> GuideTextAction(
                    "← 手順へ戻る", ::back, Modifier.padding(top = 6.dp), label = "手順へ戻る",
                )
                !review -> Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("${index + 1} / ${introduction.size}", fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = guideInstructionStyle,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    GuideTextAction("スキップ", onClose, horizontalPadding = 6.dp)
                }
            }
            when {
                preview != null && topicId != null -> key(topicId, previewIndex) {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(preview.instruction, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() })
                        NativeGuideVisual(preview, dark, Modifier.fillMaxWidth(), corner = 14.dp)
                    }
                }
                topic != null && topicId != null -> {
                    key(topicId) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                            // Outer padding is 48 dp, so 312 dp inside matches a 360 dp device.
                            val sideBySide = maxWidth >= 312.dp && fontScale < 1.3f && topic.steps.size == 2
                            Column(
                                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                                    .heightIn(min = maxHeight).padding(vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                            ) {
                                Text(topic.title, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.semantics { heading() })
                                if (sideBySide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    topic.steps.forEachIndexed { position, step ->
                                        NativeGuideStep(step, position, topic.steps.size, dark,
                                            Modifier.weight(1f), onExpand = { previewIndex = position }, alignInstructions = true)
                                    }
                                } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    topic.steps.forEachIndexed { position, step ->
                                        NativeGuideStep(step, position, topic.steps.size, dark,
                                            Modifier.fillMaxWidth(), onExpand = { previewIndex = position })
                                    }
                                }
                                Text("画像をタップすると拡大できます", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterHorizontally))
                            }
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val last = index == introduction.lastIndex
                        Button(
                            onClick = { if (review) back() else if (last) onClose() else index += 1 },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) {
                            Text(if (review) "一覧へ戻る" else if (last) "はじめる" else "次へ",
                                fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                        if (!review) {
                            if (index > 0) GuideTextAction("前へ", { index -= 1 }, Modifier.fillMaxWidth(), small = true)
                            else Spacer(Modifier.height(44.dp))
                        }
                    }
                }
                review -> Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("使い方", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.semantics { heading() })
                    topicGroups.forEach { (title, ids) ->
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(title, Modifier.padding(horizontal = 4.dp).semantics { heading() },
                                fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            ) {
                                ids.forEachIndexed { index, id ->
                                    if (index > 0 && dark) HorizontalDivider(Modifier.padding(start = 16.dp),
                                        thickness = Dp.Hairline, color = MaterialTheme.colorScheme.outlineVariant)
                                    val item = topics.getValue(id)
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                            .clickable(role = Role.Button) { reviewedTopic = id }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val colors = MaterialTheme.colorScheme
                                        Box(Modifier.size(32.dp).background(colors.primary.copy(alpha = 36f / 255f), CircleShape),
                                            contentAlignment = Alignment.Center) {
                                            Icon(painterResource(item.icon), contentDescription = null,
                                                modifier = Modifier.size(15.36.dp), tint = colors.primary)
                                        }
                                        Text(item.listTitle, Modifier.weight(1f), fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold, maxLines = 2)
                                        Icon(painterResource(R.drawable.guide_chevron_right), contentDescription = null,
                                            modifier = Modifier.size(14.dp), tint = colors.onSurfaceVariant)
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

@Composable
private fun GuideTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 0.dp,
    label: String? = null,
    small: Boolean = false,
) {
    Box(
        modifier.heightIn(min = 44.dp).clickable(role = Role.Button, indication = null, interactionSource = null, onClick = onClick)
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = MaterialTheme.colorScheme.primary,
            fontSize = if (small) 14.sp else 15.sp, fontWeight = FontWeight.SemiBold, style = guideInstructionStyle,
            modifier = if (label == null) Modifier else Modifier.clearAndSetSemantics { contentDescription = label },
        )
    }
}

@Composable
private fun NativeGuideStep(
    step: GuideStep,
    index: Int,
    count: Int,
    dark: Boolean,
    modifier: Modifier,
    onExpand: () -> Unit,
    alignInstructions: Boolean = false,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            (if (count > 1) "${index + 1}. " else "") + step.instruction,
            Modifier.fillMaxWidth().then(if (alignInstructions) Modifier.heightIn(min = 48.dp) else Modifier),
            fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, style = guideInstructionStyle,
        )
        val shape = RoundedCornerShape(12.dp)
        Box(
            Modifier.widthIn(max = 190.dp).fillMaxWidth().clip(shape).border(1.dp, MaterialTheme.colorScheme.outline, shape)
                .clickable(role = Role.Button, onClick = onExpand)
                .semantics { contentDescription = "画面を拡大：${step.instruction}" },
        ) {
            NativeGuideVisual(step, dark, Modifier.fillMaxWidth().clearAndSetSemantics {})
        }
    }
}

@Composable
private fun NativeGuideVisual(step: GuideStep, dark: Boolean, modifier: Modifier, corner: Dp = 12.dp) {
    Image(
        painterResource(if (dark) step.dark else step.light), contentDescription = null,
        modifier = modifier.aspectRatio(390f / 844f).clip(RoundedCornerShape(corner)), contentScale = ContentScale.Fit,
    )
}
