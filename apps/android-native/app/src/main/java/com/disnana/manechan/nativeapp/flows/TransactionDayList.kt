package com.disnana.manechan.nativeapp.flows

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONObject

private val dayGroupDate = DateTimeFormatter.ofPattern("M月d日（E）", Locale.JAPAN)
private val dayCardCorner = 20.dp

internal fun LazyListScope.transactionDayItems(
    days: Map<String, List<JSONObject>>,
    state: JSONObject,
    accountNames: Map<String, String>,
    calendar: Boolean,
    onEdit: (String) -> Unit,
    onActions: ((JSONObject) -> Unit)?,
    totals: Map<String, TransactionDayTotals> = emptyMap(),
    categories: Map<String, JSONObject> = emptyMap(),
) {
    val lastDate = days.keys.lastOrNull()
    for ((date, rows) in days) {
        item(key = "day:$date", contentType = "day-heading") {
            val parsed = remember(date) { dateOf(rows.first()) }
            val net = totals[date]?.flow?.net ?: remember(rows) { cashFlow(rows).net }
            TransactionDayHeading(date, parsed, net, calendar)
        }
        itemsIndexed(rows, key = { _, tx -> "transaction:${tx.field("id")}" }, contentType = { _, _ -> "transaction" }) { index, tx ->
            val last = index == rows.lastIndex
            TransactionCardPart(first = calendar && index == 0, last = last, outlined = !calendar) {
                if (index != 0) {
                    val colors = MaterialTheme.colorScheme
                    val divider = if (!calendar) colors.outline else if (colors.background.luminance() < 0.5f) {
                        colors.outlineVariant
                    } else Color.Transparent
                    HorizontalDivider(Modifier.padding(start = 16.dp, end = if (calendar) 0.dp else 16.dp),
                        thickness = Dp.Hairline, color = divider)
                }
                FinanceTransactionRow(state, accountNames, tx, showDate = false, showMemo = !calendar,
                    listStyle = true, onActions = onActions, projectedCategory = categories[tx.field("categoryId")]) {
                    onEdit(tx.field("id"))
                }
            }
            if (last && date != lastDate) Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun TransactionDayHeading(rawDate: String, date: LocalDate?, net: Double, calendar: Boolean) {
    val colors = MaterialTheme.colorScheme
    if (calendar) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(date?.format(dayGroupDate) ?: rawDate, Modifier.semantics { heading() },
                color = colors.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(if (net >= 0) "+${yen(net)}" else yen(net), color = colors.onSurfaceVariant,
                style = TextStyle(fontSize = 13.sp, fontFeatureSettings = "tnum"))
        }
        return
    }
    val weekday = date?.dayOfWeek?.getDisplayName(java.time.format.TextStyle.SHORT, Locale.JAPAN)?.plus("曜日")
    TransactionCardPart(first = true, last = false, fill = colors.primaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.semantics(mergeDescendants = true) {
                heading()
                if (date != null) contentDescription = "${date.monthValue}月${date.dayOfMonth}日 $weekday"
            }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (date != null) {
                    Text(buildAnnotatedString {
                        append(date.dayOfMonth.toString())
                        withStyle(SpanStyle(fontSize = 13.sp)) { append("日") }
                    }, style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"))
                    Text(requireNotNull(weekday), color = colors.onSurfaceVariant, fontSize = 13.sp)
                } else Text(rawDate, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically) {
                Text("日計", color = colors.onSurfaceVariant, fontSize = 11.sp, maxLines = 1)
                BasicText(if (net > 0) "+${yen(net)}" else yen(net), Modifier.weight(1f, fill = false),
                    style = TextStyle(color = amountColor(net), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(9.sp, 14.sp, 0.25.sp))
            }
        }
        HorizontalDivider(thickness = Dp.Hairline, color = colors.outline)
    }
}

/** Each lazy item draws the part of the enclosing card that intersects its bounds. */
@Composable
private fun TransactionCardPart(
    first: Boolean,
    last: Boolean,
    outlined: Boolean = true,
    fill: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    val top = if (first) dayCardCorner else 0.dp
    val bottom = if (last) dayCardCorner else 0.dp
    val outline = MaterialTheme.colorScheme.outline
    val border = if (outlined) Modifier.drawWithContent {
        drawContent()
        val radius = dayCardCorner.toPx()
        val above = if (first) 0f else radius + 1f
        val below = if (last) 0f else radius + 1f
        clipRect {
            drawRoundRect(outline, topLeft = Offset(0.5f, 0.5f - above),
                size = Size(size.width - 1f, size.height + above + below - 1f),
                cornerRadius = CornerRadius(radius), style = Stroke(1f))
        }
    } else Modifier
    Surface(Modifier.fillMaxWidth().then(border), shape = RoundedCornerShape(top, top, bottom, bottom), color = fill) {
        Column(content = content)
    }
}
