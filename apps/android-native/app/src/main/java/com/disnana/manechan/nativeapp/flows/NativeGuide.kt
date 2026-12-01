package com.disnana.manechan.nativeapp.flows

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private const val startGuideDone = "startGuideDone"

internal fun shouldShowNativeGuide(preferences: SharedPreferences, loadedState: JSONObject?): Boolean =
    loadedState?.optJSONArray("transactions")?.length() == 0 && !preferences.getBoolean(startGuideDone, false)

internal fun finishNativeGuide(preferences: SharedPreferences) {
    if (!preferences.getBoolean(startGuideDone, false)) {
        preferences.edit().putBoolean(startGuideDone, true).apply()
    }
}

/** Keys are `<topic>/<step>`, such as `vibration/1`. Each light/dark pair uses the native screen. */
internal data class NativeGuideImage(@DrawableRes val light: Int, @DrawableRes val dark: Int)

private data class GuideStep(val instruction: String, val location: String, val destination: String)

private data class GuideTopic(val title: String, val listTitle: String, val steps: List<GuideStep>)

private val topics = mapOf(
    "record" to GuideTopic("支出や収入を記録する", "取引を記録", listOf(
        GuideStep("どのタブからでも、画面下の中央にある＋を押します。", "画面下のタブ", "ホーム　取引　＋　分析　口座"),
    )),
    "vibration" to GuideTopic("操作時の振動を止める", "振動をオフ", listOf(
        GuideStep("ホームの右上にある歯車を押す", "ホーム", "右上の設定 ⚙"),
        GuideStep("設定の「操作」で「操作時の振動」をオフにする", "設定 → 操作", "操作時の振動 → オフ"),
    )),
    "analysis" to GuideTopic("支出の内訳を見る", "支出の内訳", listOf(
        GuideStep("画面下の「分析」を押すと、カテゴリ別の支出を確認できます。", "分析", "支出内訳 → カテゴリ別"),
    )),
    "card" to GuideTopic("カードの未払い・ポイントを確認", "カード未払い・ポイント", listOf(
        GuideStep("未払いは「口座」でカードを選んで確認できます。ポイント払いは支出入力の「うちポイント充当」に記録します。",
            "口座 → カード", "支出を記録 → うちポイント充当"),
    )),
    "savings" to GuideTopic("貯金目標を立てる", "貯金目標", listOf(
        GuideStep("ホーム右上の「予算・計画」を開き、「貯金目標」を選びます。", "予算・計画", "貯金目標"),
    )),
    "search" to GuideTopic("過去の取引を探す", "取引を検索", listOf(
        GuideStep("画面下の「取引」を開き、右上の虫眼鏡を押します。", "取引", "右上の検索"),
    )),
    "planning" to GuideTopic("予算や買い物を計画する", "予算・買い物試算", listOf(
        GuideStep("ホーム右上の「予算・計画」を開き、「予算」か「購入予定」を選びます。", "予算・計画", "予算・貯金目標・購入予定"),
    )),
    "categories" to GuideTopic("カテゴリ・家計グループを変える", "カテゴリ・家計グループ", listOf(
        GuideStep("ホーム右上の歯車を押し、設定の「事業・精算」を探します。", "設定 → 事業・精算", "カテゴリ・家計グループ"),
    )),
    "backups" to GuideTopic("バックアップ・CSVを取り込む", "バックアップ・CSV取り込み", listOf(
        GuideStep("ホーム右上の歯車を押し、設定から「データ管理」を開きます。", "設定", "データ管理 → ファイルを選択"),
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
    images: Map<String, NativeGuideImage> = emptyMap(),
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
                preview != null -> SettingsTitle("画面の拡大", ::back)
                review && topic == null -> SettingsTitle("使い方", ::back)
                !review -> Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("${index + 1} / ${introduction.size}", color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    TextButton(onClick = onClose) { Text("スキップ") }
                }
            }
            when {
                preview != null && topicId != null -> key(topicId, previewIndex) {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(preview.instruction, style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() })
                        NativeGuideVisual(preview, images["$topicId/$previewIndex"], dark, Modifier.fillMaxWidth())
                    }
                }
                topic != null && topicId != null -> {
                    key(topicId) {
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(topic.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                                modifier = Modifier.semantics { heading() })
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                // Outer padding is 48 dp, so 312 dp inside matches a 360 dp device.
                                val sideBySide = maxWidth >= 312.dp && fontScale < 1.3f && topic.steps.size == 2
                                if (sideBySide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    topic.steps.forEachIndexed { position, step ->
                                        NativeGuideStep(step, position, topic.steps.size, images["$topicId/$position"], dark,
                                            Modifier.weight(1f), onExpand = { previewIndex = position }, alignInstructions = true)
                                    }
                                } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    topic.steps.forEachIndexed { position, step ->
                                        NativeGuideStep(step, position, topic.steps.size, images["$topicId/$position"], dark,
                                            Modifier.fillMaxWidth(), onExpand = { previewIndex = position })
                                    }
                                }
                            }
                            Text("画像をタップすると拡大できます", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterHorizontally))
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val last = index == introduction.lastIndex
                        Button(
                            onClick = { if (review) back() else if (last) onClose() else index += 1 },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) { Text(if (review) "一覧へ戻る" else if (last) "はじめる" else "次へ") }
                        if (!review) {
                            if (index > 0) TextButton(onClick = { index -= 1 }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text("前へ")
                            } else Spacer(Modifier.height(48.dp))
                        }
                    }
                }
                review -> Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    topicGroups.forEach { (title, ids) ->
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.semantics { heading() })
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            ) {
                                ids.forEach { id ->
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .clickable(role = Role.Button) { reviewedTopic = id }
                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(topics.getValue(id).listTitle, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                        Text("›", Modifier.clearAndSetSemantics {}, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun NativeGuideStep(
    step: GuideStep,
    index: Int,
    count: Int,
    image: NativeGuideImage?,
    dark: Boolean,
    modifier: Modifier,
    onExpand: () -> Unit,
    alignInstructions: Boolean = false,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            (if (count > 1) "${index + 1}. " else "") + step.instruction,
            Modifier.fillMaxWidth().then(if (alignInstructions) Modifier.heightIn(min = 48.dp) else Modifier),
            style = MaterialTheme.typography.bodyLarge,
        )
        val shape = RoundedCornerShape(12.dp)
        Box(
            Modifier.widthIn(max = 190.dp).fillMaxWidth().clip(shape).border(1.dp, MaterialTheme.colorScheme.outline, shape)
                .clickable(role = Role.Button, onClick = onExpand)
                .semantics { contentDescription = "画面を拡大：${step.instruction}" },
        ) {
            NativeGuideVisual(step, image, dark, Modifier.fillMaxWidth().clearAndSetSemantics {})
        }
    }
}

@Composable
private fun NativeGuideVisual(step: GuideStep, image: NativeGuideImage?, dark: Boolean, modifier: Modifier) {
    if (image != null) {
        Image(
            painterResource(if (dark) image.dark else image.light), contentDescription = null,
            modifier = modifier.aspectRatio(390f / 844f).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Fit,
        )
    } else {
        OutlinedCard(
            modifier = modifier.heightIn(min = 100.dp), shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("操作の位置", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                Text(step.location, style = MaterialTheme.typography.titleSmall)
                Text(step.destination, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
