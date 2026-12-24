package io.github.helios57.nitrosonic.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * Nitrosonic's palette. **Two voices, one chassis** — and that is a statement about the product, not a
 * decoration on it.
 *
 * This app's own store listing puts the same sentence at the top of its description: music and
 * audiobooks are *kept apart*, and a book opens in "a different instrument, not a mode" of the
 * music player. The palette says so before a word is read:
 *
 * - **`primary` is the music voice — cold light.** The blue-green of a level meter or a DAC's
 *   power LED. `PlayerScreen`, `MiniPlayer` and everything in `:feature:library` are lit by it.
 * - **`tertiary` is the audiobook voice — warm light.** A reading lamp. `BookshelfScreen`,
 *   `BookScreen` and `BookPlayerScreen` use it exactly where the music screens use `primary`:
 *   progress, the artist/chapter line, "how much is left".
 * - **The chassis is shared.** Surfaces, outlines and type are identical across both, so the two
 *   instruments never read as two apps — only as two lamps over one deck.
 *
 * The neutrals are not grey. Light mode is a **warm paper** neutral and dark mode a **cold
 * graphite** one, which is the other thing this product is for: the listing's "made for listening
 * with the screen off" is a real brief, and the dark scheme is the one most of this app's life is
 * spent in. It is built first, and the light scheme is derived from it rather than the reverse.
 *
 * Every role Material 3 defines is given a value here. The previous palette set six and let
 * `lightColorScheme()`/`darkColorScheme()` default the other thirty-odd to the framework's baseline
 * purple, which is why surfaces and containers read as the Compose template: the *accent* had been
 * changed and the *chassis* had not. Filling the scheme in is most of what this file is for.
 *
 * Contrast was checked for the pairs that carry text or icons, against WCAG AA (4.5:1) for body and
 * 3:1 for large/graphical:
 *
 * | pair                                        | ratio  |
 * |---------------------------------------------|--------|
 * | `NitrosonicPrimaryLight` on `…SurfaceLight`      | ~5.5:1 |
 * | white on `NitrosonicPrimaryLight`                | ~5.4:1 |
 * | `NitrosonicTertiaryLight` on `…SurfaceLight`     | ~6.1:1 |
 * | `NitrosonicOnSurfaceLight` on `…SurfaceLight`    | ~15:1  |
 * | `NitrosonicPrimaryDark` on `…SurfaceDark`        | ~11:1  |
 * | `NitrosonicTertiaryDark` on `…SurfaceDark`       | ~10:1  |
 * | `NitrosonicOnSurfaceVariantDark` on `…SurfaceDark`| ~9:1  |
 *
 * Kept as top-level `val`s rather than moved inside the two schemes because `ThemeTest` names two
 * of them, and because a reviewer comparing the light and dark halves of one role wants them on
 * adjacent lines.
 */

// ---- The music voice: cold light. ----

val NitrosonicPrimaryLight = Color(0xFF00695E)
val NitrosonicOnPrimaryLight = Color(0xFFFFFFFF)
val NitrosonicPrimaryContainerLight = Color(0xFF7FF8E4)
val NitrosonicOnPrimaryContainerLight = Color(0xFF00201B)

val NitrosonicPrimaryDark = Color(0xFF5EDBC7)
val NitrosonicOnPrimaryDark = Color(0xFF003731)
val NitrosonicPrimaryContainerDark = Color(0xFF005048)
val NitrosonicOnPrimaryContainerDark = Color(0xFF7FF8E4)

// ---- Secondary: the same voice, spoken quietly. Chips, tonal buttons, inactive tracks. ----

val NitrosonicSecondaryLight = Color(0xFF4A635E)
val NitrosonicOnSecondaryLight = Color(0xFFFFFFFF)
val NitrosonicSecondaryContainerLight = Color(0xFFCCE8E1)
val NitrosonicOnSecondaryContainerLight = Color(0xFF06201C)

val NitrosonicSecondaryDark = Color(0xFFB1CCC6)
val NitrosonicOnSecondaryDark = Color(0xFF1C3531)
val NitrosonicSecondaryContainerDark = Color(0xFF334B47)
val NitrosonicOnSecondaryContainerDark = Color(0xFFCCE8E1)

// ---- The audiobook voice: warm light. ----

val NitrosonicTertiaryLight = Color(0xFF7A5900)
val NitrosonicOnTertiaryLight = Color(0xFFFFFFFF)
val NitrosonicTertiaryContainerLight = Color(0xFFFFDF9B)
val NitrosonicOnTertiaryContainerLight = Color(0xFF261A00)

val NitrosonicTertiaryDark = Color(0xFFF2C14E)
val NitrosonicOnTertiaryDark = Color(0xFF402D00)
val NitrosonicTertiaryContainerDark = Color(0xFF5C4300)
val NitrosonicOnTertiaryContainerDark = Color(0xFFFFDF9B)

// ---- Error. Material's own, unchanged: a red that means one thing everywhere. ----

val NitrosonicErrorLight = Color(0xFFBA1A1A)
val NitrosonicOnErrorLight = Color(0xFFFFFFFF)
val NitrosonicErrorContainerLight = Color(0xFFFFDAD6)
val NitrosonicOnErrorContainerLight = Color(0xFF410002)

val NitrosonicErrorDark = Color(0xFFFFB4AB)
val NitrosonicOnErrorDark = Color(0xFF690005)
val NitrosonicErrorContainerDark = Color(0xFF93000A)
val NitrosonicOnErrorContainerDark = Color(0xFFFFDAD6)

// ---- The chassis. Warm paper in light, cold graphite in dark. ----

val NitrosonicBackgroundLight = Color(0xFFFBF9F5)
val NitrosonicOnBackgroundLight = Color(0xFF1A1C1B)
val NitrosonicSurfaceLight = Color(0xFFFBF9F5)
val NitrosonicOnSurfaceLight = Color(0xFF1A1C1B)
val NitrosonicSurfaceVariantLight = Color(0xFFDBE5E1)
val NitrosonicOnSurfaceVariantLight = Color(0xFF3F4946)
val NitrosonicOutlineLight = Color(0xFF6F7976)
val NitrosonicOutlineVariantLight = Color(0xFFBFC9C5)

/** The five surface tiers a shelf needs to stack a card on a page without a border. */
val NitrosonicSurfaceContainerLowestLight = Color(0xFFFFFFFF)
val NitrosonicSurfaceContainerLowLight = Color(0xFFF5F3EF)
val NitrosonicSurfaceContainerLight = Color(0xFFEFEDE9)
val NitrosonicSurfaceContainerHighLight = Color(0xFFE9E7E3)
val NitrosonicSurfaceContainerHighestLight = Color(0xFFE3E1DD)

val NitrosonicInverseSurfaceLight = Color(0xFF2E312F)
val NitrosonicInverseOnSurfaceLight = Color(0xFFEFF1EE)
val NitrosonicInversePrimaryLight = Color(0xFF5EDBC7)
val NitrosonicScrim = Color(0xFF000000)

val NitrosonicBackgroundDark = Color(0xFF0E1413)
val NitrosonicOnBackgroundDark = Color(0xFFDEE4E1)
val NitrosonicSurfaceDark = Color(0xFF0E1413)
val NitrosonicOnSurfaceDark = Color(0xFFDEE4E1)
/**
 * The same `#3F4946` as [NitrosonicOutlineVariantDark], and brighter than
 * [NitrosonicSurfaceContainerHighestDark]. An audit called both of those a defect. **Material 3 does
 * exactly the same thing**, which was measured rather than argued: in material3 1.4.0's own
 * `ColorDarkTokens`, `SurfaceVariant` and `OutlineVariant` are both assigned
 * `PaletteTokens.NeutralVariant30` — literally one token — while `SurfaceContainerHighest` is
 * `Neutral22`, darker. This scheme reproduces the baseline's relationship, and departing from it
 * would put one role off Material's neutral ramp to fix an appearance nothing in this app draws.
 *
 * Nothing in this app draws it, and that is the other half. The harm the audit named was the
 * artwork placeholder — "in dark a missing cover is the brightest thing on screen" — and
 * `CoverArt.kt` has used [NitrosonicSurfaceContainerHighestDark] since `4d20aff`. The three book
 * screens' progress tracks were the last explicit callers and are now `outlineVariant`, for the
 * contrast reason `PlayerScreen`'s seek bar records. What is left is the slot itself, which
 * `ColorScheme` requires and Material components consult by default.
 */
val NitrosonicSurfaceVariantDark = Color(0xFF3F4946)
val NitrosonicOnSurfaceVariantDark = Color(0xFFBEC9C4)
val NitrosonicOutlineDark = Color(0xFF89938F)

/**
 * The quietest rule, and also the seek bar's and `ProgressRule`'s unplayed track.
 *
 * **It is 2.00:1 against `NitrosonicSurfaceDark`, and that is left as it is deliberately.** An audit
 * called the 3dp track near-invisible in dark, which is true; the fix is not, because a track has
 * two contrast obligations at once and they pull against each other. It must be visible against
 * the background *and* the played fill drawn over it must be visible against it. Measured across
 * the neutral ramp, against the three surfaces a track is actually drawn on (`surface`,
 * `surfaceContainer`, `surfaceContainerLow`) and both fills (`primary`, `tertiary`):
 *
 * | candidate | vs surface | vs surfaceContainer | vs primary | worst |
 * |-----------|-----------|---------------------|-----------|-------|
 * | `#3F4946` (this)  | 2.00 | 1.79 | 5.52 | 1.79 |
 * | `#5B6561`         | 3.08 | 2.71 | 3.57 | 2.71 |
 * | **`#646E6A`**     | 3.53 | 3.10 | 3.12 | **3.10** |
 * | `#6D7773`         | 4.02 | 3.54 | 2.74 | 2.74 |
 *
 * So exactly one value on the ramp clears 3:1 everywhere, with 0.10 to spare.
 *
 * **The light half cannot be fixed at all, and that is what settles it.** Light `surface`
 * (`#FBF9F5`) to light `primary` (`#00695E`) is only **6.28:1** end to end. A track sits between
 * them, and the two ratios multiply to roughly that total, so both reaching 3:1 needs **9:1** of
 * range. Brute-forced over all 256 greys, the best achievable worst-case in light is 3.18:1 — and
 * only at `#000000`, which is a bold rule, not a hairline. There is no light value that is both
 * compliant and a hairline.
 *
 * Taking `#646E6A` in dark alone would therefore buy a compliant dark track at the cost of a
 * divider that is 3.53:1 in dark and 1.61:1 in light — the same role reading as a crisp grid in
 * one theme and a whisper in the other. Material's own `outlineVariant` is ~1.6:1 for this reason.
 *
 * The real fix is a track role of its own, separate from the divider role, which is a colour
 * outside `ColorScheme` and the theme machinery to carry it. Worth doing; not worth doing
 * halfway. **Do not "fix" this by nudging one theme.**
 */
val NitrosonicOutlineVariantDark = Color(0xFF3F4946)

val NitrosonicSurfaceContainerLowestDark = Color(0xFF090F0E)
val NitrosonicSurfaceContainerLowDark = Color(0xFF161D1B)
val NitrosonicSurfaceContainerDark = Color(0xFF1A2120)
val NitrosonicSurfaceContainerHighDark = Color(0xFF252B2A)
val NitrosonicSurfaceContainerHighestDark = Color(0xFF303635)

val NitrosonicInverseSurfaceDark = Color(0xFFDEE4E1)
val NitrosonicInverseOnSurfaceDark = Color(0xFF2B3230)
val NitrosonicInversePrimaryDark = Color(0xFF00695E)
