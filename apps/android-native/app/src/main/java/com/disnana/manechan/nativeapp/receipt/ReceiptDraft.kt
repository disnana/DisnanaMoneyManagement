package com.disnana.manechan.nativeapp.receipt

data class ReceiptDraft(val groups: List<ReceiptGroupInput> = emptyList()) {
    val imageCount: Int get() = groups.sumOf { it.images.size }
    internal val imageBytes: Long get() = groups.sumOf { group -> group.images.sumOf { it.bytes.size.toLong() } }

    internal fun remainingImages(limits: ReceiptLimits, groupId: String?): Int {
        val perTarget = if (groupId == null) {
            limits.maxGroups - groups.size
        } else {
            val group = groups.firstOrNull { it.id == groupId } ?: return 0
            limits.maxImagesPerGroup - group.images.size
        }
        return minOf(minOf(4L, limits.maxTotalImages) - imageCount, perTarget).coerceAtLeast(0).toInt()
    }

    fun addPage(groupId: String, page: ReceiptImageInput, limits: ReceiptLimits): ReceiptDraft {
        if (!receiptIdentifier.matches(groupId) || !receiptIdentifier.matches(page.id) ||
            !page.type.matches(page.bytes) || page.width < 1 || page.height < 1 ||
            page.width.toLong() * page.height > limits.maxImagePixels ||
            groups.any { group -> group.images.any { it.id == page.id } }
        ) {
            throw invalidReceiptInput()
        }
        val existing = groups.firstOrNull { it.id == groupId }
        val rawBytes = page.bytes.size.toLong() + imageBytes
        if (imageCount >= minOf(4L, limits.maxTotalImages) || rawBytes > limits.maxTotalImageBytes ||
            page.bytes.size.toLong() > limits.maxImageBytes ||
            (existing == null && groups.size >= limits.maxGroups) ||
            (existing != null && existing.images.size >= limits.maxImagesPerGroup)
        ) throw invalidReceiptInput()
        return if (existing == null) ReceiptDraft(groups + ReceiptGroupInput(groupId, listOf(page)))
        else ReceiptDraft(groups.map { if (it.id == groupId) it.copy(images = it.images + page) else it })
    }

    fun removePage(groupId: String, imageId: String): ReceiptDraft =
        ReceiptDraft(groups.map {
            if (it.id == groupId) it.copy(images = it.images.filter { page -> page.id != imageId }) else it
        }.filter { it.images.isNotEmpty() })

    fun movePageUp(groupId: String, index: Int): ReceiptDraft =
        ReceiptDraft(groups.map { group ->
            if (group.id != groupId || index !in 1 until group.images.size) group
            else group.copy(images = group.images.toMutableList().apply {
                val image = removeAt(index)
                add(index - 1, image)
            })
        })
}
