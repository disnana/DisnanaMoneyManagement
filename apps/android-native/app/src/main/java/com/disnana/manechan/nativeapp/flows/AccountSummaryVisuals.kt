package com.disnana.manechan.nativeapp.flows

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.disnana.manechan.nativeapp.R
import com.disnana.manechan.nativeapp.data.moveAccountInSection
import org.json.JSONObject

@Composable
private fun AccountSummaryContent(
    account: JSONObject,
    linkedBankName: String?,
    sorting: Boolean = false,
    amount: Double = 0.0,
    billLabel: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val palette = MaterialTheme.colorScheme
    val type = account.field("type")
    val name = account.field("name")
    val institution = account.field("institution")
    val detail = when {
        type == "debit" -> linkedBankName?.let { "引落口座 · $it" } ?: "引落口座が未設定"
        institution.isNotBlank() && !name.contains(institution) -> "${accountTypeName(type)} · $institution"
        else -> accountTypeName(type)
    }
    val tone = when (type) {
        "credit" -> Color(0xFF8167BF)
        "bank", "foreign_bank" -> amountColor(0.0)
        else -> palette.primary
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 60.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val amountMaxWidth = maxWidth * 0.48f
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(36.dp).background(tone.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(accountTypeIcon(type)), contentDescription = null, modifier = Modifier.size(18.dp), tint = tone)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(name, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold,
                    maxLines = if (sorting) 1 else 2, overflow = TextOverflow.Ellipsis)
                Text(detail, fontSize = 12.sp, lineHeight = 15.sp, color = palette.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!sorting && (type != "debit" || amount != 0.0)) {
                Column(Modifier.widthIn(max = amountMaxWidth), horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    billLabel?.let {
                        Text(it, fontSize = 11.sp, lineHeight = 14.sp, color = palette.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    BasicText(yen(amount), maxLines = 1,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = amountColor(if (billLabel != null) -amount else amount),
                            fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum",
                        ),
                        autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 16.sp, stepSize = 0.5.sp),
                    )
                }
            }
            if (!sorting) {
                Icon(painterResource(R.drawable.finance_account_chevron_right), contentDescription = null,
                    modifier = Modifier.size(12.dp), tint = palette.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun AccountSummaryList(
    accounts: List<JSONObject>,
    accountNames: Map<String, String>,
    balances: Map<String, Double>,
    empty: String,
    sorting: Boolean,
    enabled: Boolean,
    onEdit: (String) -> Unit,
    allIds: List<String>,
    onOrderChanged: (List<String>) -> Unit,
    billingAmounts: Map<String, Double> = emptyMap(),
    billLabel: String? = null,
) {
    if (sorting) {
        FinanceOrderList(
            items = accounts, itemId = ::accountId, itemLabel = { it.field("name") }, enabled = enabled,
            onMove = { from, to ->
                onOrderChanged(moveAccountInSection(allIds, accounts.map(::accountId), from, to))
            },
        ) { account ->
            AccountSummaryContent(account, accountNames[account.field("linkedBankAccountId")], sorting = true)
        }
    } else FinanceCard(border = true) {
        if (accounts.isEmpty()) {
            Text(empty, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        accounts.forEachIndexed { index, account ->
            if (index > 0) FinanceDivider()
            val id = accountId(account)
            val billingAmount = billingAmounts[id]
            AccountSummaryContent(account, accountNames[account.field("linkedBankAccountId")],
                amount = billingAmount ?: balances[id] ?: 0.0, billLabel = billLabel.takeIf { billingAmount != null },
                onClick = { onEdit(id) })
        }
    }
}
