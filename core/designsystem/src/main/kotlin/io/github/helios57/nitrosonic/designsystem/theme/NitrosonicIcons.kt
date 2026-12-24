package io.github.helios57.nitrosonic.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Nitrosonic's transport iconography, drawn here rather than depended on.
 *
 * **Why these are not Material's.** `androidx.compose.material:material-icons-core` carries
 * play/pause/skip and stops there; the two glyphs an audiobook player cannot do without —
 * `Replay30` and `Forward30` — live in `material-icons-extended`, an artifact that adds several
 * thousand vectors to the build so that two of them can be used. `BookPlayerScreen`'s own header
 * records that this project rejected that dependency and shipped text buttons instead. Authoring
 * ten paths is the third answer, and it is cheaper than either: no artifact, no R8 shrink to reason
 * about, and the set is coherent because one hand drew it.
 *
 * **The one rule the set follows: transport is solid, utilities are lines.** Play, pause and the
 * two skips are filled shapes — they are the controls a thumb goes to without looking, and mass is
 * what makes them findable. Everything else (the nudge arcs, the speed stepper, the sleep moon, the
 * dismiss cross) is a 2dp stroke. So "this is the thing that starts the sound" is legible before
 * any glyph is actually read, which is the state most of this app is used in.
 *
 * **Every one of these is decorative on its own.** A control's accessible name comes from the
 * `contentDescription` its call site passes to `Icon`, and that string is always the label constant
 * the control used to render as text (`PLAY_LABEL`, `BACK_30_LABEL`, …). The icons carry no
 * semantics and no strings; they are shapes.
 *
 * Geometry is in a 24x24 viewport with the origin at the top-left and **y increasing downward**,
 * which is why [arc] and [arrowHead] look like they have their signs the wrong way round: a
 * "clockwise" sweep on screen is an *increasing* angle here.
 */
object NitrosonicIcons {

  /** Filled triangle. The primary action; deliberately the heaviest shape in the set. */
  val Play: ImageVector = solid("NitrosonicPlay") {
    moveTo(8f, 5.2f)
    lineTo(19f, 12f)
    lineTo(8f, 18.8f)
    close()
  }

  /** Two bars. Same visual mass as [Play], so the button does not jump when it toggles. */
  val Pause: ImageVector = solid("NitrosonicPause") {
    bar(7f, 5f, 10.4f, 19f)
    bar(13.6f, 5f, 17f, 19f)
  }

  /** Next track, and next chapter — the same gesture over a different unit. */
  val SkipNext: ImageVector = solid("NitrosonicSkipNext") {
    moveTo(6f, 5.5f)
    lineTo(15f, 12f)
    lineTo(6f, 18.5f)
    close()
    bar(16.2f, 5.5f, 18.6f, 18.5f)
  }

  val SkipPrevious: ImageVector = solid("NitrosonicSkipPrevious") {
    moveTo(18f, 5.5f)
    lineTo(9f, 12f)
    lineTo(18f, 18.5f)
    close()
    bar(5.4f, 5.5f, 7.8f, 18.5f)
  }

  /**
   * A ring open at the top with the head on the **left**, pointing anticlockwise: wind back.
   *
   * The book player draws a small `30` inside it rather than baking the numerals into the path, so
   * the same glyph serves the nudge (thirty seconds) and `Start from the beginning` (all the way).
   * Numerals in a path would also have had to be re-drawn the day somebody makes the nudge
   * configurable.
   */
  val RotateBack: ImageVector = stroked("NitrosonicRotateBack") {
    arc(GAP_END_DEG, RING_SWEEP_DEG)
    arrowHead(GAP_START_DEG, clockwise = false)
  }

  /** [RotateBack]'s mirror: the head sits on the right of the same gap and points clockwise. */
  val RotateForward: ImageVector = stroked("NitrosonicRotateForward") {
    arc(GAP_END_DEG, RING_SWEEP_DEG)
    arrowHead(GAP_END_DEG, clockwise = true)
  }

  /** Round and to the start again: ask the server. */
  val Refresh: ImageVector = stroked("NitrosonicRefresh") {
    arc(REFRESH_START_DEG, REFRESH_SWEEP_DEG)
    moveTo(19.4f, 4.2f)
    lineTo(19.4f, 8.8f)
    lineTo(14.8f, 8.8f)
  }

  /** In a menu: this is the one that is chosen. */
  val Check: ImageVector = stroked("NitrosonicCheck") {
    moveTo(5f, 12.5f)
    lineTo(10f, 17.5f)
    lineTo(19f, 7f)
  }

  /** The `Slower` half of the speed stepper. */
  val Minus: ImageVector = stroked("NitrosonicMinus") {
    moveTo(5.5f, 12f)
    lineTo(18.5f, 12f)
  }

  /** The `Faster` half. */
  val Plus: ImageVector = stroked("NitrosonicPlus") {
    moveTo(5.5f, 12f)
    lineTo(18.5f, 12f)
    moveTo(12f, 5.5f)
    lineTo(12f, 18.5f)
  }

  /**
   * The sleep timer.
   *
   * A crescent cut out of a disc rather than a stroked arc, because a stroke has one thickness and
   * a moon does not — the taper is the whole reason the shape reads as a moon and not as a `C`.
   * Two full circles in one path with [PathFillType.EvenOdd] does it: the second disc subtracts
   * itself from the first.
   */
  val Moon: ImageVector = solid("NitrosonicMoon", fillType = PathFillType.EvenOdd) {
    circle(12f, 12f, 8f)
    circle(17.5f, 7.5f, 7.6f)
  }

  /**
   * Sending audio somewhere else: a screen open at the corner the waves arrive from.
   *
   * The source dot is a zero-length segment with a round cap rather than a filled circle, so the
   * whole glyph stays one stroked path and matches the rest of the utility set.
   */
  val Cast: ImageVector = stroked("NitrosonicCast") {
    moveTo(4f, 9.5f)
    lineTo(4f, 5f)
    lineTo(20f, 5f)
    lineTo(20f, 19f)
    lineTo(10f, 19f)
    polyline(CAST_ORIGIN_X, CAST_ORIGIN_Y, CAST_INNER_WAVE, QUARTER_START_DEG, QUARTER_SWEEP_DEG)
    polyline(CAST_ORIGIN_X, CAST_ORIGIN_Y, CAST_OUTER_WAVE, QUARTER_START_DEG, QUARTER_SWEEP_DEG)
    moveTo(CAST_ORIGIN_X, CAST_ORIGIN_Y)
    lineTo(CAST_ORIGIN_X + DOT_NUDGE, CAST_ORIGIN_Y)
  }

  /**
   * The browse destinations, and the actions that sit in a top bar beside them.
   *
   * All stroked, per this set's one rule: transport is solid because a thumb finds it by mass,
   * and everything else is a line. A navigation bar full of filled shapes would compete with the
   * play button for exactly the attention the play button needs.
   */
  val Album: ImageVector = stroked("NitrosonicAlbum") {
    circle(CENTRE, CENTRE, 8f)
    circle(CENTRE, CENTRE, 2.4f)
  }

  val Folder: ImageVector = stroked("NitrosonicFolder") {
    moveTo(3.5f, 18.5f)
    lineTo(3.5f, 6f)
    lineTo(9.5f, 6f)
    lineTo(11.5f, 8.5f)
    lineTo(20.5f, 8.5f)
    lineTo(20.5f, 18.5f)
    close()
  }

  /** Three rules and a play mark: a list that is meant to be played, not merely read. */
  val Playlist: ImageVector = stroked("NitrosonicPlaylist") {
    moveTo(4f, 7f)
    lineTo(20f, 7f)
    moveTo(4f, 12f)
    lineTo(20f, 12f)
    moveTo(4f, 17f)
    lineTo(12.5f, 17f)
    moveTo(16f, 13.5f)
    lineTo(21f, 17f)
    lineTo(16f, 20.5f)
    close()
  }

  /** An arrow down onto a tray: kept on this phone. */
  val Download: ImageVector = stroked("NitrosonicDownload") {
    moveTo(12f, 4f)
    lineTo(12f, 15f)
    moveTo(7.5f, 10.5f)
    lineTo(12f, 15f)
    lineTo(16.5f, 10.5f)
    moveTo(5f, 19f)
    lineTo(19f, 19f)
  }

  /** A standing book: cover and spine. The shelf destination. */
  val Book: ImageVector = stroked("NitrosonicBook") {
    moveTo(6f, 4f)
    lineTo(18.5f, 4f)
    lineTo(18.5f, 20f)
    lineTo(6f, 20f)
    close()
    moveTo(9.2f, 4f)
    lineTo(9.2f, 20f)
  }

  val Search: ImageVector = stroked("NitrosonicSearch") {
    circle(10.5f, 10.5f, 6f)
    moveTo(14.9f, 14.9f)
    lineTo(20f, 20f)
  }

  /**
   * Two sliders, not a gear.
   *
   * A gear at 24dp is a ring of teeth two pixels wide, which resolves to a grey blob; two sliders
   * stay legible at every size this is drawn at and say the same thing.
   */
  val Settings: ImageVector = stroked("NitrosonicSettings") {
    moveTo(4f, 8.5f)
    lineTo(20f, 8.5f)
    circle(9f, 8.5f, 2.2f)
    moveTo(4f, 15.5f)
    lineTo(20f, 15.5f)
    circle(15f, 15.5f, 2.2f)
  }

  /** Two paths crossing: the order is not the order the list is in. */
  val Shuffle: ImageVector = stroked("NitrosonicShuffle") {
    moveTo(3.5f, 7f)
    lineTo(7.5f, 7f)
    lineTo(16f, 17f)
    lineTo(20.5f, 17f)
    moveTo(3.5f, 17f)
    lineTo(7.5f, 17f)
    lineTo(16f, 7f)
    lineTo(20.5f, 7f)
    moveTo(18f, 4.6f)
    lineTo(20.5f, 7f)
    lineTo(18f, 9.4f)
    moveTo(18f, 14.6f)
    lineTo(20.5f, 17f)
    lineTo(18f, 19.4f)
  }

  /** A list with a plus: add to what is already queued, rather than replacing it. */
  val QueueAdd: ImageVector = stroked("NitrosonicQueueAdd") {
    moveTo(4f, 6.5f)
    lineTo(19f, 6.5f)
    moveTo(4f, 11.5f)
    lineTo(19f, 11.5f)
    moveTo(4f, 16.5f)
    lineTo(11.5f, 16.5f)
    moveTo(16.5f, 13.5f)
    lineTo(16.5f, 20.5f)
    moveTo(13f, 17f)
    lineTo(20f, 17f)
  }

  /** The queue itself: the same list without the plus, and a mark showing where it is playing. */
  val Queue: ImageVector = stroked("NitrosonicQueue") {
    moveTo(4f, 6.5f)
    lineTo(20f, 6.5f)
    moveTo(4f, 11.5f)
    lineTo(20f, 11.5f)
    moveTo(4f, 16.5f)
    lineTo(12f, 16.5f)
    moveTo(15.5f, 13.5f)
    lineTo(20.5f, 16.5f)
    lineTo(15.5f, 19.5f)
    close()
  }

  /**
   * Move a queued row one place towards the front, and its mirror.
   *
   * A pair of chevrons rather than the grab handle this set used to carry. Drag-to-reorder is the
   * nicer gesture and it is not a *drawing* decision: Compose Foundation ships no reorderable list,
   * so it would be a hand-written pointer loop, and a gesture can only be proved on a device. Two
   * buttons say exactly what they do, work under a screen reader without any custom accessibility
   * action, and are checkable by a plain click.
   */
  val ArrowUp: ImageVector = stroked("NitrosonicArrowUp") {
    moveTo(6f, 14.5f)
    lineTo(12f, 8.5f)
    lineTo(18f, 14.5f)
  }

  val ArrowDown: ImageVector = stroked("NitrosonicArrowDown") {
    moveTo(6f, 9.5f)
    lineTo(12f, 15.5f)
    lineTo(18f, 9.5f)
  }

  /**
   * Up, out of a folder.
   *
   * A shaft as well as a chevron, unlike [ArrowUp] and [ArrowDown] beside it, because those two are
   * a *pair* in one row and read as a pair; this one appears alone at the start of a title bar,
   * where the platform's own back arrow is what a user is looking for.
   */
  val ArrowBack: ImageVector = stroked("NitrosonicArrowBack") {
    moveTo(19f, 12f)
    lineTo(5f, 12f)
    moveTo(11.5f, 5.5f)
    lineTo(5f, 12f)
    lineTo(11.5f, 18.5f)
  }

  /**
   * Promote and demote, the two thumbs on the player screen.
   *
   * Stroked, per this set's one rule — they are utilities, not transport — and the *lit* state is
   * carried by colour rather than by a second filled glyph. Two glyphs per control would double the
   * number of shapes a reader has to learn for a control whose whole meaning is on/off, and a
   * filled thumb would then outweigh the play button it sits under.
   *
   * [ThumbDown] is [ThumbUp] mirrored about the horizontal centre line (`y' = 24 - y`), which is
   * what makes the pair read as opposites at a glance rather than as two different hands.
   */
  val ThumbUp: ImageVector = stroked("NitrosonicThumbUp") {
    moveTo(3.5f, 11f)
    lineTo(7f, 11f)
    lineTo(7f, 20.5f)
    lineTo(3.5f, 20.5f)
    close()
    moveTo(9.5f, 20.5f)
    lineTo(17.5f, 20.5f)
    lineTo(20.5f, 13f)
    lineTo(14.5f, 13f)
    lineTo(15.5f, 7f)
    lineTo(13f, 3.5f)
    lineTo(9.5f, 11f)
    close()
  }

  val ThumbDown: ImageVector = stroked("NitrosonicThumbDown") {
    moveTo(3.5f, 13f)
    lineTo(7f, 13f)
    lineTo(7f, 3.5f)
    lineTo(3.5f, 3.5f)
    close()
    moveTo(9.5f, 3.5f)
    lineTo(17.5f, 3.5f)
    lineTo(20.5f, 11f)
    lineTo(14.5f, 11f)
    lineTo(15.5f, 17f)
    lineTo(13f, 20.5f)
    lineTo(9.5f, 13f)
    close()
  }

  /** Two arrows round in a loop: the queue starts again when it ends. */
  val Repeat: ImageVector = stroked("NitrosonicRepeat") { loop() }

  /** [Repeat] around a figure one: this track, and no other. */
  val RepeatOne: ImageVector = stroked("NitrosonicRepeatOne") {
    loop()
    moveTo(10.8f, 10.6f)
    lineTo(12.4f, 9.4f)
    lineTo(12.4f, 14.6f)
  }

  /** Dismisses the sleep timer. */
  val Close: ImageVector = stroked("NitrosonicClose") {
    moveTo(6.8f, 6.8f)
    lineTo(17.2f, 17.2f)
    moveTo(17.2f, 6.8f)
    lineTo(6.8f, 17.2f)
  }

  /** Two waves of slightly different length: the binaural generator's destination. */
  val Waves: ImageVector = stroked("NitrosonicWaves") {
    moveTo(3f, 9f)
    quadTo(5.25f, 5f, 7.5f, 9f)
    quadTo(9.75f, 13f, 12f, 9f)
    quadTo(14.25f, 5f, 16.5f, 9f)
    quadTo(18.75f, 13f, 21f, 9f)
    moveTo(3f, 16f)
    quadTo(5.6f, 12f, 8.2f, 16f)
    quadTo(10.8f, 20f, 13.4f, 16f)
    quadTo(16f, 12f, 18.6f, 16f)
    quadTo(19.8f, 17.8f, 21f, 17.2f)
  }

  /** A pencil: change this. */
  val Edit: ImageVector = stroked("NitrosonicEdit") {
    moveTo(4.5f, 19.5f)
    lineTo(5f, 15.8f)
    lineTo(15.6f, 5.2f)
    lineTo(18.8f, 8.4f)
    lineTo(8.2f, 19f)
    close()
    moveTo(13.4f, 7.4f)
    lineTo(16.6f, 10.6f)
  }

  /** A filled square: stop, as opposed to pause. */
  val Stop: ImageVector = solid("NitrosonicStop") {
    bar(6.5f, 6.5f, 17.5f, 17.5f)
  }

  /** Puts a player away: it came up over a screen, and goes back down. */
  val ChevronDown: ImageVector = stroked("NitrosonicChevronDown") {
    moveTo(5f, 9f)
    lineTo(12f, 16f)
    lineTo(19f, 9f)
  }

  /** Two lines to hold a row by while it is dragged. */
  val DragHandle: ImageVector = stroked("NitrosonicDragHandle") {
    moveTo(5f, 9.5f)
    lineTo(19f, 9.5f)
    moveTo(5f, 14.5f)
    lineTo(19f, 14.5f)
  }

  /** Three dots: more to do with this. */
  val More: ImageVector = solid("NitrosonicMore") {
    bar(10.8f, 4.8f, 13.2f, 7.2f)
    bar(10.8f, 10.8f, 13.2f, 13.2f)
    bar(10.8f, 16.8f, 13.2f, 19.2f)
  }

  /** Three lines getting shorter: in which order. */
  val Sort: ImageVector = stroked("NitrosonicSort") {
    moveTo(4f, 7f)
    lineTo(20f, 7f)
    moveTo(4f, 12f)
    lineTo(14.5f, 12f)
    moveTo(4f, 17f)
    lineTo(9f, 17f)
  }

  /** Three bars of different height: the row that is playing. */
  val NowPlaying: ImageVector = solid("NitrosonicNowPlaying") {
    bar(5f, 10f, 8f, 19f)
    bar(10.5f, 5f, 13.5f, 19f)
    bar(16f, 12.5f, 19f, 19f)
  }

  /** A ribbon: this place in the book. */
  val Bookmark: ImageVector = stroked("NitrosonicBookmark") {
    moveTo(6.5f, 4f)
    lineTo(17.5f, 4f)
    lineTo(17.5f, 20f)
    lineTo(12f, 15.8f)
    lineTo(6.5f, 20f)
    close()
  }

  // ---- Construction ----

  private fun builder(name: String) = ImageVector.Builder(
    name = name,
    defaultWidth = ICON_DP.dp,
    defaultHeight = ICON_DP.dp,
    viewportWidth = VIEWPORT,
    viewportHeight = VIEWPORT,
  )

  /**
   * Filled black, which is never what is drawn: `Icon` paints a vector through a tint colour
   * filter, so the fill here is only a placeholder saying "this region is solid".
   */
  private fun solid(
    name: String,
    fillType: PathFillType = PathFillType.NonZero,
    body: PathBuilder.() -> Unit,
  ): ImageVector = builder(name)
    .addPath(pathData = nodesOf(body), fill = SolidColor(Color.Black), pathFillType = fillType)
    .build()

  private fun stroked(name: String, body: PathBuilder.() -> Unit): ImageVector = builder(name)
    .addPath(
      pathData = nodesOf(body),
      stroke = SolidColor(Color.Black),
      strokeLineWidth = STROKE_WIDTH,
      strokeLineCap = StrokeCap.Round,
      strokeLineJoin = StrokeJoin.Round,
    )
    .build()

  private fun nodesOf(body: PathBuilder.() -> Unit) = PathBuilder().apply(body).nodes

  /** An axis-aligned rectangle, as four lines. */
  private fun PathBuilder.bar(left: Float, top: Float, right: Float, bottom: Float) {
    moveTo(left, top)
    lineTo(right, top)
    lineTo(right, bottom)
    lineTo(left, bottom)
    close()
  }

  /** What [Repeat] and [RepeatOne] share: over the top to the right, and back underneath. */
  private fun PathBuilder.loop() {
    moveTo(4f, 11f)
    lineTo(4f, 9f)
    quadTo(4f, 6.5f, 6.5f, 6.5f)
    lineTo(20f, 6.5f)
    moveTo(17f, 3.5f)
    lineTo(20f, 6.5f)
    lineTo(17f, 9.5f)
    moveTo(20f, 13f)
    lineTo(20f, 15f)
    quadTo(20f, 17.5f, 17.5f, 17.5f)
    lineTo(4f, 17.5f)
    moveTo(7f, 14.5f)
    lineTo(4f, 17.5f)
    lineTo(7f, 20.5f)
  }

  private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    polyline(cx, cy, r, 0f, FULL_TURN)
    close()
  }

  /** The nudge ring: [RING_RADIUS] about the viewport centre. */
  private fun PathBuilder.arc(startDeg: Float, sweepDeg: Float) {
    polyline(CENTRE, CENTRE, RING_RADIUS, startDeg, sweepDeg)
  }

  /**
   * A circular arc as a polyline.
   *
   * [ARC_SEGMENTS] over a full turn puts a vertex every 10 degrees, which at the sizes these are
   * drawn at (24-32dp) is under a third of a pixel off the true curve — invisible, and it avoids
   * `arcTo`'s large-arc/sweep flag pair, whose four-way ambiguity is genuinely hard to get right by
   * inspection and impossible to check without rendering.
   */
  private fun PathBuilder.polyline(cx: Float, cy: Float, r: Float, startDeg: Float, sweepDeg: Float) {
    val steps = (ARC_SEGMENTS * sweepDeg / FULL_TURN).toInt().coerceAtLeast(2)
    for (step in 0..steps) {
      val radians = (startDeg + sweepDeg * step / steps) * PI.toFloat() / HALF_TURN
      val x = cx + r * cos(radians)
      val y = cy + r * sin(radians)
      if (step == 0) moveTo(x, y) else lineTo(x, y)
    }
  }

  /**
   * A solid triangle on the ring at [atDeg], pointing the way travel goes.
   *
   * [clockwise] is the direction of *travel*, which is what the arrow means; on screen, with y
   * downward, that is the direction of increasing angle.
   */
  private fun PathBuilder.arrowHead(atDeg: Float, clockwise: Boolean) {
    val radians = atDeg * PI.toFloat() / HALF_TURN
    val outX = cos(radians)
    val outY = sin(radians)
    val px = CENTRE + RING_RADIUS * outX
    val py = CENTRE + RING_RADIUS * outY
    val sign = if (clockwise) 1f else -1f
    val tangentX = -outY * sign
    val tangentY = outX * sign
    val back = HEAD_SIZE * 0.35f
    moveTo(px + tangentX * HEAD_SIZE, py + tangentY * HEAD_SIZE)
    lineTo(px - tangentX * back + outX * HEAD_SIZE, py - tangentY * back + outY * HEAD_SIZE)
    lineTo(px - tangentX * back - outX * HEAD_SIZE, py - tangentY * back - outY * HEAD_SIZE)
    close()
  }

  private const val ICON_DP = 24
  private const val VIEWPORT = 24f
  private const val CENTRE = 12f
  private const val STROKE_WIDTH = 2f
  private const val FULL_TURN = 360f
  private const val HALF_TURN = 180f
  /** Clockwise, and up to the corner of the arrow, which is on the ring. */
  private const val REFRESH_START_DEG = 26.6f
  private const val REFRESH_SWEEP_DEG = 310f
  private const val ARC_SEGMENTS = 36

  /** The nudge ring, and the gap at the top of it the two arrowheads sit either side of. */
  private const val RING_RADIUS = 8f
  private const val GAP_START_DEG = 250f
  private const val GAP_END_DEG = 290f
  private const val RING_SWEEP_DEG = FULL_TURN - (GAP_END_DEG - GAP_START_DEG)
  private const val HEAD_SIZE = 2.7f

  /** [Cast]'s waves: a quarter turn out of the bottom-left corner the screen is open at. */
  private const val CAST_ORIGIN_X = 4f
  private const val CAST_ORIGIN_Y = 19f
  private const val CAST_INNER_WAVE = 3.2f
  private const val CAST_OUTER_WAVE = 6.4f
  private const val QUARTER_START_DEG = 270f
  private const val QUARTER_SWEEP_DEG = 90f

  /** Long enough to be a segment, short enough that a round cap renders it as a dot. */
  private const val DOT_NUDGE = 0.01f
}
