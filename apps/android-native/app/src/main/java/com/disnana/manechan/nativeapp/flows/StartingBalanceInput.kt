package com.disnana.manechan.nativeapp.flows

import java.text.Normalizer

internal fun startingBalanceInput(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC)
        .filter { it in '0'..'9' || it == '-' }
        .let { filtered -> filtered.take(1) + filtered.drop(1).filter { it != '-' } }
        .take(13)
