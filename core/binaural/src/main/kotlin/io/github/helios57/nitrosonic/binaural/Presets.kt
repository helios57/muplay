package io.github.helios57.nitrosonic.binaural

/**
 * The profiles the app ships with. Each can be edited on the phone (the edit is stored as an
 * override under the same id, and "Reset" removes it) and duplicated into a profile of the user's
 * own.
 *
 * **These numbers are design defaults, not a clinical protocol.** They follow the conventions in
 * `docs/BINAURAL.md`: the band a beat sits in (delta below 4 Hz, theta 4 to 8, alpha 8 to 12, SMR 12
 * to 15, beta 15 to 30), carriers between 100 and 300 Hz where beats are heard most clearly, calm
 * programs on low carriers, and slow glides -- roughly 0.2 to 0.5 Hz a minute on the way down,
 * because the whole idea rests on the brain following the beat, which big jumps would defeat. No
 * vendor's preset table could be read to copy from, so none is claimed.
 *
 * The one number that is not ours is Concentrate's: 13.46 Hz, left 158.44 Hz and right 144.98 Hz,
 * is the owner's own example from the app they used before. `left = carrier + beat / 2` and
 * `right = carrier - beat / 2` reproduce it exactly from carrier 151.71 Hz.
 *
 * Ids are stable forever: an override is keyed by them, so renaming an id would orphan every
 * listener's edits of that profile.
 */
object Presets {

  private const val MIN = 60.0

  val meditate = BinauralProfile.static(
    id = "meditate", name = "Meditate", beatHz = 7.0, carrierHz = 200.0,
    durationSeconds = 20 * MIN, noiseType = NoiseType.PINK, noiseLevel = 0.02,
    description = "Theta at the edge of alpha. Calm, inward attention.",
  )

  val focus = BinauralProfile.static(
    id = "focus", name = "Focus", beatHz = 18.0, carrierHz = 250.0,
    durationSeconds = 45 * MIN,
    description = "Beta. Alert, active thinking.",
  )

  val concentrate = BinauralProfile.static(
    id = "concentrate", name = "Concentrate", beatHz = 13.46, carrierHz = 151.71,
    durationSeconds = 45 * MIN,
    description = "Low beta at the SMR band: relaxed but sustained attention.",
  )

  val creative = BinauralProfile.static(
    id = "creative", name = "Creative", beatHz = 8.0, carrierHz = 200.0,
    durationSeconds = 30 * MIN, noiseType = NoiseType.PINK, noiseLevel = 0.02,
    description = "The alpha and theta border, where ideas drift.",
  )

  val sleep = BinauralProfile.static(
    id = "sleep", name = "Sleep", beatHz = 3.5, carrierHz = 150.0,
    durationSeconds = 60 * MIN, noiseType = NoiseType.BROWN, noiseLevel = 0.03,
    fadeOutSeconds = 120.0,
    description = "Light delta, just under theta, for falling asleep.",
  )

  val deepSleep = BinauralProfile.static(
    id = "deep-sleep", name = "Deep sleep", beatHz = 2.0, carrierHz = 120.0,
    durationSeconds = 90 * MIN, noiseType = NoiseType.BROWN, noiseLevel = 0.03,
    fadeOutSeconds = 300.0,
    description = "Delta, the slow waves of deep sleep.",
  )

  val relax = BinauralProfile.static(
    id = "relax", name = "Relax", beatHz = 10.0, carrierHz = 200.0,
    durationSeconds = 20 * MIN, noiseType = NoiseType.PINK, noiseLevel = 0.02,
    description = "Alpha. Relaxed wakefulness.",
  )

  val hypnosis = BinauralProfile.static(
    id = "hypnosis", name = "Hypnosis", beatHz = 6.0, carrierHz = 150.0,
    durationSeconds = 30 * MIN, noiseType = NoiseType.PINK, noiseLevel = 0.02,
    description = "Deep theta: trance, dream-like awareness.",
  )

  /**
   * The owner's own description: *"starts with meditation, goes to sleep and deep sleep / hypnosis
   * for 20 minutes (slow) then comes back up"*. Five minutes from meditation to the edge of sleep,
   * five more into sleep, twenty minutes held low and drifting slowly, then six minutes back up to
   * alert -- the return is what makes it a nap rather than a night.
   */
  val powerNap = BinauralProfile(
    id = "power-nap", name = "Power nap",
    segments = listOf(
      Segment(startBeatHz = 8.0, endBeatHz = 6.0, startCarrierHz = 200.0, endCarrierHz = 175.0, durationSeconds = 5 * MIN),
      Segment(startBeatHz = 6.0, endBeatHz = 4.0, startCarrierHz = 175.0, endCarrierHz = 150.0, durationSeconds = 5 * MIN),
      Segment(startBeatHz = 4.0, endBeatHz = 2.5, startCarrierHz = 150.0, endCarrierHz = 130.0, durationSeconds = 20 * MIN, curve = CurveShape.SMOOTH),
      Segment(startBeatHz = 2.5, endBeatHz = 8.0, startCarrierHz = 130.0, endCarrierHz = 180.0, durationSeconds = 3 * MIN, curve = CurveShape.SMOOTH),
      Segment(startBeatHz = 8.0, endBeatHz = 14.0, startCarrierHz = 180.0, endCarrierHz = 220.0, durationSeconds = 3 * MIN),
    ),
    noiseType = NoiseType.PINK, noiseLevel = 0.02,
    description = "Meditation, down into sleep, twenty slow minutes deep, then back up awake.",
  )

  val sleepOnset = BinauralProfile(
    id = "fall-asleep", name = "Fall asleep",
    segments = listOf(
      Segment(startBeatHz = 10.0, endBeatHz = 7.0, startCarrierHz = 200.0, endCarrierHz = 170.0, durationSeconds = 10 * MIN),
      Segment(startBeatHz = 7.0, endBeatHz = 4.0, startCarrierHz = 170.0, endCarrierHz = 140.0, durationSeconds = 20 * MIN),
      Segment(startBeatHz = 4.0, endBeatHz = 2.5, startCarrierHz = 140.0, endCarrierHz = 120.0, durationSeconds = 15 * MIN),
      Segment(beatHz = 2.5, carrierHz = 120.0, durationSeconds = 10 * MIN),
    ),
    noiseType = NoiseType.BROWN, noiseLevel = 0.03, fadeOutSeconds = 300.0,
    description = "Alpha to theta to delta over 45 minutes, then fades out.",
  )

  val night = BinauralProfile(
    id = "deep-sleep-night", name = "Deep sleep night",
    segments = listOf(
      Segment(startBeatHz = 6.0, endBeatHz = 2.0, startCarrierHz = 150.0, endCarrierHz = 120.0, durationSeconds = 20 * MIN),
      Segment(startBeatHz = 2.0, endBeatHz = 1.5, startCarrierHz = 120.0, endCarrierHz = 120.0, durationSeconds = 440 * MIN, curve = CurveShape.SMOOTH),
      Segment(beatHz = 1.5, carrierHz = 120.0, durationSeconds = 20 * MIN),
    ),
    amplitude = 0.06, noiseType = NoiseType.BROWN, noiseLevel = 0.025, fadeOutSeconds = 1200.0,
    description = "Down into delta and held there for eight hours, quietly.",
  )

  /**
   * For children, and for a loudspeaker: the bed carries the program, in waves to breathe along
   * with that slow down, and pulses softly with the beat. Pink and not brown, because a phone's own
   * speaker plays next to nothing of brown noise.
   *
   * It ends in silence after 25 minutes on purpose, and never goes below 3 Hz: sound at 0.8 Hz
   * before sleep delayed falling asleep (Ngo et al. 2013). The breathing pace is this app's own
   * careful choice. No tested value for children was found; the 6 a minute used with adults is too
   * slow for a child to follow without effort.
   */
  val goodNight = BinauralProfile(
    id = "good-night", name = "Good night",
    segments = listOf(
      Segment(startBeatHz = 8.0, endBeatHz = 5.0, startCarrierHz = 200.0, endCarrierHz = 180.0, durationSeconds = 8 * MIN),
      Segment(startBeatHz = 5.0, endBeatHz = 3.0, startCarrierHz = 180.0, endCarrierHz = 160.0, durationSeconds = 10 * MIN),
      Segment(beatHz = 3.0, carrierHz = 160.0, durationSeconds = 7 * MIN),
    ),
    amplitude = 0.04, noiseType = NoiseType.PINK, noiseLevel = 0.04, fadeOutSeconds = 600.0,
    beatPulse = 0.3, breathing = Breathing(startPerMinute = 14.0, endPerMinute = 8.0, depth = 0.7),
    description = "Soft waves to breathe with, slower and slower, then silence. Works on a speaker too.",
  )

  /** [goodNight] for three in the morning: shorter, quieter, and slow from the start. */
  val backToSleep = BinauralProfile(
    id = "back-to-sleep", name = "Back to sleep",
    segments = listOf(
      Segment(startBeatHz = 6.0, endBeatHz = 3.0, startCarrierHz = 180.0, endCarrierHz = 160.0, durationSeconds = 8 * MIN),
      Segment(beatHz = 3.0, carrierHz = 160.0, durationSeconds = 4 * MIN),
    ),
    amplitude = 0.03, noiseType = NoiseType.PINK, noiseLevel = 0.03, fadeOutSeconds = 360.0,
    beatPulse = 0.3, breathing = Breathing(startPerMinute = 11.0, endPerMinute = 8.0, depth = 0.7),
    description = "Twelve quiet minutes for waking up in the night, then silence. Works on a speaker too.",
  )

  /**
   * The one beat with a sleep trial behind it: 0.25 Hz on 250 Hz brought deep sleep sooner in twelve
   * adults, and a repeat with twenty-two found no difference. An experiment, and named as one.
   */
  val slowWaves = BinauralProfile(
    id = "slow-waves", name = "Slow waves",
    segments = listOf(
      Segment(beatHz = 0.25, carrierHz = 250.0, durationSeconds = 20 * MIN),
      Segment(startBeatHz = 0.25, endBeatHz = 0.25, startCarrierHz = 250.0, endCarrierHz = 220.0, durationSeconds = 10 * MIN),
    ),
    amplitude = 0.06, fadeOutSeconds = 600.0,
    description = "An experiment for adults: one very slow beat. Headphones needed.",
  )

  val deepMeditation = BinauralProfile(
    id = "deep-meditation", name = "Deep meditation",
    segments = listOf(
      Segment(startBeatHz = 10.0, endBeatHz = 7.0, startCarrierHz = 200.0, endCarrierHz = 180.0, durationSeconds = 10 * MIN),
      Segment(startBeatHz = 7.0, endBeatHz = 6.0, startCarrierHz = 180.0, endCarrierHz = 170.0, durationSeconds = 15 * MIN, curve = CurveShape.SMOOTH),
      Segment(startBeatHz = 6.0, endBeatHz = 8.0, startCarrierHz = 170.0, endCarrierHz = 190.0, durationSeconds = 5 * MIN),
    ),
    noiseType = NoiseType.PINK, noiseLevel = 0.02,
    description = "Alpha into theta, a long stay, and a gentle return.",
  )

  val focusSession = BinauralProfile(
    id = "focus-session", name = "Focus session",
    segments = listOf(
      Segment(startBeatHz = 12.0, endBeatHz = 18.0, startCarrierHz = 200.0, endCarrierHz = 250.0, durationSeconds = 5 * MIN),
      Segment(startBeatHz = 18.0, endBeatHz = 16.0, startCarrierHz = 250.0, endCarrierHz = 250.0, durationSeconds = 33 * MIN, curve = CurveShape.SMOOTH),
      Segment(startBeatHz = 16.0, endBeatHz = 10.0, startCarrierHz = 250.0, endCarrierHz = 200.0, durationSeconds = 12 * MIN),
    ),
    description = "Up into beta, held for half an hour, then eased off.",
  )

  val wakeUp = BinauralProfile(
    id = "wake-up", name = "Wake up",
    segments = listOf(
      Segment(startBeatHz = 6.0, endBeatHz = 10.0, startCarrierHz = 160.0, endCarrierHz = 200.0, durationSeconds = 5 * MIN),
      Segment(startBeatHz = 10.0, endBeatHz = 18.0, startCarrierHz = 200.0, endCarrierHz = 260.0, durationSeconds = 10 * MIN),
    ),
    description = "From theta up to beta in fifteen minutes.",
  )

  /** Programs first (the dynamic ones, bedtime on top), then the steady tones, each in the order a day runs. */
  val all: List<BinauralProfile> = listOf(
    goodNight, backToSleep, powerNap, sleepOnset, night, slowWaves, deepMeditation, focusSession, wakeUp,
    meditate, relax, focus, concentrate, creative, hypnosis, sleep, deepSleep,
  )

  private val byId = all.associateBy { it.id }

  fun builtIn(id: String): BinauralProfile? = byId[id]
}
