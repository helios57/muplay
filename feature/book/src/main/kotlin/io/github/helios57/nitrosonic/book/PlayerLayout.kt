package io.github.helios57.nitrosonic.book

/**
 * Whether the header -- cover, titles, how much is left, both sliders -- stays put above the list,
 * or scrolls away with it.
 *
 * [heightDp] is what is left under the screen's header line. This takes about 330dp of it, the
 * transport 92, and the tools and two chapters want 200. On a small phone, and on any phone held
 * sideways, there is not that much. [fontScale] because most of it is text.
 */
internal fun pinsHeader(heightDp: Float, fontScale: Float): Boolean =
  heightDp >= PINNED_HEADER_MIN_DP * fontScale.coerceAtLeast(1f)

private const val PINNED_HEADER_MIN_DP = 620f

/**
 * Where chapter [chapterNumber] (one-based) is in a list of [totalItems] that ends with
 * [chapterCount] chapters. Counted from the end, so that no item added above the chapters can move
 * the answer.
 */
internal fun chapterItemIndex(totalItems: Int, chapterCount: Int, chapterNumber: Int): Int =
  (totalItems - chapterCount + chapterNumber - 1).coerceAtLeast(0)
