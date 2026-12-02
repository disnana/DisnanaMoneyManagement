package com.disnana.manechan.nativeapp.flows

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val weekdays = listOf("月", "火", "水", "木", "金", "土", "日")
private val emptyCalendarTotals = TransactionDayTotals(CashFlow(0.0, 0.0), 0.0, 0)

@Composable
internal fun TransactionCalendar(
    month: YearMonth,
    totalsByDate: Map<String, TransactionDayTotals>,
    selected: LocalDate,
    today: LocalDate,
    haptics: Boolean,
    onSelected: (LocalDate) -> Unit,
) {
    val assets = LocalContext.current.assets
    val holidays by produceState(emptyMap<String, String>(), assets) {
        value = withContext(Dispatchers.IO) {
            assets.open("japanese-holidays.tsv").bufferedReader().use(::readJapaneseHolidays)
        }
    }
    val view = LocalView.current
    val weeks = remember(month) { calendarDates(month).chunked(7) }
    val yen = remember { NumberFormat.getNumberInstance(Locale.JAPAN).apply { roundingMode = RoundingMode.HALF_UP } }
    val colors = MaterialTheme.colorScheme
    fun weekdayColor(column: Int): Color = when (column) {
        5 -> colors.primary
        6 -> colors.error
        else -> colors.onSurfaceVariant
    }
    Column {
        Surface(shape = RoundedCornerShape(12.dp), color = colors.surface,
            border = BorderStroke(Dp.Hairline, colors.outlineVariant)) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                Row(Modifier.fillMaxWidth().background(colors.surfaceVariant)) {
                    weekdays.forEachIndexed { column, name ->
                        Text(name, Modifier.weight(1f).padding(vertical = 8.dp), color = weekdayColor(column),
                            textAlign = TextAlign.Center, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
                for (week in weeks) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        week.forEachIndexed { column, date ->
                            val cell = Modifier.weight(1f).fillMaxHeight().heightIn(min = 66.dp)
                                .calendarRules(colors.outlineVariant, column != 6)
                            if (date == null) {
                                Box(cell.background(colors.background))
                            } else {
                                val key = date.toString()
                                val holiday = holidays[key]
                                val dayColor = when {
                                    holiday != null -> colors.error
                                    column >= 5 -> weekdayColor(column)
                                    else -> colors.onSurface
                                }
                                CalendarCell(cell, date, holiday, totalsByDate[key] ?: emptyCalendarTotals, yen,
                                    selected == date, today == date, dayColor) {
                                    if (haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    onSelected(date)
                                }
                            }
                        }
                    }
                }
            }
        }
        FinanceSection(calendarDateLabel(selected, holidays[selected.toString()]))
    }
}

@Composable
private fun CalendarCell(
    modifier: Modifier,
    date: LocalDate,
    holiday: String?,
    totals: TransactionDayTotals,
    yen: NumberFormat,
    active: Boolean,
    today: Boolean,
    dayColor: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val flow = totals.flow
    val transfer = totals.transfer
    val label = "${calendarDateLabel(date, holiday)} ${totals.count}件"
    Column(
        modifier.background(if (pressed) colors.surfaceVariant else colors.surface)
            .selectable(active, interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(3.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(Modifier.size(24.dp).background(if (active) colors.primary else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center) {
            Text(date.dayOfMonth.toString(), Modifier.clearAndSetSemantics {},
                color = if (active) colors.onPrimary else if (today) colors.primary else dayColor,
                fontSize = 13.sp, fontWeight = if (active || today) FontWeight.ExtraBold else FontWeight.SemiBold)
        }
        Column(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            if (flow.income > 0) CalendarAmount("+${yen.format(flow.income)}", colors.secondary)
            if (flow.expense > 0) CalendarAmount("−${yen.format(flow.expense)}", colors.error)
            if (transfer > 0) CalendarAmount(yen.format(transfer), colors.onSurfaceVariant)
            if (totals.count > 0 && flow.income <= 0 && flow.expense <= 0 && transfer <= 0) {
                CalendarAmount("${totals.count}件", colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CalendarAmount(text: String, color: Color) {
    BasicText(
        text,
        Modifier.fillMaxWidth(),
        style = TextStyle(color = color, textAlign = TextAlign.Right, fontSize = 11.sp, lineHeight = 13.sp,
            fontFeatureSettings = "tnum"),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(7.7.sp, 11.sp, 0.3.sp),
    )
}

private fun Modifier.calendarRules(color: Color, right: Boolean): Modifier = drawWithContent {
    drawContent()
    drawLine(color, Offset(0f, 0.5f), Offset(size.width, 0.5f))
    if (right) drawLine(color, Offset(size.width - 0.5f, 0f), Offset(size.width - 0.5f, size.height))
}
