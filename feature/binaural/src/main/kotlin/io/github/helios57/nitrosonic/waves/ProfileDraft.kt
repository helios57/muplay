package io.github.helios57.nitrosonic.waves

import io.github.helios57.nitrosonic.binaural.BinauralProfile
import io.github.helios57.nitrosonic.binaural.Breathing
import io.github.helios57.nitrosonic.binaural.CurveShape
import io.github.helios57.nitrosonic.binaural.EndBehaviour
import io.github.helios57.nitrosonic.binaural.NoiseType
import io.github.helios57.nitrosonic.binaural.ProfileProblem
import io.github.helios57.nitrosonic.binaural.Segment
import io.github.helios57.nitrosonic.binaural.problemsOf

/** One step of a profile as the editor holds it: text, because a half-typed number is not one. */
data class SegmentDraft(
  val startBeat: String,
  val endBeat: String,
  val startCarrier: String,
  val endCarrier: String,
  val minutes: String,
  val curve: CurveShape = CurveShape.LINEAR,
) {
  fun toSegment(): Segment? {
    val numbers = listOf(startBeat, endBeat, startCarrier, endCarrier, minutes).map(::parseNumber)
    if (numbers.any { it == null }) return null
    val (sb, eb, sc, ec, min) = numbers.map { it!! }
    return Segment(sb, eb, sc, ec, min * 60.0, curve)
  }

  companion object {
    fun of(s: Segment) = SegmentDraft(
      startBeat = formatHz(s.startBeatHz), endBeat = formatHz(s.endBeatHz),
      startCarrier = formatHz(s.startCarrierHz), endCarrier = formatHz(s.endCarrierHz),
      minutes = formatHz(s.durationSeconds / 60.0), curve = s.curve,
    )
  }
}

/**
 * **A profile being edited.** Numbers stay text until [toProfile], so the editor can show "13."
 * while it is typed, and a comma is read as a decimal point -- the owner's keyboard is Swiss.
 */
data class ProfileDraft(
  val id: String,
  val name: String,
  val segments: List<SegmentDraft>,
  val amplitude: Double,
  val noiseType: NoiseType,
  val noiseLevel: Double,
  val fadeInSeconds: String,
  val fadeOutSeconds: String,
  val endBehaviour: EndBehaviour,
  val description: String,
  val beatPulse: Double = 0.0,
  val breathDepth: Double = 0.0,
  val breathsFrom: String = "12",
  val breathsTo: String = "8",
) {
  /** Pulse and breathing move the noise bed, so without one there is nothing to move. */
  private val hasBed get() = noiseType != NoiseType.NONE
  private val breathes get() = hasBed && breathDepth > 0.0

  /** Null while it breathes at a pace that is not a number yet. */
  private fun breathing(): Breathing? {
    val from = parseNumber(breathsFrom) ?: return null
    val to = parseNumber(breathsTo) ?: return null
    return Breathing(from, to, breathDepth)
  }

  /** The profile this draft describes, or null while any number in it does not parse. */
  fun toProfile(): BinauralProfile? {
    val steps = segments.map { it.toSegment() ?: return null }
    val fadeIn = parseNumber(fadeInSeconds) ?: return null
    val fadeOut = parseNumber(fadeOutSeconds) ?: return null
    val breathing = if (breathes) breathing() ?: return null else null
    return BinauralProfile(
      id = id, name = name.trim(), segments = steps, amplitude = amplitude,
      noiseType = noiseType, noiseLevel = if (noiseType == NoiseType.NONE) 0.0 else noiseLevel,
      fadeInSeconds = fadeIn, fadeOutSeconds = fadeOut, endBehaviour = endBehaviour,
      description = description, beatPulse = if (hasBed) beatPulse else 0.0, breathing = breathing,
    )
  }

  /** Everything to tell the listener about this draft, unreadable numbers first. */
  fun problems(): List<ProfileProblem> {
    val unreadable = buildList {
      segments.forEachIndexed { i, s ->
        if (s.toSegment() == null) add(ProfileProblem("Step ${i + 1}: every field needs a number.", blocking = true))
      }
      if (parseNumber(fadeInSeconds) == null || parseNumber(fadeOutSeconds) == null) {
        add(ProfileProblem("Fades need a number of seconds.", blocking = true))
      }
      if (breathes && breathing() == null) {
        add(ProfileProblem("Breathing needs a number of breaths a minute.", blocking = true))
      }
    }
    return unreadable.ifEmpty { problemsOf(toProfile()!!) }
  }

  val canSave: Boolean get() = problems().none { it.blocking }

  fun withSegment(index: Int, transform: (SegmentDraft) -> SegmentDraft) =
    copy(segments = segments.mapIndexed { i, s -> if (i == index) transform(s) else s })

  /** A new step continuing from where the last one ends, steady for five minutes. */
  fun withStepAdded(): ProfileDraft {
    val last = segments.lastOrNull()
    val step = SegmentDraft(
      startBeat = last?.endBeat ?: "10", endBeat = last?.endBeat ?: "10",
      startCarrier = last?.endCarrier ?: "200", endCarrier = last?.endCarrier ?: "200",
      minutes = "5",
    )
    return copy(segments = segments + step)
  }

  fun withStepRemoved(index: Int) =
    if (segments.size <= 1) this else copy(segments = segments.filterIndexed { i, _ -> i != index })

  companion object {
    fun of(profile: BinauralProfile) = steady(profile).let { draft ->
      val breathing = profile.breathing ?: return@let draft
      draft.copy(
        breathDepth = breathing.depth,
        breathsFrom = formatHz(breathing.startPerMinute),
        breathsTo = formatHz(breathing.endPerMinute),
      )
    }

    private fun steady(profile: BinauralProfile) = ProfileDraft(
      id = profile.id, name = profile.name, segments = profile.segments.map(SegmentDraft::of),
      amplitude = profile.amplitude, noiseType = profile.noiseType, noiseLevel = profile.noiseLevel,
      fadeInSeconds = formatHz(profile.fadeInSeconds), fadeOutSeconds = formatHz(profile.fadeOutSeconds),
      endBehaviour = profile.endBehaviour, description = profile.description,
      beatPulse = profile.beatPulse,
    )
  }
}

/** "13,46", " 13.46 " and "13.46" are all 13.46; anything else is no number. */
fun parseNumber(text: String): Double? =
  text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
