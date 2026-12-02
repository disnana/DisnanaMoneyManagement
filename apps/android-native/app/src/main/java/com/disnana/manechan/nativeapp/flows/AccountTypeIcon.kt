package com.disnana.manechan.nativeapp.flows

import androidx.annotation.DrawableRes
import com.disnana.manechan.nativeapp.R

@DrawableRes
internal fun accountTypeIcon(type: String): Int = when (type) {
    "bank" -> R.drawable.finance_account_account_balance
    "psp" -> R.drawable.finance_account_sync_alt
    "foreign_bank" -> R.drawable.finance_account_language
    "credit", "debit" -> R.drawable.finance_account_credit_card
    "emoney" -> R.drawable.finance_account_mobile
    "investment" -> R.drawable.finance_account_trending_up
    else -> R.drawable.finance_account_wallet
}
