package io.github.helios57.nitrosonic.binaural

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Renders a [BinauralProfile] to interleaved stereo `float` PCM. Pure and deterministic: the same
 * profile, rate and seed give the same samples on every run, which is what the tests assert on.
 *
 * ### Why there are no clicks
 *
 * - **Each ear is one phase accumulator in 64-bit double, and only the increment changes.** The
 *   frequency is re-evaluated from the [ProfileTimeline] every [CONTROL_FRAMES] samples, well under
 *   a millisecond, and the phase is advanced by `2 pi f / fs`; it is never assigned. A segment seam, a curve change, a restart of the
 *   gain ramp -- none of them touches the phase, so the waveform is continuous and its derivative is
 *   bounded by the frequency alone.
 * - **Nothing steps.** Amplitude and noise level go through a one-pole smoother (about 20 ms), the
 *   fades are raised cosines, and [replaceProfile] glides from the frequency that was sounding to
 *   the new profile's over [SLEW_SECONDS] rather than jumping.
 * - **A stop is a fade.** [release] ramps to silence with a raised cosine and only then finishes.
 *
 * ### Time
 *
 * Time is `frame / sampleRate`, derived rather than accumulated, so no rounding drifts over an
 * eight-hour night. The phase is the one accumulated quantity, and doubles hold it to about 1e-12 of
 * a cycle after 48000 x 28800 additions.
 *
 * Not thread-safe: one thread renders, and anything that wants to change the synthesiser asks that
 * thread to (`:feature:binaural`'s `BinauralPlayer` does).
 */
class BinauralSynth(
  profile: BinauralProfile,
  val sampleRate: Int = SAMPLE_RATE,
  seed: Long = DEFAULT_SEED,
) {
  var profile: BinauralProfile = profile
    private set
  private var timeline = ProfileTimeline(profile)

  private var frame = 0L
  private var phaseLeft = 0.0
  private var phaseRight = 0.0
  private var lastLeftHz = 0.0
  private var lastRightHz = 0.0

  private var amplitude = profile.amplitude

  /**
   * The listener's own volume for the tones, 0 to 1, on top of the profile's levels. Separate from
   * the profile so turning the tones down under music is not an edit of the program, and smoothed
   * like everything else so dragging a slider does not crackle.
   */
  var masterGain: Double = 1.0
    set(value) {
      field = value.coerceIn(0.0, 1.0)
    }
  private var master = masterGain
  private val noiseGain = DoubleArray(NoiseType.entries.size)
  private val noiseLeft = Array(NoiseType.entries.size) { NoiseGenerator(NoiseType.entries[it], seed) }
  private val noiseRight = Array(NoiseType.entries.size) { NoiseGenerator(NoiseType.entries[it], seed xor RIGHT_SEED_MASK) }

  private var slewStartFrame = Long.MIN_VALUE
  private var slewFromLeftHz = 0.0
  private var slewFromRightHz = 0.0

  private var releaseStartFrame = -1L
  private var releaseFrames = 0L

  private val smoothingCoefficient = 1.0 - exp(-1.0 / (SMOOTHING_SECONDS * sampleRate))
  private val phaseStep = 2.0 * PI / sampleRate

  private var totalFrames = 0L

  /** Where each noise is heading. Kept, because it is read for every sample. */
  private val noiseTarget = DoubleArray(NoiseType.entries.size)

  private var beatPulse = profile.beatPulse

  /** How far into the current breath the bed is, 0 to 1. Begins at the quiet end. */
  private var breathPhase = 0.0

  /** Smoothed, so an edit that switches the breathing on or off while it sounds does not click. */
  private var breathGain = breathTarget()
  private val controlSmoothing = smoothingOver(CONTROL_FRAMES)

  init {
    readProfile()
    noiseTarget.copyInto(noiseGain)
  }

  private fun readProfile() {
    totalFrames = (timeline.totalSeconds * sampleRate).roundToLong()
    NoiseType.entries.forEach { noiseTarget[it.ordinal] = targetNoiseGain(it) }
  }

  /** Seconds of audio rendered so far. */
  val positionSeconds: Double get() = frame.toDouble() / sampleRate

  /** True once a [EndBehaviour.STOP] program has played out, or a [release] has completed. */
  val isFinished: Boolean
    get() = (releaseStartFrame >= 0 && frame - releaseStartFrame >= releaseFrames) ||
      (profile.endBehaviour == EndBehaviour.STOP && frame >= totalFrames)

  /** What the program is doing now. */
  fun sample(): TimelineSample = timeline.at(positionSeconds)

  /**
   * Begin a fade to silence over [seconds], after which the synthesiser is finished. A fade already
   * under way can only be made faster, and goes on from the level it has reached.
   */
  fun release(seconds: Double) {
    val wanted = (seconds * sampleRate).roundToLong().coerceAtLeast(1L)
    if (releaseStartFrame < 0) {
      releaseStartFrame = frame
      releaseFrames = wanted
    } else if (wanted < releaseFrames) {
      val done = (frame - releaseStartFrame).toDouble() / releaseFrames
      releaseStartFrame = frame - (done * wanted).roundToLong()
      releaseFrames = wanted
    }
  }

  /**
   * Switch to an edited [replacement] without a click and without losing the place: the position
   * carries over, the phase carries over, and the frequency glides from what was sounding to what
   * the new program says over [SLEW_SECONDS].
   */
  fun replaceProfile(replacement: BinauralProfile) {
    slewFromLeftHz = lastLeftHz
    slewFromRightHz = lastRightHz
    slewStartFrame = frame
    profile = replacement
    timeline = ProfileTimeline(replacement)
    readProfile()
  }

  /**
   * Fill [out] with up to [frames] stereo frames (`out.size >= 2 * frames`) and return how many were
   * written. Fewer than asked only when a [EndBehaviour.STOP] program or a [release] ends.
   */
  fun render(out: FloatArray, frames: Int): Int {
    require(out.size >= frames * 2) { "buffer holds ${out.size / 2} frames, asked for $frames" }
    var written = 0
    while (written < frames && !isFinished) {
      val length = minOf(frames - written, framesToNextControl(), framesLeft())
      renderStretch(out, written, length)
      written += length
    }
    return written
  }

  /** Stretches end at fixed frames, so what is rendered does not depend on how much is asked for. */
  private fun framesToNextControl(): Int = CONTROL_FRAMES - (frame % CONTROL_FRAMES).toInt()

  /** Frames until the program or a release is over, at least one while [isFinished] is false. */
  private fun framesLeft(): Int {
    var left = Long.MAX_VALUE
    if (profile.endBehaviour == EndBehaviour.STOP) left = totalFrames - frame
    if (releaseStartFrame >= 0) left = minOf(left, releaseStartFrame + releaseFrames - frame)
    return left.coerceAtMost(CONTROL_FRAMES.toLong()).toInt()
  }

  /**
   * One stretch of at most [CONTROL_FRAMES]. Everything that moves slowly is worked out at its two
   * ends and drawn straight between them; only the phases, the noise and the smoothers run for
   * every sample. The frequencies are those of the middle of the stretch, which for a straight glide
   * advances the phase by exactly what every sample on its own would have.
   */
  private fun renderStretch(out: FloatArray, offset: Int, length: Int) {
    val start = frame.toDouble() / sampleRate
    val end = (frame + length).toDouble() / sampleRate
    val middle = (start + end) / 2.0
    val carrier = timeline.carrierAt(middle)
    val beat = timeline.beatAt(middle)
    var leftHz = leftHz(carrier, beat)
    var rightHz = rightHz(carrier, beat)
    if (slewStartFrame != Long.MIN_VALUE) {
      val x = (frame + length / 2.0 - slewStartFrame) / (SLEW_SECONDS * sampleRate)
      if (x >= 1.0) {
        slewStartFrame = Long.MIN_VALUE
      } else {
        val w = x * x * (3.0 - 2.0 * x)
        leftHz = slewFromLeftHz * (1.0 - w) + leftHz * w
        rightHz = slewFromRightHz * (1.0 - w) + rightHz * w
      }
    }
    lastLeftHz = leftHz
    lastRightHz = rightHz
    val leftStep = phaseStep * leftHz
    val rightStep = phaseStep * rightHz

    var gain = timeline.envelopeAt(start) * releaseGainAt(frame)
    val gainStep = (timeline.envelopeAt(end) * releaseGainAt(frame + length) - gain) / length

    var pulse = pulseGain(phaseLeft - phaseRight)
    val pulseStep = (pulseGain(phaseLeft - phaseRight + (leftStep - rightStep) * length) - pulse) / length
    var breath = breathGain
    profile.breathing?.let {
      breathPhase = (breathPhase + it.perMinuteAt(middle / timeline.totalSeconds) / 60.0 * (end - start)) % 1.0
    }
    val settle = if (length == CONTROL_FRAMES) controlSmoothing else smoothingOver(length)
    breathGain += (breathTarget() - breathGain) * settle
    beatPulse += (profile.beatPulse - beatPulse) * settle
    val breathStep = (breathGain - breath) / length

    var n = 2 * offset
    repeat(length) {
      amplitude += (profile.amplitude - amplitude) * smoothingCoefficient
      master += (masterGain - master) * smoothingCoefficient
      var bedLeft = 0.0
      var bedRight = 0.0
      for (i in noiseGain.indices) {
        val target = noiseTarget[i]
        if (noiseGain[i] <= SILENT_GAIN && target == 0.0) continue
        noiseGain[i] += (target - noiseGain[i]) * smoothingCoefficient
        bedLeft += noiseLeft[i].next() * noiseGain[i]
        bedRight += noiseRight[i].next() * noiseGain[i]
      }
      val bed = pulse * breath
      val level = gain * master
      out[n++] = limit((sin(phaseLeft) * amplitude + bedLeft * bed) * level).toFloat()
      out[n++] = limit((sin(phaseRight) * amplitude + bedRight * bed) * level).toFloat()
      phaseLeft = wrap(phaseLeft + leftStep)
      phaseRight = wrap(phaseRight + rightStep)
      gain += gainStep
      pulse += pulseStep
      breath += breathStep
    }
    frame += length
  }

  /**
   * The bed's gain at [beatPhase], the angle between the two ears' tones: loudest where they meet,
   * which over a loudspeaker is where they add up, so the bed and the tones pulse as one.
   */
  private fun pulseGain(beatPhase: Double): Double = 1.0 - beatPulse * (0.5 - 0.5 * cos(beatPhase))

  private fun breathTarget(): Double = profile.breathing?.gainAt(breathPhase) ?: 1.0

  /** What the 20 ms smoother covers in [frames] samples at once. */
  private fun smoothingOver(frames: Int): Double = 1.0 - exp(-frames / (SMOOTHING_SECONDS * sampleRate))

  private fun targetNoiseGain(type: NoiseType): Double =
    if (type == profile.noiseType && type != NoiseType.NONE) profile.noiseLevel else 0.0

  private fun releaseGainAt(at: Long): Double {
    if (releaseStartFrame < 0) return 1.0
    val x = (at - releaseStartFrame).toDouble() / releaseFrames
    return if (x >= 1.0) 0.0 else 0.5 + 0.5 * cos(PI * x)
  }

  private fun wrap(phase: Double): Double = if (phase >= TWO_PI) phase - TWO_PI else phase

  /** Identity up to 0.9, then a smooth tanh knee to 1.0: a bed on top of the tones cannot clip. */
  private fun limit(x: Double): Double {
    val a = abs(x)
    if (a <= KNEE) return x
    val shaped = KNEE + (1.0 - KNEE) * tanh((a - KNEE) / (1.0 - KNEE))
    return if (x < 0) -shaped else shaped
  }

  companion object {
    const val SAMPLE_RATE = 48_000
    const val DEFAULT_SEED = 0x5EEDB1AL

    /** How long a changed amplitude or noise level takes to settle. */
    const val SMOOTHING_SECONDS = 0.02

    /** How long an edited program takes to glide from the old frequency to the new. */
    const val SLEW_SECONDS = 0.5

    /**
     * How many samples share one look at the timeline: 0.7 ms. A program moves by less than a
     * thousandth of a hertz in that time, and looking for every sample was more than half of the work.
     */
    const val CONTROL_FRAMES = 32

    private const val TWO_PI = 2.0 * PI
    private const val SILENT_GAIN = 1e-6
    private const val KNEE = 0.9
    private const val RIGHT_SEED_MASK = 0x5DEECE66DL
  }
}
