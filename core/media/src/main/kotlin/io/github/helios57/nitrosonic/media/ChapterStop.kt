package io.github.helios57.nitrosonic.media

import io.github.helios57.nitrosonic.model.StopMark

/**
 * The end of the chapter being heard at [positionMs] in [mediaId], or `null` when no chapter end is
 * still ahead there. The list is in play order, so the first end ahead is the nearest one.
 */
internal fun List<StopMark>.nextStop(mediaId: String?, positionMs: Long): StopMark? =
  firstOrNull { it.mediaId == mediaId && it.positionMs > positionMs }
