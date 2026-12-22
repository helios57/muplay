package io.github.helios57.muplay.book

/**
 * Whether the header -- cover, titles, how much is left, both sliders -- stays put above the list,
 * or scrolls away with it.
 *
 * It is about 530dp tall and the transport under it another 90. On a small phone, and on any phone
 * held sideways, that left the speed, the sleep timer and the chapters a strip too thin to use, or
 * no strip at all. [fontScale] because most of the header is text: at the largest size it needs a
 * third more room.
 */
internal fun pinsHeader(heightDp: Float, fontScale: Float): Boolean =
  heightDp >= PINNED_HEADER_MIN_DP * fontScale.coerceAtLeast(1f)

private const val PINNED_HEADER_MIN_DP = 720f

/**
 * Where chapter [chapterNumber] (one-based) is in a list of [totalItems] that ends with
 * [chapterCount] chapters. Counted from the end, so that no item added above the chapters can move
 * the answer.
 */
internal fun chapterItemIndex(totalItems: Int, chapterCount: Int, chapterNumber: Int): Int =
  (totalItems - chapterCount + chapterNumber - 1).coerceAtLeast(0)
