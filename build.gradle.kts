import java.io.File
import java.math.BigDecimal
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.FileCollection
import org.gradle.api.logging.Logger
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.w3c.dom.Element

// The root project has no `check` task of its own without this, and the `build-logic` tests wired
// in at the bottom of this file need one to hang from -- every other `check` in this build belongs
// to a subproject, and `build-logic` is not one. `base` and nothing more: no module applies its
// plugins here (see below), and this adds `check`/`assemble`/`build`/`clean` lifecycle tasks only.
plugins {
  base
}

// Every module applies its plugins through a build-logic convention plugin (`nitrosonic.*`, defined
// in build-logic/convention), which applies the underlying AGP/Kotlin/KSP/Hilt plugins itself
// with an explicit, catalogue-pinned version — so nothing needs declaring here beyond the two
// pieces of cross-module *policy* below (as opposed to *mechanism*, which lives in build-logic):
// the coverage floor table, and the one project-specific test task `:core:network` needs for a
// real Navidrome container.

// Kept in sync with `Testing.kt`'s identical constant by hand, not by import: `build-logic` is
// included only via `pluginManagement.includeBuild` (see settings.gradle.kts), which exposes its
// *plugins* (by id) to every project but not its Kotlin source, so this root script genuinely
// cannot `import` a constant declared inside it. Searching the repo for
// `LIVE_NAVIDROME_TEST_TASK_NAME` finds both declarations; searching for the bare string
// `"liveNavidromeTest"` would not have found `Testing.kt`'s `if (name != "liveNavidromeTest")`
// carve-out before this constant existed, which is exactly the drift risk a rename on either side
// used to carry silently. Not left as a hand-sync convention alone: `ConventionTest`'s
// `the live-Navidrome test task name is not hand-synced into drift` reads both declarations and
// fails the build the moment they diverge, the same way this project checks everything else that
// cannot be enforced by the type system directly.
val LIVE_NAVIDROME_TEST_TASK_NAME = "liveNavidromeTest"

/**
 * One coverage floor: [counter] ("BRANCH" or "LINE") must reach [minimum] as a `COVEREDRATIO`, at
 * the granularity [element] names, restricted to [includes]/[excludes] class-name patterns when
 * given non-empty — see [coverageFloors]'s own doc for why a single module can carry more than one
 * of these, and the three JaCoCo/Gradle gotchas this class's own properties exist to route around:
 *
 * 1. **`includes`/`excludes` on an [element] `"BUNDLE"` rule silently do nothing.** Measured
 *    empirically (see task-7-report.md for the exact commands): a `"BUNDLE"` rule with
 *    `excludes = listOf("io.github.helios57.nitrosonic.setup.SetupScreenKt")` still evaluated the module's *entire*,
 *    unfiltered class set — it reported the same ratio, and passed at the same floors, as an
 *    identical rule with no `excludes` at all, all the way up to a minimum of `1.00`. Every rule
 *    below that needs to scope to specific classes uses `element = "CLASS"` instead, confirmed to
 *    filter correctly — the trade-off is that a `"CLASS"`-element rule evaluates [minimum]
 *    separately against *each* matched class (every one must individually clear it), not as one
 *    blended aggregate across all of them.
 * 2. **An `includes`/`excludes` property that is assigned an empty list is not the same as one
 *    left unset.** Explicitly assigning `emptyList()` — which is what a naive
 *    `includes = floor.includes` does when `floor.includes` is itself empty — is read as "match
 *    zero classes" (a vacuous, always-passing rule), not "no restriction". The registration code
 *    below only assigns `includes`/`excludes` when the corresponding list is non-empty, leaving
 *    the property at its own real default otherwise.
 * 3. **A literal `$` in a class-name pattern never matches anything** (e.g.
 *    `"io.github.helios57.nitrosonic.setup.SetupViewModel$1"`, the exact binary name of a compiled nested/lambda
 *    class) — every rule below that needs one uses a `*` wildcard across that position instead
 *    (`"io.github.helios57.nitrosonic.setup.SetupViewModel*1"`), which does match. Not a regex-anchoring problem —
 *    JaCoCo's `WildcardMatcher` quotes every literal character before matching, `$` included, so
 *    it is never treated as a regex metacharacter. The real cause is upstream of matching
 *    entirely: `JavaNames.getQualifiedClassName` converts the binary name to its "qualified" form
 *    by replacing *both* `/` and `$` with `.` before a pattern ever sees it, so the class is
 *    presented to the matcher as `SetupViewModel.1` — a string that no longer contains a `$` at
 *    all, which a pattern containing one can therefore never match. The `*` wildcard works because
 *    the `.*` it becomes absorbs that literal `.` in the transformed name; [UngatedClassChecker]'s
 *    own `wildcardToRegex`/qualified-name conversion below replicates both of these exactly.
 */
data class CoverageFloor(
  val counter: String,
  val minimum: BigDecimal,
  val element: String = "BUNDLE",
  val includes: List<String> = emptyList(),
  val excludes: List<String> = emptyList(),
  /**
   * Whether this floor can only be measured with instrumented execution data, i.e. whether it
   * belongs to Tier 2 alone rather than to both tiers — see [isEnforceableWithoutAnEmulator].
   */
  val requiresInstrumentedData: Boolean = false,
)

/**
 * The task that enforces only the floors a plain JVM test run can measure — Tier 1's coverage
 * gate (`.forgejo/workflows/pr.yml`), and part of `check`. Registered below, alongside the
 * `jacocoTestCoverageVerification` task it is a strict subset of.
 */
val JVM_COVERAGE_VERIFICATION_TASK_NAME = "jacocoJvmCoverageVerification"

/**
 * The task that enforces the *whole* table, against merged JVM + instrumented execution data —
 * Tier 2's coverage gate (`.forgejo/workflows/e2e.yml`). Registered by the `java`/`kotlin.jvm` +
 * `jacoco` plugin combination for JVM modules and by `Jacoco.kt` for Android ones; named here
 * only so the two tasks' relationship is expressed rather than spelled out twice.
 */
val FULL_COVERAGE_VERIFICATION_TASK_NAME = "jacocoTestCoverageVerification"

/** The report the full gate's notice reads, registered by the same plugins as the gate itself. */
val FULL_COVERAGE_REPORT_TASK_NAME = "jacocoTestReport"

/**
 * The two reporting tasks, one per gate. Everything either gate says about itself is said from
 * here rather than from the gate's own `doLast`, which Gradle's `onlyIf` can and did suppress —
 * see [CoverageGateNotice].
 */
val FULL_COVERAGE_NOTICE_TASK_NAME = "${FULL_COVERAGE_VERIFICATION_TASK_NAME}Notice"
val JVM_COVERAGE_NOTICE_TASK_NAME = "${JVM_COVERAGE_VERIFICATION_TASK_NAME}Notice"

/**
 * [executionData] with the instrumented half removed — the input that makes Tier 1's report and
 * gate provably independent of any emulator run.
 *
 * `.ec` is what AGP's on-device agent writes and what `Jacoco.kt`'s glob collects; the JVM agent
 * writes `.exec` (verified on disk: `build/jacoco/testDebugUnitTest.exec` and
 * `build/outputs/code_coverage/.../coverage.ec`). Filtering on the format's own extension rather
 * than on a directory name means this and `Jacoco.kt` share no literal that could drift apart.
 */
fun jvmOnly(executionData: FileCollection): FileCollection =
  executionData.filter { file -> !file.name.endsWith(".ec") }

/**
 * Whether [floor] can be enforced without an emulator, i.e. whether it belongs to Tier 1's
 * [JVM_COVERAGE_VERIFICATION_TASK_NAME] as well as to the full gate.
 *
 * **Declared per entry, not derived from the counter.** It used to read
 * `floor.counter == "BRANCH"`, on the reasoning that a LINE floor existed in this table only over
 * `@Composable` code and `@Composable` code only executes inside a real composition. That was true
 * of every entry at the time and stopped being true the moment `:core:model` got a LINE floor over
 * `SubsonicCredentials` — a plain JVM class with no Compose anywhere near it, whose floor the fast
 * tier can and should enforce. The proxy would have quietly moved a security control's floor into
 * the 45-minute tier and told the reader it "needs an emulator", which is simply false. A property
 * of the entry belongs on the entry.
 *
 * Every `true` below is a measurement, not a judgement: deleting the instrumented `.ec` and
 * running the whole build fails exactly those floors and passes every other entry in the table.
 *
 * Getting a value wrong still fails in the safe direction. A floor left at `false` that turns out
 * to need instrumented data fails Tier 1 loudly rather than passing quietly; one set to `true`
 * that did not need it is still enforced, just by Tier 2 alone.
 */
fun isEnforceableWithoutAnEmulator(floor: CoverageFloor): Boolean = !floor.requiresInstrumentedData

/**
 * Coverage floors, keyed by project path. Enforced by two tasks, one a strict subset of the other:
 * `jacocoTestCoverageVerification` evaluates **every** entry against merged JVM + instrumented
 * execution data (Tier 2 — the "Coverage gate" step in `.forgejo/workflows/e2e.yml`), and
 * [JVM_COVERAGE_VERIFICATION_TASK_NAME] evaluates only the entries
 * [isEnforceableWithoutAnEmulator] selects, against JVM execution data alone (Tier 1 — the
 * "Coverage gate (JVM floors)" step in `.forgejo/workflows/pr.yml`, and `check`). See `Jacoco.kt`
 * in build-logic for the mechanism this table supplies the numbers for: which
 * classes/execution-data a module's task reads is decided there; whether a given module has a
 * floor at all, and what it is, is decided here, once, rather than once per module.
 *
 * Every number below is **measured** from a real `jacocoTestReport` run
 * (`./gradlew jacocoTestReport` per module — see task-7-report.md for the exact transcript and
 * the round of code review that produced the BRANCH/LINE split below), rounded down a little from
 * the exact figure so a routine, no-behaviour-change refactor does not flip the gate red on
 * noise — never an invented round number, and never a number the check mathematically cannot fail
 * at. (This project has shipped exactly that second defect once already: a Java-era coverage
 * table carried an entry of `0.00` — `ratio < floor` can never be true when `floor` is `0.00`,
 * since a ratio can never be negative, so that "floor" could never fail regardless of how
 * coverage actually moved.)
 *
 * That same family of defect has one further shape, which choosing the *number* cannot prevent
 * because it is a property of what a floor matches rather than of its minimum: a floor whose
 * entire matched class set carries zero counters of that floor's own kind passes at every minimum,
 * silently, because the resulting `0/0` COVEREDRATIO is `NaN` and JaCoCo returns "no violation"
 * for `NaN` outright. Nothing in this table can rule that out in advance, so it is detected after
 * the fact instead, on every verification run, by [UngatedClassChecker.warnVacuousFloors] below —
 * see that function's own doc for the decompiled evidence. It is also why the deliberate
 * zero-branch riders on two of the `:feature:setup` entries below stay safe: they ride *alongside*
 * classes that do have branches, so the floors carrying them still gate something real.
 *
 * **Why some modules get more than one entry, at different counters.** BRANCH coverage measures
 * the wrong thing for `@Composable` code: the Compose compiler inserts real, JaCoCo-visible
 * branches into every composable's own body (`$changed`/`$dirty` recomposition-skip checks,
 * `getDefaultsInvalid()` guards, per-call-site skip logic) that only execute when something
 * actually *composes* the function — a real UI, not a plain JVM unit test, can do that. A round
 * of code review on this task decompiled the two Compose-bearing modules directly rather than
 * reasoning about them: `:core:designsystem`'s `NitrosonicTheme` composable body contains **zero**
 * author-written conditionals (every one of its missing branches is Compose codegen); of
 * `:feature:setup`'s `SetupScreenKt` branches, roughly 5-6 correspond to author-written
 * conditionals (`isConnecting`, the `when (uiState)` cascade) and the rest are the same synthetic
 * codegen. `generatedCodeExcludes` (`Jacoco.kt`) cannot fix this: it filters at class/file
 * granularity, and these synthetic branches are woven *inside the same method body* as the
 * developer's own `if`/`when` — JaCoCo has no Compose-aware filter to separate them.
 *
 * So: **non-UI code keeps the original BRANCH rule** (that is where logic lives, and it is
 * genuinely JVM-testable), and **files containing `@Composable` declarations get a LINE rule
 * instead** — "did this UI code actually run" is a question a real composition (an emulator
 * journey, Task 8) can actually answer; branch coverage there would just be measuring the Compose
 * compiler, not this project's own work. Where a module has *both* kinds of code, it gets more
 * than one entry — never one blended rule that would hide a UI-only regression behind a
 * healthy-looking ViewModel average, or vice versa.
 *
 * - **`:core:network`, `:core:testing`** — no `@Composable` code at all (neither module even
 *   applies the Compose convention plugin), and nothing within them that needs separating: a
 *   single `"BUNDLE"`-element BRANCH rule each (an aggregate across the whole module), measuring
 *   100% today (**56/56** and **28/28** real branches) against the full 0.90 target.
 *
 *   `:core:testing` was 6/6 until Plan 3 Task 7 added `PcmAnalysis`, the pure-JVM analyser the
 *   gapless measurement is read through, which is 22 of those 28. A BUNDLE aggregate is the shape
 *   `:core:model`'s entry below warns about, so the question was asked here rather than assumed,
 *   and answered by deletion in both directions: with `PcmAnalysisTest` deleted this floor fails
 *   at **6/28 = 0.21**, and with `OpenApiFixtureValidatorTest` deleted it fails at
 *   **22/28 = 0.78**. Neither class can hide behind the other's coverage, which is the only
 *   property that made the aggregate honest here in the first place; a third class arriving is
 *   what would change that answer. (Raising this floor above its measured 1.00 is not a way to
 *   watch it fire, incidentally: JaCoCo rejects a minimum outside 0.0..1.0 as a configuration
 *   error — *"given minimum ratio is 1.01, but must be between 0.0 and 1.0"* — which fails the
 *   build without ever reading a ratio. Deleting the tests is what actually exercises the gate.)
 *
 *   `:core:network`'s
 *   branch population went 30 → 56 in Plan 2 Task 3, and the floor is not decorative there: with
 *   the six browse commands added but before the three `OK_WITH_NO_PAYLOAD` tests that reach
 *   their absent-container branches, the same module measured **46/56 = 0.8214** and this floor
 *   failed. That failure is what produced those three tests, which are also the only coverage of
 *   the asymmetric mapping rule (`albumList2`/`searchResult3`/`randomSongs` absent → empty,
 *   `album`/`scanStatus` absent → `SubsonicMalformedResponseException`).
 *
 * - **`:core:model`** — no `@Composable` code either, but **no longer one `"BUNDLE"` rule**. The
 *   final whole-branch review showed why that shape was wrong here: a BUNDLE aggregate over this
 *   module measured exactly one of its five classes, because all 10 branches live in
 *   `ServerCapabilities` and the other four classes contributed nothing to the ratio — deleting
 *   `SubsonicCredentials`'s password-redaction test left both gates green. It is now `"CLASS"`-
 *   element rules, so each gated class must clear its floor individually and a new class shows up
 *   as ungated instead of being silently absorbed. Both properties were verified by deletion and
 *   by adding a class.
 *
 *   Across all three modules, every gap Task 7 found was closable from the JVM alone, so it was
 *   closed rather than excused: see `ServerCapabilitiesTest`, `SubsonicClientTest`'s
 *   non-compliant-response and no-trailing-slash-baseUrl tests, and
 *   `OpenApiFixtureValidatorTest`'s `readSpec`/blank-path tests.
 *
 * - **`:feature:setup`** — three `"CLASS"`-element rules: two BRANCH, one LINE over
 *   `SetupScreenKt`, this module's one Composable file (described at the end of this entry). Task
 *   8 replaced `SetupViewModel`'s defaulted-lambda constructor seam (`@JvmOverloads`, no DI graph
 *   to inject from) with ordinary Hilt constructor injection — a secondary `@Inject` constructor
 *   builds two anonymous `SetupCredentialSink`/`SetupLibrarySink` objects from the now-injected
 *   `CredentialStore`/`LibraryRepository` — and gained real logic along with it: the tagging
 *   predicate, the continue guard, the widened catch cascade. The two prior *floors* this replaced
 *   — `SetupViewModel*1`/`SetupViewModel*2` at 0.55, originally matching the compiled *default*-
 *   lambda classes — were deleted. **Correction, found on re-review:** the deletion is still
 *   right, but an earlier version of this comment justified it as "those patterns now match no
 *   compiled class, a `0/0` → `NaN` → 'no violation' rule" — checked and found false. Both
 *   patterns still match real classes: `SetupViewModel*1` matches the new `.connect.1`/
 *   `.setRole.1`/`.continueToLibrary.1`/`.tagging.1` coroutine-body classes, and `*2` still
 *   matches `.2` (the `SetupCredentialSink` anonymous object). The actual reason the deletion is
 *   correct: every class either old pattern matches is *also* matched by the new
 *   `SetupViewModel*` wildcard folded into the 0.90 rule directly below — a strict superset (it
 *   additionally matches `.3`, the `SetupLibrarySink` anonymous object, which neither old pattern
 *   did) — at a *stricter* minimum (0.90 vs 0.55). Keeping the old 0.55 floor alongside the new
 *   0.90 one would have added no protection at all, only a lower, confusing ceiling.
 *
 *   `SetupViewModel` measures **12/12** BRANCH today: `connect`'s `InvalidUrl` check and its
 *   catch cascade (`SubsonicErrorException` / `SubsonicHttpException` /
 *   `CancellationException`-rethrow / generic `Exception`), `tagging`'s `isNotEmpty() &&
 *   none { UNASSIGNED }` conjunction, `setRole`'s `serverInfo?.let` null guard, and
 *   `continueToLibrary`'s own `isNotEmpty() && none { UNASSIGNED }` guard (added in review round
 *   1 -- N-2 found `continueToLibrary` relying on `none` alone, vacuously true over an empty
 *   list, closed by `continuing with no libraries at all does nothing`). Two of those branches
 *   measured **0%** the moment their own
 *   tests did not exist — found by reading the XML report directly, not by inspection —
 *   and were closed by name: `a cancelled connection is never reported as a failure` (the
 *   `CancellationException` rethrow; without it, a broad `catch (e: Exception)` below would
 *   swallow cancellation as `Unreachable`) and `setting a role before any connection has
 *   succeeded stores it but touches no screen state` (`serverInfo`'s null path; a `serverInfo!!`
 *   mutant crashes this test). `SetupViewModel*` rides along in the same rule, matching six
 *   compiled nested classes the new seam and each `viewModelScope.launch` body produce — the two
 *   `@Inject`-constructor anonymous sink objects (`SetupViewModel$2`/`$3`, 2/2 and 4/4 LINE, no
 *   branches of their own) and four per-method coroutine bodies (`$connect$1` 17/17 LINE;
 *   `$setRole$1` 2/2 BRANCH; `$continueToLibrary$1` 8/8 BRANCH; `$tagging$1`, no counters at all)
 *   — the same zero-branch-rider pattern `SetupUiState*` already uses below: harmless (`NaN` → no
 *   violation for the branch-less ones) and it is what keeps `warnUngatedClasses` quiet about
 *   them. `SetupFailureReasonKt` (**9/10 = 0.9000** as re-measured 2026-09-05, floor 0.85):
 *   `toMessage`'s `when`-cascade, `SetupFailureReasonTest` covers all **four** members -- the
 *   fourth, `CleartextForbidden`, arrived when setup stopped misdiagnosing a platform-blocked
 *   cleartext request as an unreachable server -- plus both sides of `Rejected`'s `detail`
 *   null/non-null branch; the one branch still missing is an artifact of how a `when` with no
 *   `else` over a sealed interface compiles, not an uncovered case. The floor stays at 0.85 on
 *   purpose: the ratio is (2N+1)/(2N+2) in the member count, so 0.90 would encode "exactly four
 *   members" -- see the floor's own comment.
 *
 *   And a rule of a different counter, added by Task 7 and re-measured here: `SetupScreenKt` LINE
 *   (**81/83 = 0.9759**, floor 0.90). From the JVM alone this class measures 0/54 — `0.00` is
 *   exactly the unfireable floor this project must not ship again — and only
 *   `FirstRunJourneyTest`, composing the real screen on an emulator down every terminal state
 *   (a successful connect, a rejection, every library tagged and `Continue` reaching `Ready`),
 *   makes a real floor possible. The `Ready` branch is why that last state matters: JaCoCo had
 *   reported its `Text("Setup complete")` line as "covered" from the first three journeys alone,
 *   because Kotlin compiles an exhaustive sealed `when` as an `instanceof` chain — the `Ready`
 *   check's own dispatch instructions run on *every* composition regardless of the actual state,
 *   so the line lit up green while the branch behind it, and the text it renders, had never once
 *   executed. `completingEveryTagReachesReadyAndShowsSetupComplete` closes that specifically. The
 *   2 lines still missing both belong to the `private` `SetupScreen` overload: its declaration
 *   line and the closing brace of its `when (uiState)` block — the same two Task 7 could not
 *   attribute further than "not an uninvoked `SetupScreen$default` bridge; this class carries none
 *   at all". `SetupScreenKt*` rides along, matching the `LaunchedEffect(uiState) { ... }` body
 *   Task 8 added (`SetupScreenKt$SetupScreen$1$1`, 3/3 LINE). Both classes' BRANCH counters (81/49
 *   and 3/1 respectively) are deliberately left ungated, per the ruling above.
 *
 * - **`:core:designsystem`** — one `"CLASS"`-element LINE rule at the full `0.90`, covering all
 *   three of this module's classes, each measuring **1.0000** (`ThemeKt` 23/23, `ColorKt` 12/12,
 *   `TypeKt` 13/13). Task 7 could only gate `ThemeKt`, at `0.63` against a measured 0.652, because
 *   from the JVM alone nothing ever *composed* `NitrosonicTheme` — the covered lines were only
 *   `LightColorScheme`/`DarkColorScheme`'s initializers running as a side effect of `ThemeTest`
 *   loading the class — and `TypeKt`/`ColorKt` sat at 0/13 and 12/12 with no rule at all. Task 8's
 *   emulator journey composes `NitrosonicTheme` for real (`MainActivity` wraps the whole app in it),
 *   which is what closes all three. Still no BRANCH entry: the module's 30 measured branches are
 *   30 - 2 = 28 Compose codegen inside `NitrosonicTheme`'s own body plus `colorSchemeFor`'s own 2
 *   (100% covered from `ThemeTest`), and there is no class-granular way to gate the latter alone
 *   — that would need JaCoCo's METHOD-element scoping, materially riskier machinery for a slice
 *   already fully covered.
 *
 * - **`:feature:library`** (Plan 2 Task 9, floors 2 and 3 added in its review round 1) — three
 *   `"CLASS"`-element BRANCH rules:
 *
 *   1. `1.00` over `LibraryUiStateKt` (`libraryContent`, measured **18/18**), with the zero-branch
 *      `LibraryUiState` sealed interface riding along, per the same reasoning `SetupUiState` rides
 *      along in `:feature:setup`'s own rule above.
 *   2. `1.00` over `LibraryViewModel` and `AlbumViewModel` **by exact name** (measured 4/4 and
 *      2/2), with `AlbumViewModel`'s zero-branch nested `Fetch` types riding along.
 *   3. `0.75` over `CoverArtCacheKeyKt` (measured **3/4** — see below for the missing fourth).
 *
 *   Rules 2 and 3 were deferred to Task 10 when this module shipped, on two arguments the review
 *   (N-7) showed were choices rather than constraints, and the corrections are worth keeping:
 *
 *   - *"`coverArtCacheKey` and `CoverArtImage` compile into one file-class, so a CLASS rule cannot
 *     separate them."* True, and irrelevant: **which declarations share a file is the author's
 *     choice**, and splitting pure state out of a Compose file is already this codebase's own
 *     convention (`LibraryUiState.kt` vs `LibraryScreen.kt`, `SetupUiState.kt` vs
 *     `SetupScreen.kt`). `coverArtCacheKey` moved to `CoverArtCacheKey.kt` and now measures
 *     `CoverArtCacheKeyKt` 3/4 BRANCH, 1/1 LINE on its own. The fourth branch is Kotlin's
 *     unreachable non-null path of `sizePx?.toString() ?: "full"`, so `0.75` — not `0.90` — is the
 *     honest ceiling, the same shape and the same reason as `SetupFailureReasonKt`'s `0.85` above.
 *     Proved able to fail, not merely to pass: raising this entry to `1.00` produces
 *     `Rule violated for class io.github.helios57.nitrosonic.library.CoverArtCacheKeyKt: branches covered ratio is
 *     0.75, but expected minimum is 1.00 -> BUILD FAILED`.
 *   - *"`LibraryViewModel` cannot be gated: `LibraryViewModel$shuffle$1` measures 6/12."* True of a
 *     **wildcard**, which is what was tried; it is not true of an exact-name include, and this
 *     table already uses exact names beside wildcards (`"io.github.helios57.nitrosonic.setup.SetupViewModel"` *and*
 *     `"io.github.helios57.nitrosonic.setup.SetupViewModel*"`). `LibraryViewModel` itself is 4/4 from this module's
 *     own JVM tests, and an exact-name rule gates the outer class while leaving the under-covered
 *     nested ones to keep warning. `AlbumViewModel` was genuinely 1/2 when the review ran — its
 *     double-load guard was executed by no test (N-3a) — and is 2/2 now that it is.
 *
 *   **Still deferred to Task 10, and now genuinely so:** `CoverArtKt` (the `@Composable
 *   CoverArtImage` alone, 0/52 BRANCH, 0/23 LINE), `LibraryScreenKt` (0/158, 0/62) and
 *   `AlbumScreenKt` (0/58, 0/24) — none can be composed from a JVM test — plus both ViewModels'
 *   nested lambda classes, which no floor a wildcard could hold reaches today
 *   (`LibraryViewModel$shuffle$1` 6/12, and the `@Inject` constructor's real-repository
 *   `LibrarySource`/`AlbumSource` adapters, `LibraryViewModel$1` and `AlbumViewModel$1`, reachable
 *   only through Hilt's DI graph at 0/8 and 0/4 LINE). All of them are named, by measured ratio,
 *   in `warnUngatedClasses`'s output on every run.
 *
 * - **`:app`** — one `"BUNDLE"`-element LINE rule at `0.90` (measured **61/63 = 0.9683**, up from
 *   20/21 = 0.9524 before Task 10 added the Tier 2 journeys), the one
 *   aggregate rule in this table, and the one place where that is the right shape rather than a
 *   compromise — with one cost, stated here rather than only in a report: `matchesFloor` below
 *   returns `true` unconditionally for a `"BUNDLE"`-element floor, so **no class in `:app` can
 *   ever be reported by `warnUngatedClasses`**. That is acceptable only while every class here is
 *   the same kind of wiring; the moment `:app` grows code with logic of its own, this entry has to
 *   become `"CLASS"`-element rules (and take on the synthetic-class exclusion that motivated
 *   `"BUNDLE"` in the first place). Task 7 deliberately left this module with no entry at all:
 *   from the JVM alone it
 *   measured 1/21 lines (only `NitrosonicApplication`'s own body, via `NitrosonicApplicationTest`), and
 *   both available numbers were dishonest — `0.00` is the unfireable floor this project has
 *   already shipped once, and anything above it would have failed a module with nothing wrong with
 *   it. Task 8's journey supplies the real data: `MainActivity` 5/5, `NitrosonicAppKt` 10/10,
 *   `SetupRoute` 2/2, `NitrosonicApplication` 1/1.
 *
 *   `"BUNDLE"`, not `"CLASS"`, for one specific reason. Every class in this module is the same
 *   *kind* of code — Compose/DI wiring, LINE-measured — so an aggregate here cannot hide a
 *   regression of a different kind behind a healthy average, which is the only thing the
 *   CLASS-element rules elsewhere in this table exist to prevent. What a `"CLASS"` rule at 0.90
 *   *would* do is fail on `NitrosonicAppKt$NitrosonicApp$$inlined$entryProvider$default$1` — a
 *   compiler-inlined synthetic holding one line, measuring 0/1, that no test can reach and no
 *   author-written code corresponds to. Excluding it by pattern is possible but leaves a
 *   permanent, unfixable ungated-class warning on every run (see [UngatedClassChecker]'s own doc
 *   on why a warning nobody can act on is worse than none). The BUNDLE rule covers it, still
 *   fails on anything real: dropping `MainActivity` alone takes the module to 15/21 = 0.714.
 *
 *   No BRANCH entry for `:app`, and that absence is the ruling above, not an oversight: its 18
 *   measured branches are entirely `NitrosonicAppKt`'s Compose codegen (`MainActivity`,
 *   `NitrosonicApplication` and `SetupRoute` contain no `if`/`when`/`?:`/`&&`/`||` of their own at
 *   all), so a BRANCH floor here would measure the Compose compiler.
 */
val coverageFloors: Map<String, List<CoverageFloor>> = mapOf(
  // Two `"CLASS"`-element rules, not one `"BUNDLE"` rule, and the difference is the whole point --
  // see this table's own doc above for what the BUNDLE form was hiding here.
  ":core:model" to listOf(
    // What a thumb does to the rating, the playlist and the shuffle: 35/35 on the JVM tier, 2026-12-22.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.model.PromotedPlaylist",
        "io.github.helios57.nitrosonic.model.ShufflePlan",
        "io.github.helios57.nitrosonic.model.SongRating",
        "io.github.helios57.nitrosonic.model.SongRating.Companion",
      ),
    ),
    // Two classes with branches of their own, each individually held to the floor (a
    // `"CLASS"`-element rule evaluates `minimum` per matched class, never as a blend):
    //
    //   `ServerCapabilities`  10/10 -- `supports`'s two null-safe chains, covered by
    //                         `ServerCapabilitiesTest`.
    //   `SearchResults`        6/6 -- `isEmpty`'s three-way `&&`, added by Plan 2 Task 3 and
    //                         covered by `SearchResultsTest`, which exercises each of the three
    //                         lists as the sole non-empty one. Measured 0/6 the moment the class
    //                         landed: `:core:network`'s `BrowseEndpointsTest` does assert
    //                         `isEmpty` on a real all-empty `search3` response, but that is a
    //                         different module's execution data and contributes nothing here --
    //                         the same trap `SubsonicCredentials` fell into below.
    //
    //   `StreamFormat`         Plan 3 Task 1. Two hand-written branches, both of them decisions
    //                         this project argues about in prose: `forSuffix`'s membership test
    //                         (the "never Opus" rule, which `format=raw` makes impossible to
    //                         enforce by omission) and `Mp3`'s `require` on the bitrate range.
    //                         Listed here as a gated class, not as a ride-along, and matched by
    //                         both an exact name and a `*` pattern because the branches live in
    //                         the nested `Companion` and `Mp3` classes rather than in the
    //                         interface itself.
    //
    //   `BrowseId`            Plan 5 Task 1, and the same shape as `StreamFormat` for the same
    //                         reason: the interface itself compiles to **no counters at all**
    //                         (measured -- neither BRANCH nor LINE appears for
    //                         `io/github/helios57/nitrosonic/model/browse/BrowseId` in the report), and every branch
    //                         lives in nested classes the `*` pattern is what reaches. Measured
    //                         today: `BrowseId$Companion` **70/70** (all of `decode` -- the empty
    //                         check, the prefix check, `hasPayload`, the thirteen-arm `when` over
    //                         the kind, and `canonicalInt`'s two), `BrowseId$Track` **8/8** (its
    //                         two `require`s -- empty, and the `nitrosonic/` collision the bare-leaf
    //                         encoding buys) and `BrowseId$Book`/`$Album`/`$Artist`/`$Playlist` **4/4** each
    //                         (one `require` apiece). Those last four are the reason
    //                         `BrowseIdTest` asserts an empty id is refused for *every*
    //                         payload-carrying member rather than for `Track` alone: without
    //                         those four assertions each of those classes measures 2/4 = 0.50
    //                         and this floor fails, which is a CLASS-element rule doing exactly
    //                         what a BUNDLE aggregate over this module would have hidden.
    //
    //   `BrowseTree`            Plan 5 Task 2, and the first class in this module with a real
    //                         amount of hand-written logic in it. Measured **49/49** BRANCH,
    //                         130/130 LINE: the surface `when` in `root` (the four-tab limit, the
    //                         watch's missing Artists tab, the phone-only Libraries tab),
    //                         `continueNodes`'s `hasStarted && !isFinished` filter, `bookNode`'s
    //                         `fileCount > 1`, `completionOf`'s three-arm cascade,
    //                         `bookSubtitle`'s `hasStarted && !isFinished`, the three
    //                         `?.takeIf(String::isNotBlank) ?: UNKNOWN_ARTIST` chains and
    //                         `libraryChildren`'s `role == MUSIC` guard -- spec section 1's rule,
    //                         expressed as the absence of a shuffle row. `BrowseTree*` is not
    //                         decoration: Kotlin compiles each `compareBy`/`thenBy`/`sortedBy`
    //                         into its own synthetic class, and two of them
    //                         (`$continueNodes$$inlined$thenBy$1`, `$bookNodes$$inlined$thenBy$1`)
    //                         carry **2/2 BRANCH of their own** -- the tie-breaks that keep a car
    //                         list from reordering itself between two identical requests.
    //
    //   `BrowseText`           Plan 5 Task 2. **9/9**: `remainingLabel`'s four bands and
    //                         `albumCountLabel`'s three arms, each asserted at both sides of its
    //                         boundary. Its opening `max(0L, remainingMs)` was deleted rather
    //                         than covered -- measured unfalsifiable, no input including
    //                         `Long.MIN_VALUE` changed its answer, because the first band's test
    //                         is `<`.
    //
    //   `BookSummary`          Plan 5 Task 2 (see its own KDoc: Plan 4 Task 4 owns the type and
    //                         had not landed anywhere in the repository). **4/4**:
    //                         `progressFraction`'s `durationMs <= 0` divide-by-zero guard and its
    //                         `coerceIn`. Gated by exact name rather than as a ride-along because
    //                         it is the one `data class` in this module with arithmetic in it.
    //
    // Everything else in the list rides along, the same way `SetupUiState` rides along in
    // `:feature:setup`'s rule: they carry zero branches, so they cannot move any ratio (a
    // CLASS-element rule over a zero-counter class yields NaN, and JaCoCo reports no violation
    // for NaN), and including them is what keeps `warnUngatedClasses` from flagging them on every
    // run. That is honest for these specifically because they contain **no author-written
    // executable code at all** -- read them: `ServerInfo`, `MusicLibrary`, `Album`,
    // `AlbumWithSongs`, `Artist`, `Song`, `ScanStatus` and `ShuffleResult` are `data class`
    // declarations with no body, and `LibraryRole`/`AlbumListType` are `enum class` declarations
    // whose only members are constructor properties, so every line JaCoCo counts in them is
    // compiler-generated `equals`/`hashCode`/`toString`/`copy`/`values` plumbing. Gating that
    // would be gating the Kotlin compiler, the same argument this table already makes about
    // Compose's synthetic branches. If any of them grows a body, it needs a rule of its own --
    // which is exactly what happened to `SearchResults`, and why it is listed above rather than
    // here.
    //
    // Plan 5 Task 2 adds five more of exactly that shape, all measured with **no BRANCH counter
    // at all** and every line of them a declaration: `BrowseNode` and `BrowseCompletion` (`data
    // class`es with no body, 12/12 and 3/3 LINE), and `BrowseMediaType`, `BrowseStyle`,
    // `BrowseCompletionStatus` (`enum class`es whose only members are their constants, 9/9, 1/1,
    // 1/1). `BrowseSurface` joins them despite carrying two constructor properties and a
    // companion `const`: it is `LibraryRole`'s shape exactly (6/6 LINE, no branches), its three
    // `continueLimit`/`browsableStyle` values are asserted as values by `BrowseTreeTest` where
    // that assertion can actually fail, and a LINE floor over an enum's own declaration lines
    // cannot fail while any test in the module touches the enum at all. `BrowseSurface*` rides
    // along for `BrowseSurface$Companion`, which carries no counter of either kind.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.model.ServerCapabilities",
        // Plan 3 Task 12: `ServerCapabilities$Companion`, which holds one `const val` (the
        // `transcodeOffset` extension name) and carries no counter of either kind. It rides along
        // exactly as `BrowseSurface*` does below, so `warnUngatedClasses` has nothing to say about
        // it and it can never move this ratio.
        "io.github.helios57.nitrosonic.model.ServerCapabilities*",
        "io.github.helios57.nitrosonic.model.SearchResults",
        "io.github.helios57.nitrosonic.model.ServerInfo",
        "io.github.helios57.nitrosonic.model.MusicLibrary",
        "io.github.helios57.nitrosonic.model.LibraryRole",
        "io.github.helios57.nitrosonic.model.Album",
        "io.github.helios57.nitrosonic.model.AlbumWithSongs",
        "io.github.helios57.nitrosonic.model.AlbumListType",
        "io.github.helios57.nitrosonic.model.Artist",
        "io.github.helios57.nitrosonic.model.ScanStatus",
        "io.github.helios57.nitrosonic.model.Song",
        "io.github.helios57.nitrosonic.model.ShuffleResult",
        "io.github.helios57.nitrosonic.model.StreamFormat",
        "io.github.helios57.nitrosonic.model.StreamFormat*",
        "io.github.helios57.nitrosonic.model.browse.BrowseId",
        "io.github.helios57.nitrosonic.model.browse.BrowseId*",
        // Plan 4 Task 8. `SleepTimerRequest`/`SleepTimerState` and their four members ride along
        // exactly the way `Album` and `Song` do above: measured with **no BRANCH counter at all**
        // (JaCoCo filters a `data class`'s generated `equals`/`hashCode`/`copy`), and every line
        // they carry is a declaration. Included so `warnUngatedClasses` has nothing to say; gating
        // nothing, and saying so.
        //
        // Their LINE counters are deliberately left ungated, and here that needs stating rather
        // than assuming: this module is pure JVM, its only consumer is `:core:media`'s **device**
        // suite, and a JVM module's own report does not read another module's instrumented
        // execution data -- so these four measure 0 lines here and would fail any LINE rule at any
        // minimum above zero. What actually gates them is `SleepTimerControllerTest`, which asserts
        // on `SleepTimerState.Running`'s three fields and constructs both `SleepTimerRequest` arms.
        "io.github.helios57.nitrosonic.model.SleepTimerRequest",
        "io.github.helios57.nitrosonic.model.SleepTimerRequest*",
        "io.github.helios57.nitrosonic.model.SleepTimerState",
        "io.github.helios57.nitrosonic.model.SleepTimerState*",
        // Plan 6 Task 2. `RememberedRenderer` is a three-field record and `RememberedRenderers` is
        // an interface whose only member with a body is a `const val`; between them they carry
        // zero branch counters, so they ride along here exactly the way `Album` and `Song` do
        // above -- included so `warnUngatedClasses` has nothing to say, never gating anything.
        //
        // Their LINE counters are deliberately left ungated, and that needs saying rather than
        // hiding: `RememberedRenderer` measures 0/4 LINE from this module's own tests, because
        // the only code that constructs one lives in `:core:cast` and `:core:database`, whose
        // execution data is not this module's. That is the exact trap `SubsonicCredentials` fell
        // into below -- but the answer there was a real test for a real security control, and the
        // answer here is that those 4 lines are compiler-generated `equals`/`hashCode`/`copy`
        // plumbing on a class with no body. Gating them would be gating the Kotlin compiler, and
        // writing a `:core:model` test that constructs one just to light them up would be gating
        // it dishonestly. If this record ever grows a member, it needs a rule of its own.
        "io.github.helios57.nitrosonic.model.RememberedRenderer",
        "io.github.helios57.nitrosonic.model.RememberedRenderers",
        "io.github.helios57.nitrosonic.model.RememberedRenderers*",
        "io.github.helios57.nitrosonic.model.BookSummary",
        // `SkipLengths.choiceOrDefault`, **6/6**, is the one thing here that decides something. The
        // three after it are records that ride along.
        //
        // FALSIFIED: `@Disabled` on `SkipLengthsTest`'s `a stored length the player does not offer
        // falls back to the default` -> `SkipLengths.Companion` 0/6 = 0.00.
        "io.github.helios57.nitrosonic.model.SkipLengths",
        "io.github.helios57.nitrosonic.model.SkipLengths*",
        // `PlaylistFolders`: which names make a folder. Held by `PlaylistFoldersTest`.
        "io.github.helios57.nitrosonic.model.PlaylistFolder*",
        "io.github.helios57.nitrosonic.model.PlaylistInFolder",
        "io.github.helios57.nitrosonic.model.PlaylistListing",
        "io.github.helios57.nitrosonic.model.Bookmark",
        "io.github.helios57.nitrosonic.model.ShelfSort",
        "io.github.helios57.nitrosonic.model.StopMark",
        // Plan 4 Task 4. `ResumePoint` is a three-field `data class` with no body -- the
        // ride-along shape this list's own paragraph describes, measured with no BRANCH
        // counter at all -- and its only constructor lives in `:core:database`, so its LINE
        // counter is that module's to gate and is gated there. Named here so
        // `warnUngatedClasses` has nothing to say about it.
        "io.github.helios57.nitrosonic.model.ResumePoint",
        "io.github.helios57.nitrosonic.model.browse.BrowseTree",
        "io.github.helios57.nitrosonic.model.browse.BrowseTree*",
        "io.github.helios57.nitrosonic.model.browse.BrowseText",
        "io.github.helios57.nitrosonic.model.browse.BrowseSurface",
        "io.github.helios57.nitrosonic.model.browse.BrowseSurface*",
        // Plan 5 Task 3. Named in full even though the `BrowseSurface*` rider one line up already
        // matches it (`wildcardToRegex` turns that into `\QBrowseSurface\E.*`, and `BrowseSurfaces`
        // matches) -- because that rider was added in Task 2 to catch `BrowseSurface$Companion`,
        // a class carrying no counters at all, and a floor whose only reason for reaching a class
        // is a glob aimed at something else is one narrowing away from silently letting go. This
        // is the first entry in this list that the rider was gating by accident, and it is the
        // only class in the browse package whose branches are a *decision* rather than a guard.
        //
        // Measured today: `BrowseSurfaces` BRANCH **12/12**, LINE 19/19, and all 12 of those
        // branches are `of`'s (measured per method: `of` BRANCH 12/12 LINE 10/10; the other 9
        // lines are `<clinit>` and the two set getters). Verified fireable by withholding tests
        // rather than by raising the minimum, and the near-misses are the point: withholding `the
        // media3 predicate wins...` alone leaves 12/12 = 1.0000 (`each of the four arguments...`
        // still varies `isCarController` on its own), withholding both leaves 11/12 = 0.9167 and
        // still passes, and it takes a third -- `a hint is honoured from our own package and
        // refused from any other`, the only test that reaches the `HINT_CAR` arm from our own
        // package -- to reach 10/12 = 0.8333 and fail. Raising the minimum instead would have been
        // vacuous: JaCoCo validates it before comparing, so anything above 1.0 fails with "given
        // minimum ratio is 1.01, but must be between 0.0 and 1.0" against any code at all.
        //
        // Deliberately NOT given a LINE floor of its own, unlike `BrowseTree` and `BrowseText`
        // below: every one of `of`'s 10 lines sits under a branch this rule already gates, and the
        // remaining 9 are the two `setOf(...)` initialisers in `<clinit>`, which execute the moment
        // any test in the module touches the object at all. That is the unfireable-declaration
        // case the ride-along paragraph above describes, not the `BrowseTree` case.
        "io.github.helios57.nitrosonic.model.browse.BrowseSurfaces",
        // Plan 3 Task 11, and a ride-along in the strict sense this list's paragraph above
        // describes: `ReplayGain` is a three-field `data class` with no body, measured with **no
        // BRANCH counter at all** and 0/4 LINE from this module's own tests -- the only code that
        // constructs one lives in `:core:network`, `:core:database` and `:core:media`, whose
        // execution data is not this module's. Exactly `RememberedRenderer`'s situation four
        // entries up, and given the same answer: included so `warnUngatedClasses` has nothing to
        // say, gating nothing, with a LINE rule deliberately withheld rather than satisfied by a
        // `:core:model` test written only to light up compiler-generated `equals`/`copy` plumbing.
        // The decisions this type carries are gated where they are made -- `ReplayGainPolicy`
        // (`:core:media`, 12/12 BRANCH) and `ReplayGainMappingTest` (`:core:network`).
        "io.github.helios57.nitrosonic.model.ReplayGain",
        "io.github.helios57.nitrosonic.model.browse.BrowseNode",
        "io.github.helios57.nitrosonic.model.browse.BrowseCompletion",
        "io.github.helios57.nitrosonic.model.browse.BrowseCompletionStatus",
        "io.github.helios57.nitrosonic.model.browse.BrowseMediaType",
        "io.github.helios57.nitrosonic.model.browse.BrowseStyle",
        //   `BrowsePaging`         Plan 5 Task 4. 6/6, from `BrowsePagingTest`. Four lines, and
        //                          every branch in them is a value Android Auto really sends: a
        //                          negative page, a non-positive size, a page past the end, and the
        //                          `Int.MAX_VALUE` page size whose Int product goes negative at
        //                          page 1. The upper clamp is the one that keeps the app alive --
        //                          `MediaLibrarySessionImpl.verifyResultItems` throws on the
        //                          session's own handler for a result longer than the page asked
        //                          for, which is a process death, measured on the emulator.
        //   `BrowseExtras`         Plan 5 Task 4. 11/11, from `BrowseExtrasTest`. The extras a car
        //                          head unit reads: a style hint only on a browsable node, and a
        //                          completion percentage only on a partially-played one. A `Map`
        //                          and not a `Bundle` precisely so this stays on the fast tier;
        //                          `BrowseItems.bundleOf` does the one Android-shaped step and is
        //                          gated in `:core:media`.
        "io.github.helios57.nitrosonic.model.browse.BrowsePaging",
        "io.github.helios57.nitrosonic.model.browse.BrowseExtras",
        //   `PlayFromSearch`       Plan 5 Task 6. **10/10 BRANCH**, from `PlayFromSearchTest`, JVM
        //                          data only. Which one thing a spoken query plays: the blank-query
        //                          arm, `tierOf`'s three-way `when`, and `normalise`'s
        //                          letter-or-digit and non-empty-token filters. Every one of those
        //                          is a decision a listener would feel -- a punctuated query is
        //                          what a speech recogniser actually hands over, and the tiers are
        //                          what makes "play Tail Book" start Tail Book rather than the
        //                          first book on the shelf.
        //
        //                          `PlayFromSearch*` rides along for
        //                          `PlayFromSearch$rank$$inlined$sortedBy$1`, the synthetic
        //                          comparator Kotlin emits for `sortedBy`, which carries **no
        //                          BRANCH counter at all** -- included so `warnUngatedClasses` has
        //                          nothing to say, gating nothing. Its one line is gated by the
        //                          LINE rule below.
        "io.github.helios57.nitrosonic.model.browse.PlayFromSearch",
        "io.github.helios57.nitrosonic.model.browse.PlayFromSearch*",
      ),
    ),
    // 5/5 LINE -- `SubsonicCredentials`, the one class in this module with a hand-written member:
    // a `toString()` override whose only job is keeping a plaintext password out of logs. It has
    // no branches, so a BRANCH rule cannot gate it; LINE can, and must, because it is a security
    // control. Until `SubsonicCredentialsTest` was added it measured 0/5 here -- its only
    // assertion lived in `:core:network`, which is a different module's execution data -- and
    // deleting that assertion left both tiers green.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.model.SubsonicCredentials"),
    ),
    // A LINE rule over the same classes the BRANCH rule above already lists, and it is not
    // redundant with it: eight of `BrowseId`'s twelve members -- the six `data object`s plus
    // `Library` and `Shuffle` -- carry **no BRANCH counters at all** (measured: BRANCH absent from
    // the report for every one of them), so the BRANCH rule above rides over them at NaN and
    // gates nothing about them at any minimum. What it cannot see is their `encode()` bodies,
    // which are the wire format itself -- the string Android Auto persists across a reinstall.
    // LINE can see exactly that, and this is the `SubsonicCredentials` argument one floor up
    // repeated for a different reason: a hand-written member with no branch in it still needs a
    // gate, and LINE is the only counter that has one.
    //
    // Measured today, all at 1.0000: `BrowseId$Companion` 20/20, `BrowseId$Track` 7/7,
    // `BrowseId$Book`/`$Album`/`$Artist` 3/3, `BrowseId$Library`/`$Shuffle` 2/2, and each of
    // `Root`/`Continue`/`Books`/`Albums`/`Artists`/`Libraries` 1/1. Verified fireable rather than
    // assumed so: with the three tests that call `encode()` on a `data object` moved aside, this
    // floor fails at `BrowseId.Root` 0/1 = 0.00 while the BRANCH rule above stays green -- the
    // whole reason it is here.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.model.browse.BrowseId",
        "io.github.helios57.nitrosonic.model.browse.BrowseId*",
      ),
    ),
    // Plan 5 Task 2, and the `BrowseId` argument directly above applied to a bigger class for the
    // same structural reason: a CLASS-element BRANCH rule can only see the code that branches.
    // `BrowseTree` is 130 lines of which only a minority sit under a branch -- `bookChildren`,
    // `artistNodes`, `shuffleNode`, `folder`, `albumChildren`, `artistChildren` and
    // `albumChildrenOfArtist` contain no `if`/`when`/`?:` at all -- so its BRANCH ratio stays at
    // 1.0000 while whole builders go untested. That is not hypothetical here: `albumChildren` is
    // pure delegation to `songNodes`, and delegation-with-the-argument-dropped is one of this
    // project's own recorded defect classes.
    //
    // Measured today, all at 1.0000: `BrowseTree` 130/130, its five synthetic comparator classes
    // 1/1 or 2/2 each, `BrowseText` 13/13 and `BookSummary` 16/16.
    //
    // Verified fireable rather than assumed so, and verified to catch what the BRANCH rule above
    // cannot: with the two `bookChildren` tests, the `artistNodes` test, the childStyle test and
    // the tree-wide credential test moved aside -- five tests, none of which uniquely covers any
    // branch -- this floor fails at `BrowseTree` 106/130 = 0.8154 **while the BRANCH rule above
    // stays green at 49/49**. Raising the minimum instead would have been vacuous: JaCoCo
    // validates the minimum before comparing, so `1.01` fails with "given minimum ratio is 1.01,
    // but must be between 0.0 and 1.0" exactly as it does against zero-coverage code.
    //
    // The enums and the bodiless `data class`es are deliberately **not** here -- see the
    // ride-along paragraph above the BRANCH rule for why a LINE floor over a declaration is a
    // floor that cannot fail.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.model.browse.BrowseTree",
        "io.github.helios57.nitrosonic.model.browse.BrowseTree*",
        "io.github.helios57.nitrosonic.model.browse.BrowseText",
        "io.github.helios57.nitrosonic.model.BookSummary",
        // Plan 5 Task 4: `BrowsePaging` 5/5 and `BrowseExtras` 24/24, both from JVM data alone.
        // They carry the BRANCH rule above as well, and ride here for the reason every other
        // pure-data class in this module does: `BrowseExtras` is mostly `put`s, and a deleted key
        // moves no branch.
        "io.github.helios57.nitrosonic.model.browse.BrowsePaging",
        "io.github.helios57.nitrosonic.model.browse.BrowseExtras",
        // Plan 5 Task 5. `BrowseSelection` **4/4** and `BrowseSelection$Companion` **1/1** LINE,
        // from JVM data alone, and it carries **no BRANCH counter at all** -- so LINE is the only
        // counter it has and a BRANCH rule over it would gate nothing.
        //
        // It is here rather than riding along in the branchless list above, and the difference is
        // that these lines *can* fail: `BrowseSelectionTest` in this module constructs one and
        // reads `EMPTY`, so withholding it takes both classes to 0. Measured: with that file
        // withheld, `BrowseSelection` reads **0/4** and `$Companion` **0/1**, and both fire --
        // "lines covered ratio is 0.00, but expected minimum is 0.90", BUILD FAILED, once per
        // class. Restored.
        //
        // Writing that test is what earned the entry. Before it, `warnUngatedClasses` reported
        // this class at line 0/4 -- the only code that touched it lived in `:core:database`, whose
        // execution data is not this module's, which is the same trap `SubsonicCredentials` and
        // `RememberedRenderer` both fell into above. The answer there was a ride-along; the answer
        // here is a real test, because `EMPTY` is a value a caller hands to a player and "it is
        // empty and starts at zero" is a claim worth holding.
        "io.github.helios57.nitrosonic.model.browse.BrowseSelection",
        "io.github.helios57.nitrosonic.model.browse.BrowseSelection*",
        // Plan 5 Task 6. `PlayFromSearch` **16/16** LINE and its synthetic `sortedBy` comparator
        // **1/1**, from JVM data alone. It carries the BRANCH rule above as well, and it is here
        // for the reason `BrowseTree` is: `pick` is a single delegating expression and `rank`'s
        // filter/sort statements contain no branch of their own, so deleting the tests that reach
        // them moves no branch at all. The comparator class has only a LINE counter, so this is the
        // only rule that can gate it.
        "io.github.helios57.nitrosonic.model.browse.PlayFromSearch",
        "io.github.helios57.nitrosonic.model.browse.PlayFromSearch*",
      ),
    ),
    // ---- Plan 4 Task 2: the audiobook value types --------------------------------------------
    // `Chapter` BRANCH **4/4** and `BookSettings$Companion` BRANCH **2/2**, both 1.0000 from JVM
    // data alone -- `:core:model` has no instrumented tier at all, so every number here is
    // `./gradlew :core:model:test` and nothing else.
    //
    // The four are `contains`'s two operands, each observed both ways at the boundary itself, and
    // the two are `clampSpeed`'s `isNaN` arm. Both are decisions a listener would feel: half-open
    // containment is what makes "which chapter am I in" one answer rather than two at every
    // boundary, and the `isNaN` arm is what stops a corrupted `REAL` column reaching
    // `ExoPlayer.setPlaybackSpeed(NaN)`, which throws from a listener callback and kills playback
    // with no message.
    //
    // **Falsified by withholding tests and re-running, and the near-miss is the point.**
    // Withholding `containment is half-open, so a position on a boundary is in the later chapter`
    // ALONE leaves `Chapter` at **4/4 = 1.0000** and green -- `a position is in exactly one of two
    // adjacent chapters` reaches the same four branches on its own. Withholding both takes it to
    // **2/4 = 0.5000**, BUILD FAILED. For the companion, withholding `not a number becomes the
    // default rather than surviving the clamp` alone is enough: **1/2 = 0.5000**, BUILD FAILED.
    //
    // `BookSettings` itself rides along with **no BRANCH counter of its own** (a `data class` whose
    // every member lives in the companion), included so `warnUngatedClasses` has nothing to say and
    // gating nothing -- exactly `ReplayGain`'s and `RememberedRenderer`'s situation above, given the
    // same answer. It is deliberately absent from the LINE rule below: a LINE floor over four lines
    // of compiler-generated `equals`/`copy` plumbing is a floor that cannot fail.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.model.Chapter",
        "io.github.helios57.nitrosonic.model.BookSettings*Companion",
        "io.github.helios57.nitrosonic.model.BookSettings",
      ),
    ),
    // The same two classes' LINE -- `Chapter` **7/7**, `BookSettings$Companion` **5/5** -- and it
    // is not redundant with the BRANCH rule above, for the reason `BrowseTree` carries both:
    // `Chapter.durationMs` and `BookSettings.default` are *statements* with no branch in them, so
    // deleting the sole assertion on either moves no branch at all. `durationMs`'s clamp is the
    // sharp case: `endMs - startMs` and `(endMs - startMs).coerceAtLeast(0L)` compile to the same
    // branch count in this class, and only a mutation or a LINE-visible assertion tells them apart.
    //
    // Falsified, and it fires exactly where the BRANCH rule cannot: withholding the two
    // `durationMs` tests leaves `Chapter` at **6/7 = 0.8571** and fails this rule **while the
    // BRANCH rule above stays green at 4/4**. Withholding `a book with no stored settings plays at
    // one times with no silence skipping` puts `BookSettings$Companion` at **4/5 = 0.8000**, also
    // with its BRANCH rule green at 2/2.
    //
    // That last run also measured what the ride-along above claims: `BookSettings` itself fell to
    // **0/4 LINE** and nothing failed, because it is in the BRANCH rule only and carries no BRANCH
    // counter. The ride-along really does gate nothing -- which is what it says, and is now checked
    // rather than asserted.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.model.Chapter",
        "io.github.helios57.nitrosonic.model.BookSettings*Companion",
      ),
    ),
  ),
  ":core:network" to listOf(CoverageFloor(counter = "BRANCH", minimum = BigDecimal("0.90"))),
  // One key, three rules -- added INSIDE this entry rather than as a second ":core:testing" key,
  // which `mapOf` would silently resolve to the later one and quietly disable everything in the
  // earlier.
  ":core:testing" to listOf(
    CoverageFloor(counter = "BRANCH", minimum = BigDecimal("0.90")),
    // The BUNDLE rule above cannot see a single class going bad: when `BookFixtures` landed at
    // 15/18 = 0.8333 the bundle still read 45/48 = 0.9375 and passed, which is exactly what this
    // table's own doc says the BUNDLE form hides. These two rules are the answer, and they are
    // the reason the three branches that were uncovered got tests instead of a lower number.
    //
    // Measured today, both at 1.0000: `BookFixtures` 18/18 BRANCH and 46/46 LINE, `ExpectedBook`
    // 2/2 and 6/6. The 18 are the resource-missing guard, the zero-rows guard, the blank/comment
    // filter, the `track`/`chapter` partition, `bookAt`'s `startsWith` scoping and its
    // `isNotEmpty` check, and `chaptersOf`'s null-coalesce.
    //
    // Verified fireable rather than assumed so: with `a table of nothing but comments fails
    // instead of yielding zero rows` withheld, `BookFixtures` measures 16/18 = 0.8889 and this
    // rule fails **while the BUNDLE rule above stays green** at 46/48 = 0.9583. Raising the
    // minimum instead would have been vacuous -- JaCoCo validates the minimum before comparing,
    // so `1.01` fails with "given minimum ratio is 1.01, but must be between 0.0 and 1.0" whether
    // the code is covered or not.
    //
    // `BookFixtures*` rides along: Kotlin compiles `MUSIC_TRACKS`'s `sortedBy` into its own
    // synthetic class. It carries no BRANCH counter of its own, so it can never move the BRANCH
    // ratio -- it is here so `warnUngatedClasses` never has to flag it.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.testing.BookFixtures",
        "io.github.helios57.nitrosonic.testing.BookFixtures*",
        "io.github.helios57.nitrosonic.testing.ExpectedBook",
      ),
    ),
    // LINE as well as BRANCH, for the reason `:core:model`'s `BrowseTree` carries both: deleting
    // an assertion that is the sole reader of a *statement* moves no branch at all. `ExpectedTrack`
    // and `ExpectedChapter` are deliberately absent -- they are bodiless `data class`es, and a LINE
    // floor over a declaration is a floor that cannot fail.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.testing.BookFixtures",
        "io.github.helios57.nitrosonic.testing.BookFixtures*",
        "io.github.helios57.nitrosonic.testing.ExpectedBook",
      ),
    ),
  ),
  // See coverageFloors's own doc above for why three CLASS-element rules, not one BUNDLE rule.
  ":feature:setup" to listOf(
    // 12/12 -- SetupViewModel's own branches: connect's InvalidUrl check and its widened catch
    // cascade (SubsonicErrorException / SubsonicHttpException / CancellationException-rethrow /
    // generic Exception), tagging's isNotEmpty()-&&-none{UNASSIGNED} conjunction, setRole's
    // serverInfo?.let null guard, and continueToLibrary's own isNotEmpty()-&&-none guard --
    // all fully covered by
    // SetupViewModelTest, including two that measured 0% before their own tests existed (see
    // coverageFloors's own doc above for which tests and why).
    //
    // SetupViewModel* rides along, matching six compiled nested classes the Task 8 Hilt
    // constructor-injection seam and each viewModelScope.launch body produce: the two @Inject
    // secondary constructor's anonymous SetupCredentialSink/SetupLibrarySink objects
    // (SetupViewModel$2 2/2 LINE, SetupViewModel$3 4/4 LINE, no branches of their own) and four
    // per-method coroutine bodies (SetupViewModel$connect$1 17/17 LINE, no branches at this level;
    // $setRole$1 2/2 BRANCH; $continueToLibrary$1 8/8 BRANCH; $tagging$1, no counters at all).
    // None of these existed under the defaulted-lambda seam this task removed -- see this file's
    // own note (coverageFloors's own doc above) on why the SetupViewModel*1/*2 floor (0.55) this
    // replaces was deleted: not because its patterns stopped matching anything (they did not --
    // that was this comment's own original, incorrect claim, corrected on re-review), but because
    // every class either pattern still matches is also matched by this wider rule at a stricter
    // minimum, making the old floor pure redundancy.
    //
    // SetupUiState/SetupUiState* ride along in the same rule (0 branches of their own, so they can
    // never move this ratio) purely so warnUngatedClasses never has to flag their own
    // fully-covered lines as an ungated class -- real classes with real state to protect, just not
    // branch-shaped ones.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.setup.SetupViewModel",
        "io.github.helios57.nitrosonic.setup.SetupViewModel*",
        "io.github.helios57.nitrosonic.setup.SetupUiState",
        "io.github.helios57.nitrosonic.setup.SetupUiState*",
      ),
    ),
    // **9/10 = 0.9000, re-measured 2026-09-05** (was 7/8 = 0.875 when this floor was written, over
    // three members). `SetupFailureReason.toMessage`'s when-cascade; `SetupFailureReasonTest`
    // covers all **four** members -- `CleartextForbidden` is the fourth, added when setup stopped
    // misdiagnosing a platform-blocked cleartext request as an unreachable server -- plus both
    // sides of `Rejected`'s detail null/non-null branch. The one branch still missing is an
    // artifact of how a `when` over a sealed interface with no `else` compiles, not a reachable
    // path the test is missing a case for.
    //
    // **The minimum stays 0.85 rather than rising to the measured 0.9000, deliberately.** That
    // ratio is (2N+1)/(2N+2) in the member count N: three members read 0.875 and four read 0.9000,
    // so a floor of 0.90 would encode "there are exactly four members" and go red on correct,
    // fully-tested code the day one is removed. 0.85 is one member's worth of headroom, the same
    // choice `CoverArtKt`'s floor in `:feature:library` records for the same reason.
    //
    // Falsified 2026-09-05, measured rather than predicted, and it fires in both directions:
    // withhold `CleartextForbidden names https and the host` and this reads **8/10 = 0.8000**;
    // withhold `Rejected`'s two detail cases instead and it also reads **8/10 = 0.8000**. Either
    // is below 0.85. Note that the *previous* comment here recorded no falsification at all, and
    // its ratio had been stale for a whole member -- this table's own doc is explicit that a
    // recorded falsification is a measurement with a timestamp, not a property.
    //
    // SetupFailureReason/SetupFailureReason$* (the sealed interface and its members) ride along
    // for the same reason SetupUiState does above -- 0 branches of their own, included only so
    // their own fully-covered lines never show up as an ungated class.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.85"),
      includes = listOf(
        "io.github.helios57.nitrosonic.setup.SetupFailureReasonKt",
        "io.github.helios57.nitrosonic.setup.SetupFailureReason",
        "io.github.helios57.nitrosonic.setup.SetupFailureReason*",
      ),
    ),
    // `ServerSection` -- the way back out of a mistyped server, and the only caller anywhere of
    // `CredentialStore.clear()`. Before it existed, setup could be reached exactly once, on first
    // run: a wrong URL, a changed password or a phone being sold left reinstalling as the only
    // route. See the class's own header.
    //
    // LINE rather than BRANCH, per this table's doctrine for Compose-bearing files, and the
    // numbers say why: **`ServerSection` measures 15/28 = 0.5357 BRANCH and `ServerSectionKt`
    // 26/48 = 0.5417**, essentially all of it `$changed`-bitmask and skipping branches the Compose
    // compiler emits at every call site. Measured LINE, 2026-09-05: `ServerSection` **13/13 =
    // 1.0000**, `ServerSectionKt` **33/34 = 0.9706**, the nested `$Content$1$1$1` 3/3 and
    // `$Content$1$1$1$1` 1/1.
    //
    // `ServerSectionKt`'s one missed line is `internal fun ServerSummary(` -- the stateless
    // overload's own declaration line, the same Compose codegen artifact `SetupScreenKt` and
    // `:feature:library`'s `LibraryScreenKt` floors both record. Not a missing case.
    //
    // **`requiresInstrumentedData`, and that is measured rather than inferred**: with every
    // module's `.ec` withheld, both classes read **0/13 and 0/34** -- zero, not merely low.
    //
    // **There are now two sources, and the previous record here is superseded.** When this floor
    // was written this module had no `src/androidTest` at all and `:app`'s `ServerChangeJourneyTest`
    // was the sole source, so withholding that journey's
    // `signingOutClearsTheCredentialsAndReturnsToSetup` alone dropped it to 0.8462/0.8824. It no
    // longer does: `:feature:setup`'s own `ServerSectionTest` composes the section directly, and
    // with **every other module's `.ec` stashed** it reproduces the full numbers by itself --
    // `ServerSection` 13/13 and `ServerSectionKt` 33/34, byte for byte what the merged report says.
    // That is this table's own documented staleness case (see CLAUDE.md, "A recorded floor
    // falsification goes stale when a second caller appears") and it went stale within a day.
    //
    // Re-falsified 2026-09-05 against both sources, with real `connectedDebugAndroidTest` runs of
    // each rather than by re-reading a report -- `@Ignore` alone measures nothing, because JaCoCo
    // goes on crediting the previous run's `.ec` (see CLAUDE.md). Withholding **all three** tests
    // that reach the confirm-and-sign-out path -- `:app`'s
    // `signingOutClearsTheCredentialsAndReturnsToSetup` plus this module's
    // `confirmingForgetsTheCredentialsFirstAndOnlyThenNavigates` and
    // `theNavigationHappensOnTheMainThreadRatherThanWhereverTheSignOutFinished` -- and re-running
    // both suites reads **`ServerSection` 11/13 = 0.8462 and `ServerSectionKt` 30/34 = 0.8824**.
    // Both fire. What that withholding removes is the path that actually destroys the Keystore
    // key, which is the one this floor most needs to hold; that any one of the three alone now
    // leaves it green is the price of covering it twice, and is the reason the number to watch is
    // the *path*, not the test.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.setup.ServerSection",
        "io.github.helios57.nitrosonic.setup.ServerSection*",
      ),
      requiresInstrumentedData = true,
    ),
    // What the two buttons of a library are called: 4/4 on the JVM tier, 2026-12-22. With
    // `LibraryUseTest`'s `a button is named for its library ..` withheld it reads 3/4 = 0.75.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.setup.LibraryUse"),
    ),
    // The card itself, which setup and the settings share: 32/33 = 0.9697 from this module's own
    // `LibrariesSectionTest`, 2026-12-22. The missed line is a closing brace. Not falsified.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.setup.LibraryTagCardKt"),
      requiresInstrumentedData = true,
    ),
    // 111/116 = 0.9569 LINE, 2026-12-23, after the library card moved out of this file
    // (`LibraryTagCardKt` above). Gated on LINE rather
    // than BRANCH per the ruling in this table's own doc. Reachable only because FirstRunJourneyTest
    // composes SetupScreen for real on an emulator, down every terminal state -- a successful
    // connect, a rejection, and (added this task) every library tagged through to Continue
    // reaching Ready. That last journey is why the ratio moved: without it, the `is
    // SetupUiState.Ready -> Text("Setup complete")` line still read as JaCoCo-"covered", because
    // Kotlin compiles an exhaustive sealed `when` as an `instanceof` chain and the Ready check's
    // own dispatch instructions run on every composition regardless of which state is current --
    // the line was lighting up green with the branch behind it, and the text it renders, never
    // once executed. completingEveryTagReachesReadyAndShowsSetupComplete closes that specifically.
    // Of the lines still missing, two are the private SetupScreen overload's declaration line and its
    // `when` block's closing brace -- see coverageFloors's own doc above for what is and is not
    // known about them.
    //
    // SetupScreenKt* rides along, matching the LaunchedEffect(uiState) { ... } body Task 8 added
    // (SetupScreenKt$SetupScreen$1$1, 3/3 LINE). Both classes' BRANCH counters -- 81/130 and 3/4
    // respectively, covered/total like every other ratio in this file (an earlier version of this
    // comment wrote them covered/missed, 81/49 and 3/1, which reads as a ratio above 1 and was
    // corrected on re-review) -- are deliberately left ungated: Compose codegen, not author logic.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.setup.SetupScreenKt", "io.github.helios57.nitrosonic.setup.SetupScreenKt*"),
      // Composed only by FirstRunJourneyTest, on a device. 0/54 from the JVM alone.
      requiresInstrumentedData = true,
    ),
  ),
  // `:core:database` (Plan 2 Tasks 1-5). Nine rules, because the module now holds three different
  // kinds of code and one blended floor would hide a regression in any of them behind the others.
  //
  // Measured, all of them, from a merged JVM + instrumented report (see task-2's transcript for
  // Tasks 1-2's numbers; task-4's own transcript for Task 4's; task-5's report and fix round 1 for
  // what follows): KeystoreCipher BRANCH 4/4 and LINE 15/15; CredentialStore BRANCH 16/16 and
  // LINE 37/37; NitrosonicDatabase 1/1, DataModule 10/10, MediaProgressEntity 9/9, LibraryDao 5/5,
  // LibraryEntity 5/5, NotConfiguredException 2/2 LINE; LibraryRepository BRANCH 2/2 and LINE
  // 14/15; SubsonicSourceProvider BRANCH 2/2 and LINE 5/5; the coroutine/`Flow.map` codegen
  // classes at 0.50-0.67 LINE; MirrorMapper BRANCH 22/22 and LINE 85/85 (its
  // `searchPattern` is gone: see `SearchText` below); ArtistEntity/AlbumEntity/SongEntity LINE
  // 10/10, 13/13, 22/22; BrowseDao BRANCH 12/12 (new in fix round 1 -- the three `require`
  // preconditions on `replaceLibraryContents`) and LINE 27/27; MirrorReplacement LINE 7/7; BrowseRepository BRANCH
  // 18/20 and LINE 20/21, see its own rule.
  ":core:database" to listOf(
    // Three decisions that need no device: 22/22, 32/32 and 8/8 on the JVM tier, 2026-12-22.
    // Each floor added that day was seen failing with its class's own test withheld, except
    // `BookFinish`, which a second test covers as well.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.BookFinish",
        "io.github.helios57.nitrosonic.database.FolderPaths",
        "io.github.helios57.nitrosonic.database.SyncProgressKt",
      ),
    ),
    // How a library is read, in bulk and album by album: `LibraryReader` 53/55 on the JVM tier, 2026-12-22. LINE,
    // because a third of its branches are the compiler's, for coroutines started with `async`.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.95"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.LibraryReader",
        "io.github.helios57.nitrosonic.database.LibraryContents",
        "io.github.helios57.nitrosonic.database.SyncProgress.*",
      ),
    ),
    // `CastSettings.Companion` -- `readAllowRendererDirect`, the `?:` that decides whether a
    // speaker may be handed a Navidrome stream URL. **2/2 = 1.0000 BRANCH, 2/2 LINE, from JVM data
    // alone**, measured 2026-09-05 with every connected `.ec` stashed.
    //
    // That placement is deliberate and this floor is what finally holds it. The class's own header
    // argues that the reading half is a `companion` function precisely so the fast tier can reach
    // it -- "this project's single most dangerous mutation", flipping the default from `false` to
    // `true`, which turns a security decision inside out while every route still works. The
    // argument was sound and nothing enforced it: until this entry the class appeared in
    // `warnUngatedClasses`'s output on every run.
    //
    // **Falsified on Tier 1, and it cannot be falsified on Tier 2 -- both halves measured
    // 2026-09-05, and the second half is the more useful one.**
    //
    //   `jacocoJvmCoverageVerification`, whole `CastSettingsTest` withheld
    //     -> `Rule violated for class io.github.helios57.nitrosonic.database.CastSettings.Companion: branches covered
    //        ratio is 0.00, but expected minimum is 1.00`, BUILD FAILED.
    //   `jacocoJvmCoverageVerification`, only `the shipped default is off, and that is the security
    //     decision three other arguments rest on` withheld -> still 2/2, green. The other five
    //     tests reach both arms, so no single test defends this floor.
    //   `jacocoTestCoverageVerification` (the full gate), whole class withheld -> still **2/2**,
    //     green. The instrumented `CastSettingsStoreTest` executes the same `?:` from the device,
    //     so on the merged report this floor is un-withholdable by any change to the JVM tier.
    //
    // That last line is the trap this table has already been bitten by twice, in the form recorded
    // at `:feature:setup`'s `ServerSection`: covering one decision from two tiers is good for the
    // product and quietly weakens what withholding on either tier can prove. Do not read a green
    // full gate over a withheld JVM test as evidence that this floor is too low -- run Tier 1.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.database.CastSettings.Companion"),
    ),
    // `CastSettings` itself -- the **fail-closed** rule, which is a different decision from the
    // default above and needs a device to reach. **2/2 = 1.0000 BRANCH, 10/10 LINE** from the
    // merged report; **0/2 and 1/10** with the connected `.ec` stashed, which is the measurement
    // behind `requiresInstrumentedData` and the falsification in one.
    //
    // The two branches are `catch { if (cause is IOException) emit(emptyPreferences()) else throw
    // cause }`, and both arms matter in opposite directions: the `is` arm is what makes a corrupt
    // preferences file cost the user the *feature* rather than the credential, and the `else` arm
    // is what stops a `CancellationException` being swallowed into an uncancellable flow.
    // `CastSettingsStoreTest.aStoreThatCannotBeReadAnswersOffRatherThanThrowing` is the first;
    // ordinary cancellation on every other test is the second.
    //
    // The `catch`/`map` machinery beside it -- `CastSettings$allowRendererDirect$1` at 1/7 BRANCH,
    // and the `$special$$inlined$map$1*` family -- is deliberately **not** in this floor. Those are
    // compiler-generated state machines whose unreached arms are suspension points no caller can
    // take, and folding them in would drop a 1.00 rule to 0.30 and make it gate nothing. They are
    // held by the LINE floor below instead, which is what this table already does for
    // `:feature:player`'s continuation classes.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.database.CastSettings"),
      requiresInstrumentedData = true,
    ),
    // The generated machinery around it, LINE, instrumented: `$allowRendererDirect$1` 1/1,
    // `$setAllowRendererDirect$2` 1/1, `$special$$inlined$map$1$2` 2/2 and `$special$$inlined$map$1`
    // **2/3** -- `map`'s collector adapter, whose third line is the same shape this table records at
    // `BookPlayerViewModel$3`. 0.60 is set under that 0.6667 and over nothing: the question a LINE
    // floor over continuation classes answers is whether they *ran*, and with the connected `.ec`
    // stashed every one of them reads 0.
    //
    // The three classes carrying no counters at all (`$special$$inlined$map$1$1`,
    // `$setAllowRendererDirect$1`, `$special$$inlined$map$1$2$1`) are matched by the wildcard and
    // skipped by JaCoCo for want of anything to divide, exactly as `warnVacuousFloors` describes.
    // They are inside the pattern rather than excluded so that `warnUngatedClasses` has nothing to
    // say about this family on every run -- which, before this entry, it did about seven classes.
    //
    // Falsified 2026-09-05 with the connected `.ec` stashed: `lines covered ratio is 0.00, but
    // expected minimum is 0.60`.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.60"),
      includes = listOf("io.github.helios57.nitrosonic.database.CastSettings*"),
      excludes = listOf(
        "io.github.helios57.nitrosonic.database.CastSettings",
        "io.github.helios57.nitrosonic.database.CastSettings.Companion",
      ),
      requiresInstrumentedData = true,
    ),
    // The only floor in this module Tier 1 could enforce through Task 4, and one of two as of
    // Task 5. KeystoreCipher takes a `SecretKey` rather than fetching one from AndroidKeyStore
    // precisely so its cryptographic contract is testable off-device, and KeystoreCipherTest
    // reaches 4/4 branches from a plain JVM run. Gating it in the fast tier is the whole payoff
    // of that design.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.KeystoreCipher"),
    ),
    // `SyncFailure.Companion` -- the `of(Throwable)` cascade, which is the single decision that
    // stops every sync failure in this app from being reported as "Could not reach the server".
    // **14/14 BRANCH, 10/10 LINE**, measured 2026-09-05: eight `is` clauses plus the `else`, every
    // one reached by `SyncFailureTest`. Fast tier, by design -- `of`'s signature names no Android
    // type, which is the whole reason this classification lives in this module rather than in the
    // feature that renders it (see the type's own header).
    //
    // Falsified 2026-09-05, measured rather than predicted: withhold `an expired or untrusted
    // certificate is distinguished from an unreachable server` and this reads **13/14 = 0.9286**;
    // withhold `an exception nothing recognises is unknown rather than silently unreachable`
    // instead and it also reads 13/14. Both fire.
    //
    // **BRANCH rather than LINE, and the falsification is what proves that is not a coin-toss.**
    // Withholding the `SSLException` case leaves LINE at **10/10** -- an untested clause in the
    // middle of a `when` costs no line at all, because the neighbouring clauses' lines are the
    // same lines. A LINE floor at 1.00 here would have been green over a certificate failure
    // silently reclassified as an unreachable server, which is exactly the defect this type
    // exists to prevent.
    //
    // `SignInRejected` and `ServerError` ride along, same reasoning as the sealed members in
    // `:feature:library`'s `LibraryNoticeKt` rule: measured branch n/a, line 1/1 each, so they
    // cannot move this ratio and naming them is what stops `warnUngatedClasses` reporting two
    // `data class`es with nothing a floor could gate. The six `data object`s carry no counters at
    // all and never appear.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.SyncFailure",
        "io.github.helios57.nitrosonic.database.SyncFailure*",
      ),
    ),
    // `MirrorMapper` is the second: a plain `object` with no injected collaborators and no
    // Android/SQLite dependency, so its own JVM `MirrorMapperTest` reaches its branches with no
    // emulator -- 22/22. (The search half that used to be here, `searchPattern`, is `SearchText`
    // now, with a rule of its own below.)
    // `MirrorMapper*` (not the bare name) because `artistEntities`'s `sortedBy` call compiles to a
    // nested lambda class (`MirrorMapper$artistEntities$lambda$2$$inlined$sortedBy$1`) that a bare
    // `"io.github.helios57.nitrosonic.database.MirrorMapper"` include would not match at all and `warnUngatedClasses`
    // would then flag on every run; it carries 0 branches of its own (JaCoCo's isNaN pass) so
    // widening the pattern costs nothing. `MirrorMapper.album(entity)` and `.artist(entity)` --
    // the reverse direction only `BrowseRepository` originally called -- measured 0/17 LINE from
    // `MirrorMapperTest` alone until this task added direct tests for both, specifically so this
    // class could stay JVM-measurable rather than moving to the `requiresInstrumentedData` rule
    // below (confirmed by physically removing the instrumented `.ec` file and re-running
    // `jacocoTestReport`; see task-5-report.md). Fix round 1 repeated that same physical-`.ec`-
    // removal check for the second, disjoint-fixture forward/reverse tests it added -- still 0
    // lines/branches lost with the emulator's data absent.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.MirrorMapper*"),
    ),
    // What a search compares and how a playlist answer becomes rows: `SearchText` **18/18** and
    // `PlaylistMapper` **12/12** BRANCH, from JVM data alone. Everything about the two features
    // that is a decision rather than a query is in these two objects so that it can be held here.
    //
    // Falsified 2026-12-22, run rather than predicted. Withholding `a song the mirror has never seen
    // comes back whole, in the library being browsed` reads `PlaylistMapper` at **0.75**, and
    // withholding `a server that stamps nothing has every playlist read every time` at **0.91**.
    // Withholding `a query with nothing to look for has no words` together with `a dash between
    // artist and title is not a word the row has to contain` reads `SearchText` at **0.94**. The
    // folding rules move no branch: withholding `letters no accent rule reaches are spelled out`
    // leaves this green, and `search/accents-kept` in `ci/mutation-probes.sh` is what holds them.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.SearchText",
        "io.github.helios57.nitrosonic.database.PlaylistMapper",
        "io.github.helios57.nitrosonic.database.PlaylistMapper*",
        // 6/6: the four orders of the album list, and what comes last in each.
        "io.github.helios57.nitrosonic.database.AlbumSortKt",
        "io.github.helios57.nitrosonic.database.AlbumSort",
      ),
    ),
    // The SQL half of the same two features, which only a device can run: `MirrorSearch` **4/4**,
    // `PlaylistDao` **4/4** and the fill of the search columns in `MIGRATION_10_11` **4/4** BRANCH.
    // That last one is what lets an updated phone search the library it already has: with the loop
    // skipped every column stays empty and every search finds nothing until the next full sync.
    //
    // Falsified 2026-12-22 by moving this module's `coverage.ec` aside: `MirrorSearch` reads 0.75
    // (`:core:media`'s and `:app`'s searches still reach it), the other two 0.00.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.MirrorSearch",
        "io.github.helios57.nitrosonic.database.dao.PlaylistDao",
        "io.github.helios57.nitrosonic.database.MigrationsKt.MIGRATION_10_11*",
      ),
      requiresInstrumentedData = true,
    ),
    // `SyncDecision` is Task 6's own JVM-measurable class: a sealed interface with a pure
    // `companion object` rule and no collaborators, so `SyncDecisionTest` (a plain JVM test)
    // reaches its branches with no emulator -- 6/6, confirmed with the instrumented `.ec` file
    // physically absent (same check `MirrorMapper*` above and task-5-report.md used). `*` because
    // the `when` lives in `SyncDecision$Companion`, not the bare interface name, which carries no
    // branches of its own and would leave `SyncDecision.Companion` unmatched by a literal include.
    // The sealed subtypes (`UpToDate`, `ScanInProgress`, `Reconcile`) ride along at zero branches
    // each (JaCoCo's isNaN pass), the same way `MirrorMapper`'s own nested lambda class does.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.SyncDecision*"),
    ),
    // The three mirror row entities -- unlike `LibraryEntity`/`MediaProgressEntity` below, these
    // have no branches of their own (plain `data class`es) but *are* JVM-measurable: `MirrorMapper`
    // constructs all three directly (`albumEntity`, `songEntity`, `artistEntities`), and
    // `MirrorMapperTest` also constructs an `ArtistEntity` by hand to test `MirrorMapper.artist`
    // field by field. Measured 10/10, 13/13, 22/22 LINE (8/8, 11/11, 15/15 before the search
    // columns) with the instrumented `.ec` file physically absent -- not inferred from the merged
    // report, which cannot distinguish "reachable from the JVM" from "reachable only from the
    // emulator".
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.entity.ArtistEntity",
        "io.github.helios57.nitrosonic.database.entity.AlbumEntity",
        "io.github.helios57.nitrosonic.database.entity.SongEntity",
      ),
    ),
    // CredentialStore's own author-written branches. 16/16 after Plan 2 Task 2 added the
    // partial-write, missing-key and unopenable-blob recovery paths; those five branches were
    // genuinely untested rather than codegen -- the class measured 11/16 before them -- which is
    // why this is a BRANCH rule and not an excuse for one.
    //
    // **12/12 as of Plan 7 Task 2**, and the drop is the whole point of that task rather than a
    // regression: `clear`'s `containsAlias` guard and `secretKey`'s create-or-fetch `if` moved
    // into `KeystoreKeys` (gated by its own rule below) and `read`'s inline `containsAlias` check
    // became a `?: return null` on `KeystoreKeys.find`, which is the same two branches in a
    // different shape. Nothing stopped being covered -- 8 of the 12 are `read`'s four `?:`
    // guards, the other 4 are `runCatching { }.map { }.getOrNull()` inlining `Result`'s own
    // `isSuccess`/`isFailure` checks into this class's bytecode. `CredentialStoreTest` was not
    // edited for any of it.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.CredentialStore"),
      requiresInstrumentedData = true,
    ),
    // Plan 7 Task 2. `KeystoreKeys`, the Android Keystore plumbing extracted out from under
    // `CredentialStore` so a second store reuses the mechanism rather than copying it. Measured
    // **6/6 BRANCH**: `find`'s `containsAlias` guard, `getOrCreate`'s `find(...) ?: generate(...)`
    // and `delete`'s `containsAlias` guard, each exercised both ways.
    //
    // `requiresInstrumentedData` because there is no JVM tier for it at all: `AndroidKeyStore` is
    // a device-only provider, which is precisely why `KeystoreCipher` was built to take a
    // `SecretKey` rather than fetch one (its own floor, at the top of this list, is the fast tier's
    // half of the same split).
    //
    // Honest about what this floor does and does not add, because it was checked rather than
    // assumed: `CredentialStoreTest` alone already reaches all six branches through `save`/`read`/
    // `clear`, so withholding the whole of `KeystoreKeysTest` does **not** make this floor fail --
    // measured, not reasoned. What `KeystoreKeysTest` adds is the property no ratio can express:
    // that the `alias` argument is actually used, proved by two aliases at once. That is a
    // mutation-shaped defect, not a coverage-shaped one, and it is recorded in task-2-report.md.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.KeystoreKeys"),
      requiresInstrumentedData = true,
    ),
    // LibraryRepository's author-written branches. Originally just `hasUnassignedLibraries`'s
    // `.isNotEmpty()` boolean check (2/2, `unassignedLibrariesAreReported...` exercises it both
    // true and false); Task 6's fix round 1 (task-6-review.md F-1) added a second,
    // `refreshFromServer`'s `folders.isEmpty() && libraryDao.allIds().isNotEmpty()` guard against
    // an empty `getMusicFolders` response deleting every already-tagged library --
    // `refreshingWithNoLibrariesReportedRefusesToDeleteTheOnesAlreadyTagged` and
    // `refreshingWithNoLibrariesOnAFreshMirrorSucceeds` cover both operands both ways. Every other
    // method here is either a straight-line suspend delegation to `LibraryDao` or the `Flow.map`
    // in `libraries`, whose own lambda classes are covered by the LINE catch-all below, not this
    // rule. Measured 8/8 (JaCoCo counts each `&&` operand as its own branch pair).
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.LibraryRepository"),
      requiresInstrumentedData = true,
    ),
    // `SubsonicSourceProvider.current`'s `credentialStore.load() ?: throw NotConfiguredException()`
    // -- exactly the two branches `refreshingWithNoStoredCredentialsFailsLoudly` (the throw) and
    // every other `LibraryRepositoryTest` (the pass-through) exist to cover. Measured 2/2.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.SubsonicSourceProvider"),
      requiresInstrumentedData = true,
    ),
    // `BrowseRepository`'s branches: `search` alone has three queries that are each absent when
    // nothing that can be searched for was typed, and `namedOnly` beside them. The rest is
    // straight-line delegation to `BrowseDao`/`SubsonicSourceProvider` through `MirrorMapper` --
    // proven to forward its arguments rather than hardcode them by mutation, which this rule could
    // not tell apart (`observeArtists(1)` compiles to the same branch count as
    // `observeArtists(libraryId)`). **18/20 = 0.9000** from this module's own suite; the two missing
    // are `song`'s, whose only caller is the browse tree that `:core:media`'s suite drives.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.BrowseRepository"),
      requiresInstrumentedData = true,
    ),
    // `BrowseDao`'s only author-written conditionals, new in fix round 1: the three `require`
    // preconditions in `replaceLibraryContents` that reject a batch carrying a row scoped to a
    // different library than the one being reconciled (N-5 -- demonstrated live as a defect that
    // silently wrote rows into the wrong library and reported that it had written none).
    // `replaceLibraryContentsRejectsARowScopedToADifferentLibrary`,
    // `...RejectsAMismatchOnAnyOneOfTheThreeLists` and `...AcceptsAWhollyEmptyBatch` exercise both
    // sides of all three (and the vacuous `all {}`-on-empty case that must NOT throw). Measured
    // 12/12; Room-generated DAO code, instrumented-only like every other DAO here.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.dao.BrowseDao"),
      requiresInstrumentedData = true,
    ),
    // `SyncEngine`'s own author-written conditionals: the `SyncDecision` `when`, the null check on
    // an absent watermark, `fetchAllAlbums`'s paging loop (the short-page early return and the
    // `MAX_PAGES` bound), and -- as of Task 6's fix round 1 (task-6-review.md F-3) -- the
    // constructor's `require(albumPageSize in 1..SubsonicClient.MAX_ALBUM_LIST_PAGE)` guard.
    // Room and SQLite make this instrumented-only. Originally 12/12 --
    // `aServerWithNoLastScanReconcilesButStoresNoWatermark` (the null-watermark branch, previously
    // uncovered: `watermark?.let { watermarkDao.store(it) }` collapsed to
    // `watermarkDao.store(watermark!!)` passed every other test in this file) and
    // `aServerThatNeverSendsAShortPageFailsAtTheBoundRatherThanHanging` (the `MAX_PAGES` exit,
    // genuinely reached with `SyncEngine.MAX_PAGES` fake in-memory calls, not asserted on the
    // constant) were what closed the original two gaps -- now 24/24, `constructingWithAPageSize
    // OutsideTheClientsClampFailsLoudly` exercising the new `require`'s two ends. `SyncEngine*`
    // (not the bare name): the four suspend-body continuation classes it compiles to carry zero
    // counters of any kind here (not the partial 0.50-0.67 the `Flow.map`/suspend families below
    // measure), so they ride along for free rather than needing their own lower-floor rule.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.SyncEngine*"),
      excludes = listOf("io.github.helios57.nitrosonic.database.SyncEngine.syncIfStale.2.1"),
      requiresInstrumentedData = true,
    ),
    // `syncIfStale`'s own body, where "is there a sync running already, and is the last one old" is
    // decided. 5/7 = 0.7143 is all it can reach: the two others are the coroutine's `label` check and
    // the arm for an `await()` that did not suspend. One of the author's five uncovered is 4/7 and
    // fails.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.70"),
      includes = listOf("io.github.helios57.nitrosonic.database.SyncEngine.syncIfStale.2.1"),
      requiresInstrumentedData = true,
    ),
    // `ShuffleRepository`'s one author-written branch: `shuffle`'s early `if (returned.isEmpty())`
    // return, which `anEmptyServerResponseIsAnEmptyResultRatherThanAnError` exercises true and
    // every other `ShuffleRepositoryTest` case exercises false. The scope guard itself
    // (`returned.filter { it.id in confirmed }`) is a lambda with no branch of its own in this
    // class's bytecode -- its predicate's `Set.contains` compiles to a method call, not a branch
    // instruction here, which is exactly why `aSongFromAnotherLibraryIsDroppedAndCounted` and
    // `aSongTheMirrorHasNeverSeenIsDropped` are proved by mutation (task-7-report.md) rather than
    // by this floor: a BRANCH rule cannot tell `returned.filter { it.id in confirmed }` apart from
    // `returned` unfiltered, since both compile to the same 2 branches in this method. Measured
    // 2/2 from a real `jacocoTestReport` run (instrumented-only, like every other repository
    // here).
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.ShuffleRepository"),
      requiresInstrumentedData = true,
    ),
    // Everything whose value is "did this line run at all": the Room database class, the Hilt
    // providers, the entities that need an emulator to be reached at all (LibraryEntity,
    // MediaProgressEntity -- unlike the three mirror entities above, nothing JVM-side ever
    // constructs these), `LibraryDao`, the Task 4/5 classes with no branch of their own
    // (LibraryEntity, NotConfiguredException, MirrorReplacement), and every class above that also
    // has its own BRANCH rule (including `BrowseDao`, whose own `require` branches are gated
    // above; it stays listed here too for its LINE ratio, the same dual-listing `LibraryRepository`
    // and `SubsonicSourceProvider` already have -- `ShuffleRepository` now too, 10/10 LINE).
    // No separate BRANCH entry for
    // LibraryDao/LibraryEntity/MediaProgressEntity/MirrorReplacement -- they contain no
    // author-written conditional, so a BRANCH rule would match only zero-total counters and pass
    // silently at every minimum through JaCoCo's isNaN branch.
    //
    // Task 6 adds five more, all instrumented-only for the same reason (Room/SQLite): `SyncEngine`
    // itself (dual-listed for LINE alongside its own BRANCH rule above -- originally 42/44, the
    // two misses both inside `catch (e: CancellationException) { throw e }`, never exercised
    // because nothing in the suite cancelled the engine's own coroutine; fix round 1's F-6 closed
    // that with `cancellationPropagatesRatherThanBecomingAFailure`, now 48/48);
    // `SyncWatermarkEntity` (5/5, a plain `data class` like the three mirror entities, but reached
    // only through `SyncWatermarkDao.store` -- nothing JVM-side constructs it, confirmed with the
    // instrumented `.ec` physically absent); `SyncWatermarkDao` (2/2, its own `store` is the only
    // author-written line, `read`/`clear`/`upsert` are Room-generated); `SyncState*` (the
    // wildcard for `Synced`/`Failed`, both 1/1 -- `UpToDate`/`ScanInProgress` are zero-counter
    // `data object`s that ride along the same way `SyncDecision`'s own sealed subtypes do above);
    // and, new in fix round 1, `EmptyLibraryListException` (2/2 -- the same shape as
    // `NotConfiguredException` alongside it, a typed exception with no branches of its own,
    // constructed by `LibraryRepository.refreshFromServer`'s F-1 guard and read back by both
    // `LibraryRepositoryTest` and `SyncEngineTest`).
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.NitrosonicDatabase",
        "io.github.helios57.nitrosonic.database.CredentialStore",
        "io.github.helios57.nitrosonic.database.CredentialStore*Companion",
        // Plan 7 Task 2, 19/19 LINE. Listed here rather than given a rule of its own for the
        // reason this rule exists: its value is "did this line run at all", and its branches are
        // gated separately above.
        "io.github.helios57.nitrosonic.database.KeystoreKeys",
        "io.github.helios57.nitrosonic.database.di.DataModule",
        "io.github.helios57.nitrosonic.database.entity.MediaProgressEntity",
        "io.github.helios57.nitrosonic.database.entity.LibraryEntity",
        "io.github.helios57.nitrosonic.database.entity.SyncWatermarkEntity",
        "io.github.helios57.nitrosonic.database.dao.LibraryDao",
        "io.github.helios57.nitrosonic.database.dao.BrowseDao",
        "io.github.helios57.nitrosonic.database.dao.MirrorReplacement",
        // The stored playlists. `PlaylistRepository` 43/45 -- the two are the rethrow of a
        // cancellation -- and every other one of these whole. It has no BRANCH rule: its decisions
        // are `PlaylistMapper`'s, and what is left measures 3/4 for want of an arm the compiler
        // emits and nothing takes. What its ratio cannot see is in `PlaylistRepositoryTest`: that
        // an answer asked for before a sign-out is not stored after it, and that one playlist which
        // cannot be read keeps what it had.
        "io.github.helios57.nitrosonic.database.PlaylistRepository",
        "io.github.helios57.nitrosonic.database.StoredPlaylists",
        "io.github.helios57.nitrosonic.database.dao.PlaylistDao",
        "io.github.helios57.nitrosonic.database.entity.Playlist*",
        "io.github.helios57.nitrosonic.database.dao.SyncWatermarkDao",
        "io.github.helios57.nitrosonic.database.LibraryRepository",
        "io.github.helios57.nitrosonic.database.SubsonicSourceProvider",
        "io.github.helios57.nitrosonic.database.BrowseRepository",
        "io.github.helios57.nitrosonic.database.ShuffleRepository",
        "io.github.helios57.nitrosonic.database.NotConfiguredException",
        "io.github.helios57.nitrosonic.database.EmptyLibraryListException",
        "io.github.helios57.nitrosonic.database.SyncEngine*",
        "io.github.helios57.nitrosonic.database.SyncState*",
      ),
      requiresInstrumentedData = true,
    ),
    // The Kotlin compiler's own output for `suspend` bodies and for `Flow.map`: the
    // `save$2`/`clear$2`/`CredentialStore$special$$inlined$map$1*` family, `LibraryRepository`'s
    // own `Flow.map` lambda (`LibraryRepository$special$$inlined$map$1*`) and its
    // `refreshFromServer`/`hasUnassignedLibraries` suspend continuations, and now
    // `BrowseRepository`'s four `Flow.map` lambdas (`artists`/`albums`/`albumsByArtist`/`songs`,
    // each compiling to its own `$$inlined$map$1`/`$1$2` pair) plus its `album`/`search`/
    // `coverArtUrl` suspend continuations. Measured 0.50-0.67 LINE across all three families
    // alike, floored at 0.50 -- a real number this run produced, not a round one.
    // `SubsonicSourceProvider*` rides along in the same rule: its own `current$1` continuation
    // carries no LINE counter of its own (0/0, JaCoCo's isNaN branch, see `warnVacuousFloors`'s
    // own doc for why that is not the same thing as "excluded"), so it costs nothing to include
    // and keeps this rule's reasoning -- "one rule for every suspend/Flow.map artefact in this
    // module" -- true without a second near-duplicate rule.
    //
    // `ShuffleRepository*` rides along too, for the same reason: `shuffle`'s own suspend
    // continuation (`ShuffleRepository$shuffle$1`) and `ShuffleRepository$Companion` (a bare
    // `const val`, so no getter and no counters at all -- unlike a plain `val` companion member)
    // both measure 0/0 LINE, JaCoCo's isNaN branch, not "excluded".
    //
    // Gated rather than excluded, and gated low rather than not at all. Excluding them the way
    // Room's `_Impl` and Hilt's generated types are excluded would be defensible, but those have
    // dedicated, stable name shapes; a pattern broad enough to catch every coroutine artefact
    // would also catch author-written nested classes, and this project would rather carry an
    // honest low floor than a silent hole. Leaving them ungated instead would make
    // `warnUngatedCoverage` print lines on every run forever, which is how a warning mechanism
    // dies.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.50"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.CredentialStore*",
        "io.github.helios57.nitrosonic.database.LibraryRepository*",
        "io.github.helios57.nitrosonic.database.SubsonicSourceProvider*",
        "io.github.helios57.nitrosonic.database.BrowseRepository*",
        "io.github.helios57.nitrosonic.database.ShuffleRepository*",
        // `observe`'s two `Flow.map` halves at 1/2 and 2/3, and the coroutines `refresh` starts.
        "io.github.helios57.nitrosonic.database.PlaylistRepository*",
        // Plan 4 Task 4. `AudiobookRepository`'s two `Flow.map` lambdas -- `observeSettings` and
        // `observeAudiobookItems` -- are the same artefact as `BrowseRepository`'s four above and
        // belong to the same rule. Narrow on purpose: the class itself, its companion and its
        // `combine` lambda are gated at 0.90 by the Plan 4 Task 4 rules below, and that rule
        // excludes exactly this glob so the two rules cannot both claim a class.
        "io.github.helios57.nitrosonic.database.AudiobookRepository*inlined*",
      ),
      excludes = listOf(
        "io.github.helios57.nitrosonic.database.CredentialStore",
        "io.github.helios57.nitrosonic.database.CredentialStore*Companion",
        "io.github.helios57.nitrosonic.database.LibraryRepository",
        "io.github.helios57.nitrosonic.database.SubsonicSourceProvider",
        "io.github.helios57.nitrosonic.database.BrowseRepository",
        "io.github.helios57.nitrosonic.database.ShuffleRepository",
        "io.github.helios57.nitrosonic.database.PlaylistRepository",
      ),
      requiresInstrumentedData = true,
    ),
    // Plan 6 Task 2. `RendererStore`, the remembered-speaker store, measured **8/8 BRANCH** and
    // **15/15 LINE** against a real DataStore file on the emulator. Four of those branches decide
    // whether a record on disk is usable at all -- `decode`'s `parts.size != 3` and `forget`'s
    // `decode(it)?.udn` safe call, plus `load`/`forget`'s `orEmpty()` on an absent key -- and
    // every one was closed by a test that writes the raw preference set by hand
    // (`aRecordThatIsNotAWholeTripleIsSkippedAndItsNeighboursAreKept`,
    // `forgettingWorksAlongsideARecordThatCannotBeDecoded`,
    // `forgettingFromAStoreThatWasNeverWrittenIsHarmless`).
    //
    // The other four arrived in Task 2's fix round: `encode` now refuses a record whose UDN or
    // description URL contains the separator, instead of assuming neither can. Both operands of
    // that `||` are observed both ways by one test with three records --
    // `aUdnOrUrlContainingTheSeparatorIsRefusedRatherThanShiftingTheFieldsAfterIt` -- because a
    // guard that only ever refuses is a store that remembers nothing. Was 4/4 and 14/14.
    //
    // `requiresInstrumentedData` because DataStore is an Android type: there is no JVM tier for
    // this class at all, and every number above came from `connectedDebugAndroidTest`.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.database.RendererStore"),
      requiresInstrumentedData = true,
    ),
    // The same class's LINE, and its coroutine artefacts, at the full 0.90 rather than at the
    // 0.50 the rule above this one carries for `CredentialStore`'s and `BrowseRepository`'s --
    // because these measure 1.0000 and there is no reason to gate them lower than they are.
    // `RendererStore$remember$2` (1/1) and `RendererStore$forget$2` (5/5) are the `dataStore.edit`
    // lambda bodies; `$load$1`/`$remember$1`/`$forget$1` are suspend continuations carrying no
    // LINE counter at all (0/0, JaCoCo's isNaN pass, which is not the same as excluded).
    //
    // Their BRANCH is deliberately not gated: `remember$2` measures 1/2 and `forget$2` 5/6, and
    // in both cases the missing branch is the coroutine state machine's own `label` check, whose
    // other arm throws `IllegalStateException("call to 'resume' before 'invoke' with coroutine")`
    // and is unreachable by construction. That is the same "gating the compiler" argument this
    // table already makes about Compose codegen.
    //
    // `CastPreferences` rides along: a `@Qualifier` annotation class with no counters of any kind,
    // included so `warnUngatedClasses` never has to mention it.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.RendererStore*",
        "io.github.helios57.nitrosonic.database.CastPreferences",
      ),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 5 Task 4: the browse tree's data layer ------------------------------------------
    // `BrowseTreeRepository` 173/180 = 0.9611 BRANCH, instrumented. The seven missing are a list that
    // turns out empty between two reads of the mirror, and arms of its suspending bodies.
    //
    // BRANCH and not LINE, and this is the module's most branch-shaped code: `BrowseTreeRepository`
    // is two exhaustive `when`s over a sealed `BrowseId` plus a `?.let` per lookup, and **every one
    // of those null arms is a different answer a car renders differently** -- "this is not a folder"
    // rather than "this folder is empty". A LINE floor over it is satisfied by a tree that answers
    // every unknown id with an empty list. Some of its arms were found by reading this report rather than by reasoning: an unknown library,
    // an unknown album, an unknown artist, an audiobook-only install, a cover-art URL that throws,
    // and the root's own `node` arm. All are now driven by `BrowseTreeBrowserTest`.
    //
    // `requiresInstrumentedData` because Room needs a device, and because the execution data comes
    // from `:core:media`'s connected suite rather than this module's own -- `Jacoco.kt`'s
    // `mergedExecutionData` globs every project's `.ec`, which is the mechanism that lets a browse
    // stack assembled in `:core:media`'s androidTest gate `:core:database`'s classes.
    //
    // **`MirrorBookshelf` and `BookProgress` are Plan 4 Task 4's to delete or reconcile** -- see
    // `Bookshelf`'s own provenance note. Whoever does that owns re-measuring this entry rather than
    // carrying the numbers forward.
    //
    // Falsified by moving `:core:media`'s connected `.ec` aside: all three fired on BRANCH at
    // **0.00**, BUILD FAILED. On LINE the residuals are **not** zero and are recorded as measured --
    // `BrowseTreeRepository` 0.09 and `MirrorBookshelf` 0.15 -- because `:app`'s device journey
    // starts the real service, which builds these objects through Hilt even though it never browses.
    // Constructor lines are not coverage of a browse decision, and the LINE rule below fires on both
    // of them anyway; the point of writing the numbers down is that "0.00" would have been false.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        // `MirrorBookshelf` and `BookProgress` were removed from this rule by Plan 4 Task 4 -- not
        // narrowed away, **deleted from the tree**. `AudiobookRepository` answers `Bookshelf` now
        // and is gated by the Plan 4 Task 4 rules below rather than folded in here, because its
        // execution data comes from two connected suites and this rule's recorded falsification is
        // about one. Whoever re-measures either must re-measure both.
        "io.github.helios57.nitrosonic.database.BrowseTreeRepository",
      ),
      requiresInstrumentedData = true,
    ),
    // The same three classes' LINE -- 55/55, 32/32 and 16/16 -- plus `BookPosition` 4/4, which
    // carries **zero BRANCH counters** (JaCoCo's Kotlin data-class filter removes the generated
    // `equals`/`hashCode`/`copy` entirely) and so needs a rule on the counter it actually has. It is
    // listed by name rather than folded in as `Book*`, because a BRANCH rule over a set containing
    // a branchless class gates the branchless one at nothing.
    //
    // The `$children$1`/`$node$1`/`$books$1` suspend continuations these patterns do not name carry
    // zero counters of either kind, so `warnUngatedClasses` skips them and no rule could gate them
    // -- the standing exception this table records for every `$Companion`.
    //
    // Falsified with the same `.ec` moved aside -- all four fired, BUILD FAILED, at
    // `BrowseTreeRepository` 0.09, `MirrorBookshelf` 0.15, `BookProgress` 0.00 and `BookPosition`
    // 0.00. See the BRANCH rule above for why two of those are not zero.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.BrowseTreeRepository",
        // Plan 5 Task 5 put `startIndexOf` on the companion, which gave it a LINE counter and so
        // took it out of the standing `$Companion` exception above -- that exception is for
        // companions carrying **zero** counters, which `warnUngatedClasses` skips because no rule
        // could gate them. This one measured `line 1/1` and warned on every `check` until it was
        // named here.
        //
        // The trailing `*`, not an escaped `$`: `wildcardToRegex` turns this into
        // `\QBrowseTreeRepository\E.*`, which is how `BrowseSelection*` and `BrowseSurface*`
        // already reach their companions. An entry written as `BrowseTreeRepository$Companion`
        // matches nothing and leaves the warning in place -- measured, because I wrote it that way
        // first and the warning did not move.
        "io.github.helios57.nitrosonic.database.BrowseTreeRepository*",
        // Plan 4 Task 4 deleted `MirrorBookshelf`, `BookProgress` and `BookPosition`; see the
        // BRANCH rule above and the Plan 4 Task 4 rules below.
      ),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 4 Task 2: the audiobook schema and the first Room migration --------------------
    // Measured 1.0000 LINE on all six, from a merged JVM + instrumented report after a full
    // `:core:database:connectedDebugAndroidTest` (149 tests): `MigrationsKt` 1/1,
    // `MigrationsKt$MIGRATION_6_7$1` 9/9, `ChapterDao` 9/9, `BookSettingsEntity` 5/5,
    // `ChapterEntity` 7/7, `ChapterScanEntity` 5/5.
    //
    // **LINE and not BRANCH, and that is a measurement rather than a preference.** Not one of these
    // classes carries a BRANCH counter at all: `ChapterDao.store` is three statements in a fixed
    // order with no conditional, `migrate` is four `execSQL` calls, and the three entities are
    // plain `data class`es. A BRANCH rule over them would match only zero-total counters, which
    // JaCoCo scores NaN and reports as "no violation" at every minimum -- the vacuous-floor shape
    // `warnVacuousFloors` exists to name. What LINE *can* see here is the thing that matters:
    // whether `migrate` ran at all, and whether the ordering inside `store` was executed rather
    // than merely compiled.
    //
    // `MigrationsKt*` rather than the two names: the file-level `val` compiles to `MigrationsKt`
    // (its getter) and the anonymous `object : Migration` to `MigrationsKt$MIGRATION_6_7$1`, and
    // the second is where the SQL actually lives. `ChapterDao*` likewise -- `ChapterDao$store$1`
    // is the suspend continuation and carries no counter of either kind, so it rides for free.
    //
    // `requiresInstrumentedData` because Room needs real SQLite: with the emulator's `.ec` absent
    // every one of these is 0 lines, and `MIGRATION_6_7` in particular can only be *executed* by a
    // migration test on a device.
    //
    // **Falsified in both halves, by withholding classes and re-running the connected suite --
    // and the second half is the "a recorded falsification goes stale when a second caller
    // appears" trap, caught here by running it rather than reasoning about it.**
    //
    //   * Withhold `MigrationTest` (139 of 149 tests run): `MigrationsKt$MIGRATION_6_7$1` falls to
    //     **1/9 = 0.1111**, BUILD FAILED. The 1 is the `object`'s own constructor, which
    //     `addMigrations` executes; the 8 are `migrate`'s body, which nothing else on this tier
    //     runs. `ChapterDao` and all three entities stayed at 1.0000 through it.
    //   * Withhold `ChapterDaoTest` ALONE and this floor stays **green**: `DataModuleTest`'s
    //     `theProvidedChapterDaoWorks` is a second caller and covers the same nine lines. It takes
    //     withholding **both** (130 of 149) to fire -- `ChapterDao` **1/9 = 0.1111**,
    //     `ChapterEntity` **0/7**, `ChapterScanEntity` **0/5**, BUILD FAILED.
    //   * `BookSettingsEntity` has two callers of its own (`MigrationTest` and
    //     `BookSettingsDaoTest`) and stayed at 5/5 through both runs above. It is gated here and is
    //     honestly the weakest member of this rule: no pair of withheld classes tried so far moves
    //     it. Do not read the two bullets above as covering it.
    //
    // Re-run these when you touch this floor. Do not copy them forward -- the ChapterDao bullet is
    // this table's own live example of why.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.MigrationsKt*",
        "io.github.helios57.nitrosonic.database.dao.ChapterDao*",
        "io.github.helios57.nitrosonic.database.entity.BookSettingsEntity",
        "io.github.helios57.nitrosonic.database.entity.ChapterEntity",
        "io.github.helios57.nitrosonic.database.entity.ChapterScanEntity",
      ),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 4 Task 4: what a book is, the shelf order, and the settings write ---------------
    // The shelf's arithmetic and its order are a plain Kotlin object over plain data classes, so
    // they are gated from **JVM data alone** -- no `requiresInstrumentedData`, and that is the
    // point: a three-key comparator with two direction flips is exactly the code that is wrong at
    // one boundary, and an emulator round trip per mutation is the wrong price for finding out.
    //
    // Measured from the JVM tier with the instrumented `.ec` absent, 2026-12-22:
    // `BookSummaries` BRANCH **32/32 = 1.0000**, LINE **57/57**. It once read 39/40; the one
    // missed branch was `resumePoint`'s second `?: return null`, unreachable because
    // `currentFileIndex` only ever names a file that has a row -- **deleted rather than covered**,
    // the same call `BrowseText`'s own entry above records for its unreachable `max(0L, ..)`, and
    // the file says so at the line.
    //
    // `BookSummaries*` reaches the four comparator classes Kotlin emits for `order`'s
    // `compareBy`/`thenByDescending`/`thenBy`/`thenBy` chain: `$order$$inlined$thenByDescending$1`,
    // `$order$$inlined$thenBy$1` and `$order$$inlined$thenBy$2` at **2/2 BRANCH and 2/2 LINE each**
    // -- the tie-breaks that keep the shelf from reordering itself between two identical reads --
    // and `$order$$inlined$compareBy$1`, which carries **no BRANCH counter at all** and is gated by
    // the LINE rule below (1/1) rather than vacuously by this one.
    //
    // **Falsified by running it, twice, and the first half is a near-miss worth keeping:**
    //   * Withholding `the shelf is continue-listening first, then unstarted alphabetically, then
    //     finished` ALONE leaves this floor **green at 38/38** -- the five smaller order tests
    //     still take every arm between them. A reader who withholds the headline test and sees
    //     green has learned nothing, which is why this bullet is here.
    //   * Withholding the whole `---- order ----` section (6 tests, 19 of 25 left) fires it:
    //     `BookSummaries` BRANCH **34/38 = 0.8947**, LINE **42/53 = 0.7925**, and all three
    //     `thenBy*`/`thenByDescending*` classes at **0/2 BRANCH**, BUILD FAILED.
    // Re-run these when you touch this floor rather than copying them forward.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.BookSummaries",
        "io.github.helios57.nitrosonic.database.BookSummaries*",
      ),
    ),
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.BookSummaries",
        "io.github.helios57.nitrosonic.database.BookSummaries*",
      ),
    ),
    // `AudiobookRepository` itself needs Room, so its floors are instrumented -- and its execution
    // data comes from **two** connected suites: `:core:database`'s own `AudiobookRepositoryTest`
    // and `:core:media`'s browse suite, which drives it through the `Bookshelf` binding it took
    // over from `MirrorBookshelf`. That is the "a recorded falsification goes stale when a second
    // caller appears" shape from the start, so it is recorded as such rather than discovered later.
    //
    // Measured over a merged JVM + instrumented report, after a full `:core:database`
    // connected suite (177 tests) and `:core:media`'s browse suite (66):
    // `AudiobookRepository` BRANCH **35/36 = 0.9722**, LINE **86/86** (re-measured 2026-12-22); `$Companion` BRANCH **4/4**,
    // LINE 2/2; `dao.AudiobookItemRow` LINE **6/6**.
    //
    // The one missed branch is `setSkipSilence`'s, and it is the coroutine state machine's own
    // `label` check -- measured per method, `setSkipSilence` BRANCH 3/4 while both arms of its
    // `existing?.speed ?: DEFAULT_SPEED` are driven by two different tests. That other arm throws
    // `IllegalStateException("call to 'resume' before 'invoke' with coroutine")` and is unreachable
    // by construction, which is the same "gating the compiler" case the `RendererStore*` entry above
    // already records.
    //
    // `AudiobookRepository*` reaches `$Companion` (`bookIdOf`'s two `?:`) and would reach
    // `$bookshelf$1` and `$booksWithFiles$1`; those are excluded, and the second is gated by its own
    // rule below, for the reason that rule gives. Every other `AudiobookRepository$*` class carries no BRANCH counter, which JaCoCo
    // scores NaN and reports as no violation.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.AudiobookRepository",
        "io.github.helios57.nitrosonic.database.AudiobookRepository*",
      ),
      excludes = listOf(
        "io.github.helios57.nitrosonic.database.AudiobookRepository*bookshelf*",
        "io.github.helios57.nitrosonic.database.AudiobookRepository*booksWithFiles*",
      ),
      requiresInstrumentedData = true,
    ),
    // `$booksWithFiles$1` -- the `combine` transform that groups the files, split out of
    // `$bookshelf$1` so a progress tick does not regroup the library. What is left in `$bookshelf$1`
    // is 1/2 BRANCH, the `label` arm alone, so no BRANCH rule names it; the LINE rule below does.
    //
    // It measures **5/6 = 0.8333 BRANCH**, 3/3 LINE, and
    // 0.90 is therefore unreachable for it: it is a `suspend` lambda, so one of its six branches is
    // that same unreachable `label` arm. `RendererStore`'s entry above leaves exactly this shape
    // **ungated** on BRANCH; this rule gates it at the number it can actually reach instead, which
    // is the "an honest low floor rather than a silent hole" call this table makes elsewhere.
    //
    // It is not vacuous: its other four branches are `filesByBook[album.id].orEmpty()` and
    // `songs.groupBy { it.albumId ?: it.id }`, i.e. "a book whose files have not synced yet" and "a
    // loose file is its own book", each driven by a test written for it
    // (`anAlbumWhoseFilesHaveNotSyncedYetIsStillABook`, `aLooseAudiobookFileIsItsOwnBookInTheItemMap`).
    // Losing either takes this to 4/6 = 0.6667 and fires.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.80"),
      includes = listOf("io.github.helios57.nitrosonic.database.AudiobookRepository*booksWithFiles*"),
      requiresInstrumentedData = true,
    ),
    // The same classes' LINE -- `AudiobookRepository` **86/86**, `$Companion` **2/2**,
    // `$bookshelf$1` **5/5**, `$booksWithFiles$1` **3/3**, `dao.AudiobookItemRow` **6/6** -- **excluding the `Flow.map`
    // artefacts**, which this module already gates at 0.50 in the rule above alongside
    // `BrowseRepository`'s and `LibraryRepository`'s. That exclusion is a measurement, not a
    // preference: `$observeSettings$$inlined$map$1` and `$observeAudiobookItems$$inlined$map$1` both
    // read **2/3 = 0.6667** with every one of their collectors driven, exactly the 0.50-0.67 band
    // the other four `$$inlined$map$1` families in this module sit in. Excluded by glob rather than
    // left out of `includes`, because `AudiobookRepository*` is what reaches `$Companion` and
    // `$bookshelf$1` and a narrower include would drop those too.
    //
    // `AudiobookItemRow` is `BookPosition`'s shape exactly: a `data class` whose generated
    // `equals`/`hashCode`/`copy` JaCoCo's Kotlin filter removes entirely, leaving **1 LINE and zero
    // BRANCH**. Listed by name for that reason -- a BRANCH rule over it would gate nothing.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.database.AudiobookRepository",
        "io.github.helios57.nitrosonic.database.AudiobookRepository*",
        "io.github.helios57.nitrosonic.database.dao.AudiobookItemRow",
      ),
      excludes = listOf("io.github.helios57.nitrosonic.database.AudiobookRepository*inlined*"),
      requiresInstrumentedData = true,
    ),
  ),
  // `:core:media`. Every rule here is `"CLASS"`-element, and the split across the two tiers is the
  // point: the *decision* about a 429 is a plain object the fast tier can hold to a floor, and
  // everything Media3 or OkHttp touches is only reachable on a device. Re-measure in Task 10, once
  // the service, the queue and the progress writer are in. (The count of rules is deliberately not
  // written down. It said "Four" from Task 2 until Task 3's fix round, through three tasks that
  // each added rules -- the same staleness `ci/mutation-probes.sh`'s header describes about its
  // own probe count, and the same remedy: do not carry a number nothing derives.)
  //
  // Every class this module compiles that carries a counter at all is matched by exactly one rule
  // below; the only classes left over are `NitrosonicDataSourceFactory$Companion`,
  // `NavidromeLoadErrorHandlingPolicy$Companion`, `QueueRepository$Companion`,
  // `QueueRepository$mediaItems$1`, the `ResumePolicy` interface and the `@Qualifier` annotation
  // class `io.github.helios57.nitrosonic.media.di.MediaHttpClient`, every one of which measures zero branches *and*
  // zero lines, so [UngatedClassChecker.warnUngatedClasses] skips them and no rule can gate them
  // anyway. (`MediaHttpClient` was named only inside one rule's own comment before this round,
  // which is the wrong place for it: this paragraph is the list a reader checks.)
  // Dagger's `NavidromeLoadErrorHandlingPolicy_Factory$InstanceHolder` -- the holder it emits for
  // a *scoped, no-argument* `@Inject` constructor -- was in this report until
  // `generatedCodeExcludes` (`Jacoco.kt`) grew the pattern for that shape; see its own note.
  // **THIS MODULE'S EMULATOR-TIER COVERAGE GATE WAS RED ON MASTER, AND IS FIXED AS OF THIS ENTRY.**
  // Measured 2026-09-01 on `184470e` -- a clean checkout, `:core:media:connectedDebugAndroidTest`
  // 353/353 and `:app:connectedDebugAndroidTest` 61/61 -- `jacocoTestCoverageVerification` evaluated
  // all 58 floors and violated five. What each one turned out to be, and what was done about it:
  //
  //   ProgressWriter                          BRANCH 26/30 -> 30/30    test written
  //   ResumptionQueue                         BRANCH  6/8  ->  7/8     test written, floor -> 0.87
  //   NitrosonicLibraryCallback$onSetMediaItems$2 LINE   10/12 -> 12/12    test written
  //   AudiobookSnapshot$start$1               LINE    6/7  (unchanged) ceiling, floor -> 0.85
  //   AudiobookSnapshot$start$1$1             BRANCH  1/2  (unchanged) ceiling, floor -> 0.50
  //
  // **Three of the five were missing tests, not floors that wanted lowering**, and two of those
  // three were guarding real behaviour nothing had ever exercised: `ProgressWriter.attach`'s
  // not-yet-started arms, and `ResumptionQueue`'s *"do not carry on with a finished book"* filter,
  // which had never once rejected a book (see that rule -- the test named for it passes on the
  // shelf's ordering instead). The remaining two are single synthetic arms the Kotlin compiler
  // emits and nothing can reach; each is quoted as bytecode at its own rule, and each floor is set
  // to the measured ceiling rather than to a round number below it.
  //
  // **How it got here is the part worth reading, because it is this repository's own defining
  // defect wearing the gate's own clothes.** `./gradlew check` does not evaluate a
  // `requiresInstrumentedData` floor at all -- it says so out loud, in `jacocoJvmCoverageVerification`'s
  // own notice -- and the only thing that does is the emulator job. So these floors failed for
  // weeks while every gate a developer runs locally stayed green, and the drift was visible in the
  // comments without running anything: the `ProgressWriter` rule recorded "16/16 = 1.0000 BRANCH"
  // for a class that had grown to **30** branches. The classes grew, the recorded measurements did
  // not, and the tier that would have said so runs nowhere but CI.
  //
  // The cheap habit that would have caught it, and the one to keep: when a task adds a method to a
  // class that carries a floor, re-measure the floor's comment in the same task. It is one report
  // read, and it is the only thing standing between this table and a gate nobody can trust.
  ":core:media" to listOf(
    // 8/8 and 6/6 on the JVM tier, 2026-12-22.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.LastCoverUrl",
        "io.github.helios57.nitrosonic.media.Repeat.Companion",
      ),
    ),
    // What survives a restart (the queue, the place in it, the covers) and the small pieces beside it, on
    // the JVM tier, 2026-12-22: `SavedQueueCodec` 84/84, `CoverFiles` 20/20. `QueueKeeper` itself needs a player.
    // `QueueStore` read 23/25 and 24/25 on one tree: whether `withContext` suspends or returns at once is a race,
    // and the closing brace after it counts only when it suspends. Hence 0.90 and not 0.95.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.CoverFiles",
        "io.github.helios57.nitrosonic.media.LastCoverUrl",
        "io.github.helios57.nitrosonic.media.LastCoverUrl.Made",
        "io.github.helios57.nitrosonic.media.PlayingTicksKt",
        "io.github.helios57.nitrosonic.media.PlayingTicksKt.*",
        "io.github.helios57.nitrosonic.media.QueueStore",
        "io.github.helios57.nitrosonic.media.Repeat",
        "io.github.helios57.nitrosonic.media.SavedPlace",
        "io.github.helios57.nitrosonic.media.SavedQueue",
        "io.github.helios57.nitrosonic.media.SavedQueueCodec",
      ),
    ),
    // 5/6, 11/14 and 89/120 on the JVM tier, 2026-12-22. Most of what the codec misses is the absent arm of a field
    // that is written only when the song has it.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.70"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.CoverFiles",
        "io.github.helios57.nitrosonic.media.QueueStore",
        "io.github.helios57.nitrosonic.media.SavedQueueCodec",
      ),
    ),
    // `QueueEditor` -- the class that actually edits the media session's timeline, and until
    // 2026-09-06 the one part of the play-queue feature no test on any tier reached. Its three
    // neighbours were all floored and all green while this read **0/22 BRANCH and 8/41 LINE**:
    // `QueueSnapshotKt` proves the index guards as pure functions, `QueueViewModel` the mapping,
    // `QueueScreen` the screen against a recording fake. None of them calls `addMediaItems`,
    // `moveMediaItem`, `removeMediaItem` or `seekToDefaultPosition`, so an `enqueue` that appended
    // nothing would have left every one of them green. `QueueJourneyTest` (`:app`) now drives all
    // five edits against the real session.
    //
    // MEASURED 11/22 = 0.5000 BRANCH, 38/41 = 0.9268 LINE.
    //
    // Since 2026-12-22 the class also clears, undoes and shuffles, and `QueueEditorTest` drives those
    // three and `remove` in this module: 20/48 BRANCH and 55/89 LINE from it alone. The figures above
    // and the stashing below are from before that, and are to be taken again with `:app`'s data in.
    //
    // FALSIFIED by stashing `:app`'s `.ec` and re-running the report on the identical tree:
    // **0/22 and 0/41**, both floors red. So this is entirely held by the `:app` device tier, which
    // is why `requiresInstrumentedData` is set on both -- and it is held by that one journey
    // specifically, measured rather than assumed: before it existed the full 69-test `:app` suite
    // was green over 0/22 BRANCH and 8/41 LINE (construction and injection, nothing else).
    //
    // 0.50 BRANCH is the honest number, not a low bar. Every one of the eleven missed branches is
    // a guard *refusing* -- `songs.isEmpty()`, `wasEmpty`, and the three `canRemoveFrom`/
    // `canMoveWithin` rejections -- and a journey that drives the real screen cannot make an
    // illegal edit: there is no button for "remove row 97". Those refusals are held on the fast
    // tier by `QueueSnapshotTest`, over the same predicates, which is the right place for them.
    // Raising this floor would ask the device tier to prove something the device cannot do.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.50"),
      includes = listOf("io.github.helios57.nitrosonic.media.QueueEditor"),
      requiresInstrumentedData = true,
    ),
    // The three missed lines are the closing braces of `remove`, `move` and `jumpTo` -- the
    // `return@onController` and lambda-epilogue artefacts this repository has met before at
    // `CoverArtCacheKeyKt` and `SetupFailureReasonKt`. 38/41 is the ceiling, so 0.92 is one line of
    // slack and not a rounded-down guess.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.92"),
      includes = listOf("io.github.helios57.nitrosonic.media.QueueEditor"),
      requiresInstrumentedData = true,
    ),
    // `ArtworkUri` -- the object that keeps a non-expiring Subsonic password equivalent off the
    // platform media session, and until 2026-09-05 a class no floor reached. `MediaItems.of` used
    // to put `SubsonicClient.coverArtUrl`'s `u`/`s`/`t` on every item's `artworkUri`, which any app
    // with notification-listener access can read; it now carries `nitrosonic-art:<coverArtId>` and
    // `NitrosonicBitmapLoader` resolves that in-process. Both halves of the round trip are this object.
    //
    // BRANCH, CLASS element, and **`requiresInstrumentedData` is deliberately absent -- measured,
    // not assumed.** With every module's connected `.ec` moved aside and the report re-run from
    // JVM data alone, this class reads **19/20 = 0.9500: byte-identical to the merged number**. The
    // device suites do exercise it (14/20 by themselves, see the falsification below), but they add
    // nothing the fast tier does not already have, so this floor is enforceable without an emulator
    // and belongs on the tier that runs on every push.
    //
    // MEASURED 19/20 = 0.9500 BRANCH, 4/4 LINE. Floored at 0.90: the one missed branch is
    // unreachable rather than untested, and 0.95 with a single unreachable counter is a floor with
    // no margin. That branch is the `?.` on `ArtworkUri.kt:70` -- the last link of
    // `coverArtIdOf`'s chain, whose receiver is `removePrefix`'s **non-null** `String`, so the null
    // arm cannot be taken. Same shape as `CoverArtCacheKeyKt` and `SetupFailureReasonKt`; check for
    // one before reading a floor a branch short as a missing test.
    //
    // FALSIFIED: `@Disabled` on the whole `ArtworkUriTest` (5 tests) -> **14/20 = 0.7000**, red.
    // The 14 that survive are what `MediaItemsTest`, `QueueRepositoryTest` and
    // `PlatformSessionCredentialTest` reach on their way past; the five this floor defends are
    // `coverArtIdOf` refusing a plain `http` URL, refusing rubbish, refusing a bare scheme with no
    // id, and `of` answering null for a blank id. Those are the refusals -- the half that decides
    // what `NitrosonicBitmapLoader` hands to its delegate instead of fetching with credentials.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.ArtworkUri"),
    ),
    // `PlaybackFailure` -- which of four sentences a listener is shown when playback stops.
    //
    // BRANCH, CLASS element, from **JVM data alone**: `PlaybackFailure.of` takes an `Int?` error
    // code rather than a `PlaybackException`, precisely so the fast tier can hold it (see that
    // function's own note on the `SystemClock` call that makes the exception unconstructable off a
    // device). `requiresInstrumentedData` is deliberately absent.
    //
    // MEASURED on this tree: `PlaybackFailure` 4/4 = 1.0000, `PlaybackFailure$Companion` 19/20 =
    // 0.9500, combined 23/24 = 0.9583. Floored at 0.90 rather than 0.95 because the companion sits
    // exactly on 0.95 and a floor with zero margin fails on an unrelated line moving.
    //
    // The one missed branch is unreachable rather than untested: `in IO_RANGE` on an `Int?` subject
    // resolves to `IntRange.contains(element: Int?)`, whose own null check cannot be reached --
    // the `null ->` arm above it has already matched. Same shape as `CoverArtCacheKeyKt`'s.
    //
    // FALSIFIED, and the **first attempt did not move it**, which is worth more than the one that
    // did:
    //   - `@Disabled` on `a server that answered and refused is a server problem, not a network
    //     one` -> **still 23/24**. A `when` chain's equality checks execute for every input, so
    //     branch coverage cannot see which arm was *taken*: delete the named-constant arm entirely
    //     and `ERROR_CODE_IO_BAD_HTTP_STATUS` silently falls through to `in IO_RANGE` -> Connection
    //     ("Couldn't reach your server" for a wrong password) with this number unchanged. That
    //     test is defended by no floor and has to be kept for its own sake.
    //   - `@Disabled` on both `a container that could not be parsed is unplayable` and `a decoder
    //     that failed is unplayable` -> **19/24 = 0.7917** combined, and 15/20 = 0.7500 for the
    //     companion alone. Red. Those two are the only inputs that take the true side of
    //     `in PARSING_AND_DECODING_RANGE`.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.PlaybackFailure",
        "io.github.helios57.nitrosonic.media.PlaybackFailure*",
      ),
    ),
    // 15/16 = 0.9375 BRANCH from **JVM data alone** -- `StreamRetryPolicyTest`, ten tests, no
    // emulator. Confirmed by deleting the instrumented `.ec` and running
    // `jacocoJvmCoverageVerification`, which is what `requiresInstrumentedData = false` claims
    // here. That is the whole reason `StreamRetryPolicy` exists as a separate type from the Media3
    // adapter: the branch that decides whether a 429 kills playback is gated by the fast tier.
    //
    // The one missed branch is unreachable and stays in the denominator honestly: the `?.` the
    // compiler emits after `String.trim()` in
    // `retryAfterHeader?.trim()?.toLongOrNull()?.takeIf { .. }` can never take its null path,
    // because `trim()` returns a non-null `String`. 0.90 leaves that single dead branch of room
    // and no more -- one genuinely-uncovered branch takes this to 15/17 = 0.88 and fails. Watched
    // failing at a minimum of 0.95: "branches covered ratio is 0.93, but expected minimum is
    // 0.95", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.StreamRetryPolicy"),
    ),
    // **14/14 = 1.0000 LINE, also JVM-only** (`MediaModuleTest`) -- measured on master after the
    // merge, not carried forward from either lane. This one number has now been wrong twice in a
    // day, both times for the same reason, which is why it is worth the paragraph:
    //
    //   * it read 4/4 until Plan 6 Task 9 added the cast-handover bindings and re-measured 15/15;
    //   * 15 was already stale when it was written, because Plan 4 Task 4 moved `provideClock`
    //     down into `:core:database`'s `DataModule` with its consumer -- in a **different lane**,
    //     merging hours later. Neither lane was wrong about the tree it could see.
    //
    // A floor comment is a measurement with a timestamp, and two lanes editing one object make the
    // timestamp the only interesting part. The 1.00 minimum is what actually gates; the count is
    // here so a reader can tell whether it still describes the object in front of them.
    //
    // LINE and not BRANCH because `MediaModule` has **no branches at all** -- a BRANCH rule over it
    // would match a class with zero counters of its own kind, which JaCoCo scores `NaN` and reports
    // as "no violation" at every minimum. That is the vacuous-floor shape this table's own doc
    // describes, and `warnVacuousFloors` would have said so on every run.
    //
    // Gating it matters more than fifteen lines suggests, and now for two reasons. Four of them are
    // the media layer's timeout policy, whose decision is *not* setting a `callTimeout` -- a limit
    // that would cut off any track longer than the cap. Three more are the resume-policy binding
    // the cast handover rests on: `NitroPlayerFactory` must be handed the **decorator**, and a graph
    // where it is handed the undecorated policy instead compiles, runs, and loses a listener's
    // place on every handover back. `MediaModuleTest` asserts that shape by reflection because
    // there is no other way to fail it. Watched failing with that test moved aside: 0/15.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.di.MediaModule"),
    ),
    // 6/6 = 1.0000 BRANCH, instrumented. `NavidromeLoadErrorHandlingPolicy` is the adapter between
    // Media3's `LoadErrorInfo` and the decision above, and its branches are the passthrough:
    // is-an-`InvalidResponseCodeException`, and did the policy have an opinion. Both are driven by
    // `NavidromeLoadErrorHandlingPolicyTest`, on a device, because every input type in that
    // signature is a Media3 or Android type (`DataSpec` holds an `android.net.Uri`) and this
    // project has no Robolectric.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.NavidromeLoadErrorHandlingPolicy"),
      requiresInstrumentedData = true,
    ),
    // 11/11, 14/14, 16/16 and 2/2 = 1.0000 LINE, instrumented. `NitrosonicDataSourceFactory` carries
    // no branches, so LINE is the only counter that can gate it at all -- same argument as
    // `MediaModule` above, reached from the other tier. `NavidromeLoadErrorHandlingPolicy` rides
    // here as well as carrying its own BRANCH rule: its `getRetryDelayMsFor` body is the module's
    // one place where a line can be added that adds no branch.
    //
    // `RequestedUriDataSource*` joined in Task 3's fix round -- the wrapper that stops a redirect
    // target reaching `exo_redir`, and its `Factory`. The pattern covers both classes and both are
    // branchless by construction: `getUri()` returns the requested URI unconditionally rather than
    // falling back to the delegate's, which is one fewer branch *and* an unconditional guarantee
    // instead of a stateful one. Ten forwarding methods is ten chances to forget one, and Media3
    // ships no `ForwardingDataSource` to inherit from, so
    // `MediaCacheTest.theUpstreamWrapperAnswersTheRequestedUriAndForwardsEverythingElse` drives
    // every one of them through a hand-written recording delegate -- which is what takes it to
    // 16/16 rather than the 6-of-10 an end-to-end playback alone reaches.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.NitrosonicDataSourceFactory",
        "io.github.helios57.nitrosonic.media.NavidromeLoadErrorHandlingPolicy",
        "io.github.helios57.nitrosonic.media.RequestedUriDataSource*",
      ),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 3 Task 4: the queue, and the two classes that turn it into MediaItems -----------
    // 10/10 = 1.0000 BRANCH from **JVM data alone** -- `PlaybackQueueTest`, six tests, no
    // emulator. Measured by deleting the connected run's `.ec` and re-reporting, which is what
    // `requiresInstrumentedData = false` claims here; the ten branches are the two `require`s in
    // `init` (`isNotEmpty`, and `startIndex in songs.indices`, which the compiler emits as a range
    // check with several arms), and every one of them is driven by a test that asserts the
    // resulting *message*, not merely that something was thrown.
    //
    // Falsified the other way round, because a floor measuring exactly 1.0000 cannot be falsified
    // by raising its minimum: JaCoCo validates `minimum` *before* comparing anything, so 1.01
    // fails with "Rule violated for class io.github.helios57.nitrosonic.media.PlaybackQueue: given minimum ratio is
    // 1.01, but must be between 0.0 and 1.0" -- measured here, and the identical message
    // zero-coverage code would produce, which proves nothing about any test. Watched failing with
    // `PlaybackQueueTest` moved aside instead: "Rule violated for class
    // io.github.helios57.nitrosonic.media.PlaybackQueue: branches covered ratio is 0.00, but expected minimum is
    // 0.90", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackQueue"),
    ),
    // `PlaybackQueue$Companion` -- the `of` factory -- measures 1/1 LINE and **no branches at
    // all**, so it needs a rule of its own on the counter it actually carries: a BRANCH rule over
    // it would be the vacuous, NaN-scored shape this table's own doc describes, and
    // `warnVacuousFloors` would say so on every run. It is not folded into the rule above as
    // `PlaybackQueue*` for exactly that reason -- that pattern matches both classes, and a BRANCH
    // rule over a set containing a branchless class still gates the branchless one at nothing.
    //
    // `*Companion`, not `$Companion`: a literal `$` in a pattern never matches (see this table's
    // own doc, gotcha 3). JVM-measurable, same run as above. Watched failing with
    // `PlaybackQueueTest` moved aside: "Rule violated for class
    // io.github.helios57.nitrosonic.media.PlaybackQueue.Companion: lines covered ratio is 0.00, but expected minimum
    // is 0.90".
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackQueue*Companion"),
    ),
    // `MediaItems` 40/40 and `QueueRepository` 2/2 = 1.0000 BRANCH, instrumented -- both measure 0
    // from JVM data alone, because `MediaItem` is built on `android.net.Uri` and there is no
    // Robolectric here. Most of them are one question asked of a field at a time: did the server
    // send it. The LINE rule below is for the mapping itself.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.MediaItems", "io.github.helios57.nitrosonic.media.QueueRepository"),
      requiresInstrumentedData = true,
    ),
    // 45/45 and 23/23 = 1.0000 LINE, instrumented. Both classes ride here *as well as* carrying
    // the BRANCH rule above -- the same shape `NavidromeLoadErrorHandlingPolicy` already has in
    // this table.
    //
    // **What this rule does NOT do**, corrected from the claim that stood here through one review:
    // it does not notice a deleted mapped field. The old text said `MediaItems.of` is one builder
    // chain, so a whole field can be deleted without moving its BRANCH counter -- true -- and then
    // that "LINE is the counter that notices" -- false. `COVEREDRATIO` is
    // `covered/(missed+covered)` (this file's own `warnVacuousFloors` says so, and JaCoCo's
    // `Limit.check` computes it), so deleting `.setTitle(song.title)` takes the *numerator and the
    // denominator down together*: 18/18 becomes 17/17, still exactly 1.0000, and nothing goes red.
    // A LINE floor can only ever be moved by an **added, untested** line, never by a deleted
    // covered one. Even that is coarse at this minimum -- it takes six untested lines among these
    // forty-five (45/51 = 0.8824) to breach 0.90 -- so what
    // this rule really gates is a class drifting into a substantially untested block, which is a
    // real thing to gate and worth keeping. `MediaItems.setDurationMs` was added under exactly
    // this rule and had to arrive with the test that covers it.
    //
    // The thing that actually catches a deleted field is `MediaItemsTest`: one assertion per
    // mapped field, each observing a pair of dissimilar songs. There is no coverage counter that
    // substitutes for it, and a reader who believed the old sentence would have thought there was.
    //
    // `QueueRepository$Companion` (`ARTWORK_SIZE_PX`) and `QueueRepository$mediaItems$1` (the
    // suspend continuation) carry zero branches *and* zero lines, so `warnUngatedClasses` skips
    // them and no rule can gate them -- the same standing exception this module already records
    // for two other `$Companion`s above.
    //
    // Watched failing with the connected run's `.ec` -- the execution data these two classes'
    // only tests produce -- moved aside: "Rule violated for class io.github.helios57.nitrosonic.media.MediaItems:
    // lines covered ratio is 0.00, but expected minimum is 0.90", BUILD FAILED, alongside the same
    // for `QueueRepository` and for both classes' BRANCH rule.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.MediaItems", "io.github.helios57.nitrosonic.media.QueueRepository"),
      requiresInstrumentedData = true,
    ),
    // Plan 3 Task 8a: the resume policy. 1/1 = 1.0000 LINE each for `NeverResume` and
    // `ResumeTarget`, from **JVM data alone** (`ResumePolicyTest`, nine tests, no emulator) --
    // which is the whole reason `ResumePolicy` takes media ids and an index rather than
    // `MediaItem`s: the one thing in this application allowed to choose a playback position is
    // gated by the fast tier.
    //
    // LINE and not BRANCH, and that is a measurement rather than a preference: both classes have
    // **zero BRANCH counters** (`NeverResume.resolve` is one unconditional expression, and JaCoCo's
    // Kotlin data-class filter removes `ResumeTarget`'s generated equals/hashCode/copy entirely, so
    // it reports a single line and no branches at all). A BRANCH rule over them was written and
    // run before this one: `warnVacuousFloors` reported it as enforcing nothing -- "all 2 classes
    // it matches have zero BRANCH counters ... JaCoCo reports no violation for it and never will,
    // at this or any other minimum" -- which is exactly the vacuous shape this table's own doc
    // describes. Same argument as `MediaModule` above, reached from a different direction.
    //
    // Watched failing, with `ResumePolicyTest` moved aside: both classes drop to 0/1 and the build
    // fails naming the ratio -- "Rule violated for class io.github.helios57.nitrosonic.media.NeverResume: lines
    // covered ratio is 0.00, but expected minimum is 0.90", BUILD FAILED, once per class. That is
    // the only way to watch a floor already measuring 1.0000 fail, and it is worth writing down
    // why: raising `minimum` above the measured ratio, which is how every fractional floor in this
    // table was falsified, is not available here. JaCoCo validates the minimum before it compares
    // anything, so `BigDecimal("1.01")` fails with "given minimum ratio is 1.01, but must be
    // between 0.0 and 1.0" -- a configuration error that would have gone red against *any* code,
    // including code with no coverage at all, and therefore proves nothing about this floor.
    //
    // `ResumePolicy` itself is deliberately not listed: an interface with a single abstract method
    // compiles to zero counters of either kind, so `warnUngatedClasses` skips it and no rule could
    // gate it anyway -- the same reason the two `$Companion` classes noted above are absent.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.NeverResume", "io.github.helios57.nitrosonic.media.ResumeTarget"),
    ),
    // ---- Plan 3 Task 8b: the seam that applies the decision, and the writer -------------------
    // `NitroPlayer` **100/106 = 0.9434 LINE**, instrumented, from `NitroPlayerTest` and
    // `TranscodeSeekPlaybackTest` alone; other suites add to it.
    //
    // It was 11/11, and this comment said LINE rather than BRANCH "because the class has zero
    // BRANCH counters: six overrides and one funnel, not a conditional among them". **That stopped
    // being true in Plan 3 Task 12**, which gave the seam the transcoded-seek decision: it now
    // carries 28 branch counters and a BRANCH floor of its own, immediately below. The sentence is
    // corrected rather than deleted because the reasoning it recorded is still why this rule is
    // here -- LINE is what notices an untested line being *added* to a class most of whose lines
    // are unconditional forwarding.
    //
    // Eleven lines is small, and every one of them is load-bearing in the way this project keeps
    // finding: an overload that is not overridden does not fail to compile, does not fail at
    // runtime, and does not fail any test of the policy -- it just lets a `MediaController` in a
    // car set whatever position it likes. What actually gates that is `NitroPlayerTest`'s
    // `everyOverloadIndividuallyLandsThePolicysAnswerAndNotTheCallers`, and all six deletions were
    // applied by hand against a device run rather than trusted; see task-8b-report.md for the
    // transcript. This floor is the backstop that notices an untested line being *added*.
    //
    // Falsified by moving the connected run's `.ec` aside -- the only execution data this class has
    // -- exactly as the `ContentTypeSwitcher` entry below was: "Rule violated for class
    // io.github.helios57.nitrosonic.media.NitroPlayer: lines covered ratio is 0.00, but expected minimum is 0.90",
    // BUILD FAILED.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.NitroPlayer",
        // Plan 3 Task 12's anonymous `Player.Listener`, 2/2 -- the one this class installs on the
        // **wrapped** player so it can announce a command set the wrapped player does not know it
        // has. Two lines, and if neither ran the announcement never happens and every seek from a
        // `MediaController` is dropped in silence. `*1`, not `$1`: a literal `$` in a pattern never
        // matches (this table's own doc, gotcha 3).
        "io.github.helios57.nitrosonic.media.NitroPlayer*1",
      ),
      requiresInstrumentedData = true,
    ),
    // `NitroPlayer` **53/56 = 0.9464 BRANCH**, instrumented, from the two suites named above. What follows
    // is about the 28 it had after Plan 3 Task 12 (27/28); the rest are Play on a finished queue,
    // the rewind after a pause and the book skip lengths.
    //
    // Plan 3 Task 12: the counters this class
    // did not have until it gained the transcoded-seek decision. They are the three-armed `when`
    // over `SeekMethod` in `seekCurrentTo`, the current-vs-other-index split in
    // `seekTo(index, position)`, the "nothing is loaded" arm, `withOffsetBase`'s `C.TIME_UNSET`
    // check, the `command in SEEK_COMMANDS` test and the grant/withdraw/passthrough `when` behind
    // both command overrides. Every one of them is a way for a seek to go somewhere other than
    // where it was asked, which is exactly the defect class this task exists to remove, so BRANCH
    // is the counter that gates it and LINE could not: covering either arm of the `when` satisfies
    // a LINE rule and the other arm is the silent wrong answer.
    //
    // The **one** missed branch is `seekMethodForCurrentItem`'s
    // `currentMediaItem?.let { .. } ?: SeekMethod.InPlace`. Kotlin emits *four* arms there and only
    // three are reachable: `methodFor` returns a non-null `SeekMethod`, so the elvis after the
    // `let` can never fire from the non-null path. It stays in the denominator honestly rather than
    // being excused, and 0.90 leaves room for that one dead arm and no more -- one genuinely
    // uncovered branch takes this to 26/28 = 0.9286 and a second to 25/28 = 0.8929, which fails.
    //
    // Falsified by raising the minimum to 0.97: "Rule violated for class io.github.helios57.nitrosonic.media.NitroPlayer:
    // branches covered ratio is 0.96, but expected minimum is 0.97", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.NitroPlayer"),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 3 Task 12: transcoded seek ------------------------------------------------------
    // `TranscodeSeek` **6/6 = 1.0000 BRANCH from JVM data alone** (`TranscodeSeekTest`, eight
    // tests, no emulator), which is the entire reason this decision is a pure object with no
    // Android import rather than a `when` inside `NitroPlayer`. The six are: is the item a transcode,
    // does the server advertise `transcodeOffset`, the `coerceAtLeast(0)` clamp, and
    // `cacheKeyFor`'s `<= 0` test.
    //
    // `requiresInstrumentedData = false` is a claim about where the coverage comes from, and it is
    // the same claim `StreamRetryPolicy` and `ReplayGainPolicy` make one screen up: the branch that
    // decides whether a seek re-issues, seeks in place or is withdrawn is gated by the fast tier.
    //
    // Falsified, and the falsification had to be chosen carefully. Raising the minimum is not
    // available at 1.0000 (JaCoCo validates it before comparing), and withholding `TranscodeSeekTest`
    // is **not enough on its own**: `TranscodeOffsetSupport.methodFor` calls this object, so the
    // device tier is a second caller and the merged report would stay green -- the exact
    // stale-falsification shape `CLAUDE.md` records. What fires is withholding that test and
    // running `jacocoJvmCoverageVerification`, i.e. the task this `requiresInstrumentedData = false`
    // is a claim about: "Rule violated for class io.github.helios57.nitrosonic.media.TranscodeSeek: branches covered
    // ratio is 0.00, but expected minimum is 0.90", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.TranscodeSeek"),
    ),
    // `TranscodeOffsetSupport` **17/18 = 0.9444 BRANCH**, instrumented -- the capability gate and
    // the adapter that rebuilds an item's URI at an offset. Its branches are the ones that decide
    // whether a seek is offered at all (`negotiated?.supportsOffset == true`), whether an item can
    // be re-issued (no extras / no format stamp / nothing negotiated) and whether a negotiation
    // succeeded. Every one is a silent failure: the wrong answer withdraws the seek bar, or offers
    // a seek the server cannot honour.
    //
    // Instrumented because a `MediaItem`'s extras are an Android `Bundle` and the negotiation is a
    // real round trip to `ci-navidrome-1`; `TranscodeSeekPlaybackTest` drives both directions of
    // the gate, including a transport failure through a hand-written delegating `SubsonicSource`.
    //
    // The **one** missed branch is `reissue`'s `negotiated?.source ?: return mediaItem`, four arms
    // of which only three are reachable -- `Negotiated.source` is non-null, so the elvis can never
    // fire from a non-null `negotiated`. Same shape as `NitroPlayer`'s one dead arm above, and left in
    // the denominator for the same reason.
    //
    // Falsified by raising the minimum to 0.95: "branches covered ratio is 0.94, but expected
    // minimum is 0.95", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.TranscodeOffsetSupport"),
      requiresInstrumentedData = true,
    ),
    // The LINE half of the same family, all at 1.0000, instrumented: `TranscodeOffsetSupport`
    // 24/24, its `refresh` body 5/5, its private `Negotiated` record 1/1,
    // `TranscodeSeekSupport$None` 3/3, `SeekMethod$ReissueWithOffset` 1/1 and `NitroPlayerKt` 4/4.
    //
    // Not redundant with the BRANCH rule above, for the reason `:core:model`'s `BrowseId` entry
    // gives: most of these classes carry **no BRANCH counter at all**. `None` is three
    // unconditional overrides and is the *default* every player in this module's own suites gets --
    // a `None` that answered anything but `InPlace` would silently change what nine other
    // instrumented tests measure. `NitroPlayerKt` is the file-private `SEEK_COMMANDS` array, i.e. the
    // exact set of commands a transcode grants or withdraws.
    //
    // `refresh$2` -- the `withContext(Dispatchers.IO)` body -- rides on LINE and deliberately not on
    // BRANCH: it measures 9/12, and the three missing arms are the coroutine state machine's
    // suspension points rather than anything anyone wrote. `refresh$1` and the two `$Companion`s
    // carry no counters of either kind, so `warnUngatedClasses` skips them.
    //
    // Falsified by moving the connected run's `.ec` aside -- the only execution data these classes
    // have: "lines covered ratio is 0.00, but expected minimum is 0.90", BUILD FAILED, once per
    // class.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.TranscodeOffsetSupport",
        "io.github.helios57.nitrosonic.media.TranscodeOffsetSupport*",
        "io.github.helios57.nitrosonic.media.TranscodeSeekSupport*",
        "io.github.helios57.nitrosonic.media.SeekMethod*",
        "io.github.helios57.nitrosonic.media.NitroPlayerKt",
      ),
      requiresInstrumentedData = true,
    ),
    // `ProgressWriter` **30/30** and its `write` body **16/16** = 1.0000 BRANCH, instrumented.
    //
    // Both counts were stale, and the class had outgrown them badly enough to take this rule red:
    // they read "16/16 and 12/12" from Plan 3 Task 8 while the class carried **30** branches and
    // measured 26/30 = 0.8667 against this 0.90 minimum.
    //
    // All four missing arms were in `ProgressWriter.attach` -- Plan 6 Task 9's handover method,
    // which arrived with no test of its own in `ProgressWriterTest`. **Which** four is the part
    // worth keeping, because it is not the shape the class's own documentation would lead you to
    // expect. `cast/HandoverTest` builds its writer with `ProgressWriter(localPlayer, ..)` and
    // **never calls `start()`**, so the only arms it ever took were the identity check's
    // fall-through and all three `running == false` arms. Uncovered were the early `return` and --
    // this is the one that matters -- all three **`running == true`** arms: the branch that moves
    // the listener, which is the entire point of the method and the exact shape production takes.
    // `NitroPlaybackService.onCreate` is `ProgressWriter(player, ..).also { it.start() }` followed by
    // `castSessionManager.useProgressWriter(..)`, so every real handover attaches to a *running*
    // writer and no test ever did.
    //
    // So the gap was not decoration. With no listener registered there is nothing for `attach` to
    // move, and `HandoverTest.theProgressWriterFollowsTheSwitchAndKeepsWritingWhileCast` passes on
    // the field repoint alone -- delete both listener calls in `attach` and it stays green.
    // `attachMovesTheListenerOfARunningWriterOffTheOldPlayerAndOntoTheNew` closes it by asserting
    // from both sides at once (a seek on the player left must no longer reach the writer, a seek on
    // the player joined must), and
    // `attachMovesAWriterThatWasNeverStartedAndIgnoresThePlayerItAlreadyHolds` takes the identity
    // guard. Measured after both: 30/30 from `ProgressWriterTest` **alone**, without `HandoverTest`
    // in the run at all.
    //
    // The lesson is the one this table's own header records. A floor comment is a measurement with
    // a timestamp; this one was a plan and three tasks out of date, and because the rule is
    // `requiresInstrumentedData` nothing a developer runs locally ever said so.
    //
    // BRANCH is the counter that matters for this class and LINE could not replace it: the whole
    // read-modify-write is three elvis operators and one `||`, and covering either side of any of
    // them satisfies a LINE floor. `existing?.speed ?: DEFAULT_SPEED` with only the `existing ==
    // null` arm driven is a writer that has never been shown a row it must not clobber, which is
    // the data-loss defect the class documentation is about; `isFinished = finished ||
    // (existing?.isFinished ?: false)` with only one arm driven is a writer that un-finishes a
    // book. Both are lines that run.
    //
    // The 16 are `ProgressWriter`'s own -- the silence-skip reason check, the two `?: return`s, the
    // `!isPlaying` guard, `STATE_IDLE || STATE_ENDED`, the `finished =` expression and
    // `ticker?.cancel()` -- and the 12 are `write$2`, the `withContext(Dispatchers.IO)` body where
    // the elvis defaults compile to. `*`, not a literal `$`: this table's own doc, gotcha 3.
    //
    // It measured 17/22 before three uncoverable arms were **deleted rather than excused**, the
    // same treatment `ContentTypeSwitcher` and `PlaybackConnection`'s ticker got: `x?.mediaId ?:
    // return` emits a second null check on `mediaId`, which is non-null on every `MediaItem` and so
    // can never take its other arm. Rewritten as one null check on the item, the two arms that were
    // left are both real and both driven (`aPlayerWithNothingLoadedWritesNothingAndDoesNotThrow`
    // and `aDiscontinuityOutOfNothingWritesNothing`).
    //
    // **Re-falsified this round, by withholding the two new tests rather than all of them.** The old
    // record here -- move the connected `.ec` aside and watch 0.00 fire -- proves only that the rule
    // is wired, which is the weak half of a falsification and is why this floor could drift four
    // branches without anything noticing.
    //
    // `@Ignore` on both `attach` tests **and the device suite re-run** (363 tests, 5 skipped): this
    // class drops to exactly **26/30 = 0.8667**, reproducing master's number, and
    // `jacocoTestCoverageVerification` reports "Rule violated for class
    // io.github.helios57.nitrosonic.media.ProgressWriter: branches covered ratio is 0.86, but expected minimum is
    // 0.90", BUILD FAILED. Restored, green at 30/30.
    //
    // **The re-run is not optional and the reason is worth keeping.** An `@Ignore` changes only the
    // *test* class; the production class is untouched, so JaCoCo matches the old `.ec` by class id
    // and credits every branch the withheld test covered -- reproducing the baseline exactly, which
    // reads like a floor that cannot fire. Any `requiresInstrumentedData` floor falsified from disk
    // alone is a falsification that measured nothing.
    //
    // The all-tests-withheld residual is still recorded, because it is a different claim and both
    // are cheap to state: with the connected `.ec` moved aside, "branches covered ratio is 0.00",
    // BUILD FAILED, and the same for `io.github.helios57.nitrosonic.media.ProgressWriter.write.2`.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.ProgressWriter*"),
      requiresInstrumentedData = true,
    ),
    // The same family's LINE, instrumented, and it gates what the BRANCH rule above cannot reach:
    // `ProgressWriter` 34/35 = 0.9714, `ProgressWriter$write$2` 14/14, `ProgressWriter$start$1` 3/3
    // (the ticker body) and `$captureCurrent$1` / `$flushBlocking$1` / `$onPositionDiscontinuity$1`
    // 1/1 each -- the three launched writes, which carry no branch of their own and are exactly the
    // lines a persistence point loses when its `scope.launch` is deleted.
    //
    // The one uncovered line in `ProgressWriter` stays in the denominator honestly: it is the
    // closing brace of `write`, i.e. the implicit-return bookkeeping the Kotlin compiler emits for
    // a `suspend fun` whose body always suspends into `withContext`. It cannot be reached and it is
    // not excused away. 0.90 leaves that line and two more of room; the real gate on this class is
    // the by-hand mutation set in task-8b-report.md, which reddens a named test for every one of
    // the seven persistence points individually.
    //
    // `ProgressWriter$Companion` is matched and carries **zero counters of either kind** (three
    // `const val`s, which the compiler inlines), so JaCoCo evaluates nothing for it and
    // `warnUngatedClasses` skips it -- the same standing exception this module records for its
    // other `$Companion`s. It is inside the pattern rather than excluded so that a reader does not
    // have to wonder whether it was forgotten.
    //
    // Falsified with the same `.ec` moved aside, and watched rather than predicted: "lines covered
    // ratio is 0.00, but expected minimum is 0.90" for `ProgressWriter`, `ProgressWriter.write.2`,
    // `ProgressWriter.start.1`, `ProgressWriter.captureCurrent.1`, `ProgressWriter.flushBlocking.1`
    // and `ProgressWriter.onPositionDiscontinuity.1` -- six classes, one line each, BUILD FAILED.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.ProgressWriter*"),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 6 Task 9: the handover -----------------------------------------------------------
    // Every number below is MEASURED, per class, from
    // `core/media/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml` at this commit, with
    // `:core:media`'s JVM tier and the `io.github.helios57.nitrosonic.media.cast` device package both in the run.
    // Per class and never as a module blend, because a BRANCH floor over a class with no BRANCH
    // counters enforces nothing at any minimum and a blend hides which of these is which.
    //
    // `OneShotResumePolicy` BRANCH 4/4 = 1.0000, from **JVM data alone** -- which is the whole
    // reason `ResumePolicy` takes media ids and an index rather than `MediaItem`s: the decorator
    // that carries a handover's position is gated by the fast tier. `requiresInstrumentedData` is
    // deliberately absent, and that was measured rather than assumed (see the falsification below).
    //
    // Its four branches are the two decisions the class is: is a target armed, and is the armed
    // media id in the new queue. `OneShotResumePolicy$Armed` is a `data class` whose generated
    // members JaCoCo's Kotlin filter removes entirely -- one line, no branches -- so it rides in the
    // LINE rule below rather than here.
    //
    // Falsified by moving `OneShotResumePolicyTest` aside: "Rule violated for class
    // io.github.helios57.nitrosonic.media.cast.OneShotResumePolicy: branches covered ratio is 0.00, but expected
    // minimum is 0.90", BUILD FAILED. Raising the minimum is not available at 1.0000 -- JaCoCo
    // validates `minimum` before comparing and rejects 1.01 as a configuration error, which would
    // have gone red against any code at all.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.cast.OneShotResumePolicy"),
    ),
    // `PlaybackOutputSwitch` BRANCH 4/4 = 1.0000 and `CastSources` BRANCH 20/20 = 1.0000,
    // instrumented. Both measure 0/N from JVM data alone -- a `Player` is confined to a `Looper` and
    // a `MediaItem` is built on `android.net.Uri`, and this project has no Robolectric.
    //
    // The switch's four branches are its two `local?.let`s, and both arms of both are real: a
    // remote installed before there is a local player, and a `returnToLocal` on a switch nothing
    // has been installed into. `CastSources`' twenty are the reads that can be absent -- no
    // `localConfiguration`, no title, no artist, no artwork, no duration, no `mimeType`, and the
    // book/song decision -- every one of which is a queue a real user can produce.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.PlaybackOutputSwitch",
        "io.github.helios57.nitrosonic.media.cast.CastSources",
      ),
      requiresInstrumentedData = true,
    ),
    // `UpnpPlayer` BRANCH 38/40 = 0.9500, instrumented. BRANCH and not LINE because this class is
    // four `when`s and a handful of sentinel checks, and covering either side of any of them
    // satisfies a LINE floor: `if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs` with
    // only the else arm driven is a wrapper that asks a speaker to seek to `-9223372036854775807`,
    // and it is a line that runs.
    //
    // One of the two still missing is `playbackState`'s ENDED arm, which needs a queue to play to its
    // end. What `CastPlayback`'s four states *mean* is gated in `:core:cast` on the fast tier, against
    // a real renderer, with every arm reachable -- which is the reason those decisions live there.
    //
    // 0.90 leaves room for two more: 36/40 passes and 35/40 = 0.8750 fails.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.cast.UpnpPlayer"),
      requiresInstrumentedData = true,
    ),
    // The same family's LINE, instrumented, and it reaches what the BRANCH rule cannot: the six
    // `command { ... }` lambdas -- `handleSetMediaItems$1`, `handleSetPlayWhenReady$1`,
    // `handlePrepare$1`, `handleStop$1`, `handleSeek$1`, `handleSetDeviceVolume$1`,
    // `handleRelease$1`, `command$1` -- which carry one or two lines each and no branch worth
    // gating. Those lines are exactly what a handler loses when its `scope.launch` is deleted, and
    // a deleted handler is a transport button that silently does nothing.
    //
    // `handlePrepare$1` measures BRANCH 1/2: it is the `switch(label)` state machine Kotlin
    // compiles an empty suspending lambda into, which is a fact about the compiler and not about a
    // test, so it is named on LINE only. Same treatment `:core:cast` gives `CastSession`'s two
    // suspending lambdas, and for the same stated reason.
    //
    // `*`, not a literal `$`: a literal `$` in an include pattern never matches (this table's own
    // doc, gotcha 3).
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.cast.UpnpPlayer*"),
      requiresInstrumentedData = true,
    ),
    // `CastSessionManager` LINE 84/84 = 1.0000, instrumented, **and LINE is the honest counter
    // here rather than the module default**. It measures BRANCH 33/58 = 0.5690, and that number is
    // not about a test: `castTo` and `handBackTo` are `suspend` functions, so most of those 58 are
    // the `switch(label)` state machine the Kotlin compiler emits for their suspension points, and
    // only the sequential path through a state machine is ever taken. Gating BRANCH here would mean
    // lowering a floor to accommodate the compiler, which is the shape this table exists to refuse.
    // `:core:cast` records the identical decision for `CastSession`'s two suspending lambdas.
    //
    // The plan asked for a BRANCH floor over this class. That was written before the class existed;
    // the measurement is what stands.
    //
    // `CastSessionManager$Handover` (a `data class`, 6 lines) and `$handleSessionState$1` (1 line)
    // ride in the pattern. `$castTo$1`, `$handBackTo$1` and `$stopCasting$1` are the
    // `ContinuationImpl` subclasses and carry **zero counters of either kind**, so JaCoCo evaluates
    // nothing for them and `warnUngatedClasses` skips them.
    //
    // Falsified by moving the `io.github.helios57.nitrosonic.media.cast` device package's `.ec` aside: every class
    // here drops to 0.00 and the build fails naming each one.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.cast.CastSessionManager*"),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 3 Task 3: the media cache ------------------------------------------------------
    // 11/12 = 0.9167 BRANCH, instrumented. BRANCH and not LINE because the part of this class that
    // matters is *all* branch: `dataSpec.key ?: throw MissingCacheKeyException(..)`, whose two
    // sides are the whole task, and `trackIdIn`, which is a chain of safe calls. A LINE floor over
    // it would be satisfied by covering either side of that elvis, which is the difference between
    // "the cache key comes from the track id" and "the missing-key fallback Tempo ships is gone".
    // Counter picked by reading the merged report rather than from the non-UI default -- this
    // class is one of the few in the module that genuinely carries both.
    //
    // 2/2 until Task 3's fix round, when `trackIdIn` arrived: the pure String -> String reduction
    // of a stream URL to the track id, so that the exception message names a track and not a
    // replayable credential. Its branches come from `TrackIdCacheKeyFactoryTest` on the **JVM**
    // tier -- deliberately, that is why it takes a `String` -- while the elvis above it still
    // needs a `DataSpec` and a device, which is why `requiresInstrumentedData` stays on: with the
    // instrumented `.ec` deleted this class measures 9/12 = 0.75 and the rule would fire on a
    // JVM-only invocation that was never owed it.
    //
    // The one missed branch is unreachable and stays in the denominator honestly, the same way
    // `StreamRetryPolicy`'s does: the safe-call chain emits a null check per `?.`, and once
    // `firstOrNull` has returned null control jumps straight to the `?:`, so the second check's
    // null arm cannot be selected. 0.90 leaves that single dead branch of room and no more -- one
    // genuinely-uncovered branch takes this to 10/12 = 0.8333 and fails.
    //
    // Falsified by moving `MediaCacheTest` aside, not by raising the minimum, for exactly the
    // reason the `ResumePolicy` entry above spells out: at a measured 1.0000 a minimum above the
    // ratio is a configuration error JaCoCo rejects before it compares anything. Watched failing
    // at its real minimum, with the connected run re-taken under
    // `-Pandroid.testInstrumentationRunnerArguments.notClass=io.github.helios57.nitrosonic.media.MediaCacheTest`:
    // "Rule violated for class io.github.helios57.nitrosonic.media.TrackIdCacheKeyFactory: branches covered ratio is
    // 0.50, but expected minimum is 0.90", BUILD FAILED.
    //
    // 0.50 and not 0.00, which is the more interesting number: `NitrosonicDataSourceFactoryTest`'s own
    // playbacks drive the key-present side of the elvis all by themselves. The side that only
    // `MediaCacheTest` reaches is the *throw* -- the removed fallback, i.e. the entire point of
    // the class -- so this floor's real job is holding that second branch, and a rule that
    // settled for one of the two would be gating the half that was never in doubt.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.TrackIdCacheKeyFactory"),
      requiresInstrumentedData = true,
    ),
    // 8/8, 2/2 and 1/1 = 1.0000 LINE, instrumented. None of these three carries a single BRANCH
    // counter -- read off the merged report, not assumed -- so LINE is the only counter that can
    // gate them at all; a BRANCH rule here would score NaN and pass at every minimum, the vacuous
    // shape this table's own doc describes and `warnVacuousFloors` reports.
    //
    // `MediaCache` was 6/6 and is 8/8 since Task 3's fix round: `create` grew a `maxBytes`
    // parameter beside `directory`, which is what turns "there is an evictor and it is bounded"
    // from a comment into something a test can fill. Neither `SimpleCache` nor
    // `LeastRecentlyUsedCacheEvictor` exposes the bound (checked in 1.11.0), so before that
    // parameter existed a `NoOpCacheEvictor` left every test in this module green.
    //
    // Instrumented-only, and two of the three reduce to "needs a real device": `MediaCache` builds
    // a `SimpleCache` over `context.cacheDir` and a `StandaloneDatabaseProvider` (real SQLite),
    // and `MediaCacheModule` calls it. `MissingCacheKeyException` is the exception: it takes a
    // `String` and `TrackIdCacheKeyFactoryTest` builds one on the JVM tier, so its two lines are
    // covered from both tiers now. It stays in this rule rather than moving to a JVM one because
    // the throw *site* is still device-only, and a rule that gated the message on the fast tier
    // while the only real caller lived on the slow one would be gating the half that was never in
    // doubt -- the same argument the BRANCH rule above makes about its own elvis.
    //
    // Watched failing the same way, with `MediaCacheTest` moved aside: BUILD FAILED naming all
    // three -- "io.github.helios57.nitrosonic.media.di.MediaCacheModule: lines covered ratio is 0.00",
    // "io.github.helios57.nitrosonic.media.MissingCacheKeyException: lines covered ratio is 0.00" and
    // "io.github.helios57.nitrosonic.media.MediaCache: lines covered ratio is 0.83", each against a minimum of 0.90.
    // `MediaCache`'s 0.83 is 5/6: `NitrosonicDataSourceFactoryTest` builds its own cache through the
    // two-argument overload, so the one line left uncovered is the production default argument --
    // which is precisely the line `MediaCacheModule` exists to exercise and the one a
    // `filesDir`-shaped regression would live on.
    //
    // And the flag itself is a measurement, not a judgement: with the instrumented `.ec` deleted,
    // `jacocoJvmCoverageVerification` is green with `requiresInstrumentedData = true` on both new
    // rules (5 of 11 floors evaluated) and BUILD FAILED with it unset, all four classes at 0.00.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.MediaCache",
        "io.github.helios57.nitrosonic.media.MissingCacheKeyException",
        "io.github.helios57.nitrosonic.media.di.MediaCacheModule",
      ),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 3 Task 5: the service, the player factory and the connection --------------------
    // 6/6 = 1.0000 BRANCH from **JVM data alone** (`TaskRemovalPolicyTest`, four tests, no
    // emulator), and the reason `TaskRemovalPolicy` is a separate object at all.
    // `Service.onTaskRemoved` is invoked by the system and by nothing else, so the *override* is
    // unreachable from every test this project can run -- but the rule it applies does not have to
    // live inside it. Same split as `StreamRetryPolicy` behind the Media3 adapter, reached from a
    // different direction: there, the decision was hoisted out of an `@UnstableApi` signature;
    // here, out of an Android lifecycle callback.
    //
    // The six branches are the rule: `playWhenReady != true` (which folds in "there is no player at
    // all"), and `(mediaItemCount ?: 0) == 0`. Both halves fail in opposite directions and both are
    // driven -- stopping unconditionally kills music a user is listening to, never stopping leaves
    // a notification they cannot dismiss.
    //
    // Falsified with `TaskRemovalPolicyTest` moved aside, because a floor measuring exactly 1.0000
    // cannot be falsified by raising its minimum (see the Task 8a note above for the exact JaCoCo
    // message that produces and why it proves nothing): "Rule violated for class
    // io.github.helios57.nitrosonic.media.TaskRemovalPolicy: branches covered ratio is 0.00, but expected minimum is
    // 0.90", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.TaskRemovalPolicy"),
    ),
    // `PlaybackState$Companion` 4/4 = 1.0000 BRANCH, JVM-only (`PlaybackStateTest`). The four
    // branches are `durationMsOf`'s two elvis arms and its `coerceAtLeast`, which is the whole of
    // this task's answer to a format the server transcodes on the fly: `player.duration` is
    // `C.TIME_UNSET` for the entire track, and without the metadata fallback every Opus track shows
    // as unknown length on the lock screen, in Auto, in Wear and in Plan 3's seek bar.
    //
    // `*Companion`, not `$Companion`: a literal `$` in a pattern never matches (this table's own
    // doc, gotcha 3). Falsified with `PlaybackStateTest` moved aside: 0/4, BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackState*Companion"),
    ),
    // `PlaybackState` 24/24 and `TaskRemovalPolicy` 1/1 = 1.0000 LINE, JVM-only. Both ride here as
    // well as (for `TaskRemovalPolicy` and the companion) carrying a BRANCH rule, because the
    // branchless half of each is real: `PlaybackState` itself has **no branches at all**, and its
    // twenty-four lines are `NOTHING_PLAYING` -- the value four downstream tasks render before
    // anything is loaded. A field of it silently changing meaning (`hasNext = true` on an empty
    // queue) moves no BRANCH counter anywhere.
    //
    // `PlaybackState$Companion`'s own 2/2 LINE rides on the BRANCH rule above, which is what
    // `warnUngatedClasses` needs -- a class matched by any rule is gated.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackState", "io.github.helios57.nitrosonic.media.TaskRemovalPolicy"),
    ),
    // Plan 4 Task 7. **`PlaybackState` 4/4 = 1.0000 BRANCH, JVM-only** (`PlaybackStateTest`) --
    // `isAudiobook`'s two `==` comparisons and their short-circuit. Re-measured here, not carried
    // forward: this class had **no branches at all** until this task, which is exactly what the
    // LINE row above says about it, and a BRANCH rule over a zero-branch class matches only
    // zero-total counters and passes silently at every minimum through JaCoCo's `isNaN` path.
    // `isAudiobook` is the class's first author conditional, and a LINE rule cannot see it: a
    // getter returning `true` unconditionally keeps all thirty lines covered, every floor green,
    // and sends every listener to the wrong player screen.
    //
    // **It is in BOTH rules, and Plan 4's own task document says not to do that.** The document's
    // reasoning -- *"a class in two rules is two numbers for one fact, and the weaker one is the one
    // nobody reads"* -- does not hold here, because they are not one fact. The thirty lines are
    // `NOTHING_PLAYING`, the value four downstream screens render before anything is loaded, and a
    // field of it silently changing meaning (`hasNext = true` on an empty queue) moves no BRANCH
    // counter anywhere; the four branches are the new getter, which moves no LINE counter. Deleting
    // the LINE row to obey the letter of the plan would have retired a live gate to make room for a
    // new one. Recorded rather than done silently.
    //
    // Falsified by withholding `PlaybackStateTest` (the file moved aside, not `@Disabled`, and
    // restored by a trap rather than by `git checkout` -- see CLAUDE.md on the revert that destroys
    // uncommitted work): *"Rule violated for class io.github.helios57.nitrosonic.media.PlaybackState: branches covered
    // ratio is 0.00, but expected minimum is 0.90"*, BUILD FAILED. **0.00, so that one class is the
    // only reader of `isAudiobook` in either tier today.** Task 9's book player is its first
    // production consumer, and when it lands this falsification is void -- re-run it, do not carry
    // it forward. The row two entries down is what happens when nobody does.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackState"),
    ),
    // Plan 4 Task 7's decision half. **`BookPlaybackSettings$Companion` 2/2 = 1.0000 BRANCH and
    // 5/5 LINE; `BookPlaybackSettings` 2/2 LINE**, all from JVM data alone
    // (`BookPlaybackSettingsTest`, six tests, no emulator) -- which is the whole reason this type is
    // separate from the `BookSpeedController` that applies it. Applying needs a real `ExoPlayer`;
    // *deciding* is where the bug is, and a decision that costs an emulator boot per mutation does
    // not get mutated. Seven `speed/` probes reach it in `ci/mutation-probes.sh`, which is a
    // JVM-only runner.
    //
    // The two branches are `of`'s `when (item)`: the `null` arm that resets a song to normal
    // playback -- the trap this task is named for -- and the arm that reads the book's own numbers.
    //
    // `BookPlaybackSettings` itself carries **no BRANCH counter**, and that is JaCoCo's Kotlin
    // data-class filter rather than an untested case: `equals`/`hashCode`/`toString`/`copy` are
    // filtered out, leaving two lines (the declaration and `MUSIC`'s initialiser). A BRANCH rule
    // over it would therefore match a zero-total counter and pass at every minimum, which is the
    // silent-pass shape this table's own doc forbids -- hence LINE for the class and BRANCH for the
    // companion, the same split `PlaybackState` carries two rows up.
    //
    // `AudiobookItem` rides on the LINE rule for the same reason: 8/8, no branches of its own. It
    // is **Plan 4 Task 6's type**, declared here early because Task 7 consumes it and the two
    // tasks ran concurrently; when Task 6 lands its `AudiobookSnapshot`, this row is where its
    // item type is already gated.
    //
    // FALSIFIED, and the number is not the one this comment was first written with -- which is the
    // reason it is spelled out rather than summarised. Withholding `BookPlaybackSettingsTest` alone
    // gives *"Rule violated for class io.github.helios57.nitrosonic.media.BookPlaybackSettings.Companion: branches
    // covered ratio is **0.50**, but expected minimum is 0.90"*, BUILD FAILED -- not the 0.00 that
    // was predicted, because `MediaModuleTest`'s *"until the audiobook snapshot lands, nothing is a
    // book"* asserts `of(source.itemFor(..)) == MUSIC` and so drives the `null` arm from another
    // file in another package. One withheld class still fires the floor; **one withheld test would
    // not**. That is CLAUDE.md's "a recorded falsification goes stale when a second caller appears",
    // caught on the first run rather than by the next reader.
    //
    // The same run fired `AudiobookItem` at *"lines covered ratio is 0.00"* and `PlaybackState` at
    // 0.00 on both counters, so every rule added by this task was shown to fail, in one run.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.BookPlaybackSettings*Companion"),
    ),
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.BookPlaybackSettings",
        "io.github.helios57.nitrosonic.media.AudiobookItem",
      ),
    ),
    // `BookSpeedController` -- the half of that split that *applies* the decision, and the one that
    // was gated by nothing at all until 2026-09-05. **20/20 = 1.0000 BRANCH, 28/29 LINE**,
    // instrumented (`BookSpeedControllerTest`, against a real `ExoPlayer`).
    //
    // 1.00 since the null-safe chain on Media3's non-null `mediaId` was folded away: it emitted a
    // decision no run could take, and that was the one branch this class was ever short.
    //
    // FALSIFIED 2026-12-22 by the code that remembers a pick until it is stored. With no test for a
    // pick that outlives its book, for a second pick during the first one's write and for a re-read
    // with nothing loaded, the class read 19/24 and `jacocoTestCoverageVerification` failed with
    // `branches covered ratio is 0.79, but expected minimum is 0.90`.
    //
    // And on 2026-09-05 by withholding the covering data rather than by raising the minimum:
    // with the instrumented `.ec` files stashed this reads **0/14** and
    // `jacocoTestCoverageVerification` fails with `branches covered ratio is 0.00, but expected
    // minimum is 0.90`. What it gates is worth naming: the speed and silence flag being re-applied
    // at every item transition (a song after a book otherwise plays at the book's speed, silently),
    // and the equality guard that stops a book-to-book transition writing one book's speed onto the
    // other's row.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.media.BookSpeedController"),
      requiresInstrumentedData = true,
    ),
    // 22/22 = 1.0000 BRANCH, instrumented -- `PlaybackConnection`, driven by `NitroPlaybackServiceTest`
    // in `:app` (see that suite's own doc for why it cannot live in this module, and `Jacoco.kt`'s
    // `mergedExecutionData` for why its `.ec` still lands here).
    //
    // It was 23/24 = 0.9583 until Task 5's fix round, and the two branches that went are the same
    // kind that went before them: `suspendCoroutine`'s `COROUTINE_SUSPENDED` check, whose other arm
    // is a synchronous resume a real IPC connection never takes, moved into
    // `PlaybackConnection$connect$1` -- a continuation class carrying no counters at all -- when the
    // install-after-connect code moved inside `connect()`. Nothing was excused; the arithmetic
    // changed because the code did.
    //
    // Three branches that used to sit here are gone rather than excused, and that is worth
    // recording because the fix improved the code: `release()`'s null-safe calls stayed uncovered
    // until a test released a connection that had never connected (which is what a UI does when the
    // user leaves before the service binds), `controller()`'s cached arm until a test asked for the
    // controller twice, and the ticker's `isActive` condition and `controller?.let` were deleted --
    // a loop that exits only by cancellation cannot take its condition's false arm, and a field
    // that is cleared only after the coroutine is cancelled cannot be null inside it. Two branches
    // that can never take their other arm are not safety; they are two uncoverable branches.
    //
    // **`PlaybackConnection$controller$2` is deliberately NOT here any more, and that is the honest
    // reading rather than a retreat.** The lambda measures 5/6 = 0.8333 BRANCH since the fix round,
    // and the sixth is the false arm of `connection === attempt` inside `invokeOnCompletion`. That
    // check is load-bearing -- without it, an attempt cancelled by `release()` completing *after* a
    // caller has already started its replacement would null out the replacement, and the next
    // `controller()` would build a third controller while the second stayed bound, which is exactly
    // the leak this round fixed. But its false arm needs the cancelled attempt to complete after the
    // replacement was assigned, and cancellation resumes through the main dispatcher: `release()`
    // posts the resume before any later caller can post its own `withContext` body, so on this
    // project's dispatcher the queue is always [resume, replacement]. No test this project can write
    // forces the other order. The lambda keeps its LINE rule below (7/7), so
    // `warnUngatedClasses` is satisfied -- a class matched by any rule is gated -- and this
    // paragraph is where the missing branch is recorded instead of being hidden under a 0.80 floor
    // that would permit a real one.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackConnection"),
      requiresInstrumentedData = true,
    ),
    // Plan 3 Task 5's fix round: the connection gate. 4/4 = 1.0000 BRANCH from **JVM data alone**
    // (`ControllerAccessPolicyTest`, five tests, no emulator), and the reason
    // `ControllerAccessPolicy` is a separate object rather than an `if` inside
    // `MediaLibrarySession.Callback.onConnect`: the decision about who may read this app's session
    // metadata -- which carries a non-expiring Subsonic credential -- is gated by the fast tier.
    //
    // The four branches are the rule: `isTrustedForMediaControl`, and the exact-name comparison
    // that lets the platform's own unattributable legacy caller through. Both arms of both are
    // driven, and both fail in opposite, visible directions -- accepting an untrusted controller
    // hands any local app a replayable credential, refusing the legacy caller kills hardware media
    // buttons on API 26 and 27.
    //
    // Falsified by withholding the covering test rather than by raising the minimum, for the reason
    // the Task 8a entry above spells out (JaCoCo rejects a minimum over 1.0 before it compares
    // anything, which proves nothing): with `ControllerAccessPolicyTest` moved aside, "Rule
    // violated for class io.github.helios57.nitrosonic.media.ControllerAccessPolicy: branches covered ratio is 0.00,
    // but expected minimum is 0.90", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.ControllerAccessPolicy"),
    ),
    // The adapter half of the same decision: 2/2 = 1.0000 BRANCH, instrumented, driven by
    // `ControllerAccessGateTest` -- which calls the real `onConnect` with a real `ControllerInfo`
    // for a package that is not this one, because `ControllerInfo` is Android-backed and there is
    // no Robolectric here.
    //
    // **The class moved in Plan 5 Task 4** and this include moved with it. Media3 takes exactly one
    // `MediaLibrarySession.Callback`, so `NitroPlaybackService$LibraryCallback` -- whose entire body
    // was `onConnect` -- became `io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback`, which serves the
    // browse tree as well. `warnUngatedClasses` is what caught the stale pattern, by name: *"this
    // floor currently enforces nothing: it matches no class in this module at all"*. A JaCoCo
    // include that stops matching does not fail; it silently gates nothing.
    //
    // It rides on the LINE rule further down as well (22/22), and it needs this one too rather than
    // only that one: `onConnect` is one `if`, so its two branches ARE the gate, and a LINE floor
    // over the whole class is satisfied by an `onConnect` that accepts everything.
    //
    // Falsified twice. By deleting the `if` -- `onConnect` reduced to `super.onConnect(session,
    // controller)` -- and running the device suite: `ControllerAccessGateTest`'s
    // `anAppThePlatformDoesNotTrustWithMediaControlIsRefused` and
    // `theSameConnectionIsRefusedOrAcceptedOnTheTrustFlagAlone` both went red (task-4-report.md).
    // And by moving `:core:media`'s connected `.ec` aside: "branches covered ratio is 0.50, but
    // expected minimum is 0.90". **0.50, not 0.00**, because `:app`'s device journey connects a
    // real controller and takes the accepting arm; it is the *refusing* arm that only this module's
    // suite reaches, which is exactly the arm a security gate is for.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback"),
      requiresInstrumentedData = true,
    ),
    // 1.0000 LINE on everything this task adds that a device can reach: `PlaybackConnection` 103/103
    // and its compiled lambdas (`controller$2` 7/7, `controller$2$1` 1/1, `listener$1` 5/5,
    // `connect$connected$1$1` 2/2, `startTicker$1` 1/1), `NitroPlayerFactory` 27/27, and the service's
    // `Companion` 1/1 (`sessionToken`). Its sibling `LibraryCallback` rode here at 6/6 until Plan 5
    // Task 4 replaced it; see the note at the include list below.
    //
    // **Two of those lambda names changed in Task 5's fix round, and the patterns had to move with
    // them.** `connect$2$1` became `connect$connected$1$1` when the `suspendCoroutine` result was
    // bound to a local so the install-after-connect code could follow it, and `controller$2$1` is
    // new -- the `async { connect() }` body. A JaCoCo `includes` pattern that stops matching does
    // not fail; it silently gates nothing, which is why `warnUngatedClasses` names every class no
    // rule matches on every run. It is what caught both of these, by name, with their measured
    // ratios. Read its output after any change that moves a lambda.
    //
    // `NitroPlayerFactory` has two branches in twenty-seven lines, so LINE is the counter that says
    // something about it. That matters more than the size suggests: those lines are the only place in this
    // project an `ExoPlayer` is built, and the one of them that attaches the 429 retry policy is
    // silent when it is missing. LINE is what notices a deleted builder call;
    // `PlayerConstructionTest` (JVM) is what notices a second builder appearing somewhere else.
    //
    // One of them looks like it should have brought a branch with it and did not. `create` grew a
    // `renderersFactory` parameter with a production default (see its own note: Media3 offers no
    // way to reach the audio processor chain after construction, so `GaplessTest` needs the seam
    // there rather than a player of its own), and Kotlin compiles that into a synthetic
    // `create$default` holding the default-value expression. JaCoCo's `KotlinDefaultArgumentsFilter`
    // removes the argument-mask branches from that method.
    // The line itself is covered because production calls `create()` and the instrumented gapless
    // suite calls `create(renderersFactory)`; note that this floor would NOT notice the first of
    // those disappearing (26/27 clears 0.90), so it is `NitrosonicDataSourceFactoryTest`
    // and `NitroPlaybackServiceTest` calling the no-argument form, not this rule, that keeps the
    // production shape exercised.
    //
    // Re-falsified after the change, not assumed to still hold: with `:core:media`'s own connected
    // `.ec` moved aside, "Rule violated for class io.github.helios57.nitrosonic.media.NitroPlayerFactory: lines covered
    // ratio is 0.00, but expected minimum is 0.90", BUILD FAILED, and green again once restored.
    //
    // `NitroPlaybackService*Companion` is listed by name rather than as `NitroPlaybackService*`,
    // deliberately: that pattern also matches `NitroPlaybackService` itself, which has its own rule
    // below at a lower minimum.
    //
    // Falsified by moving the connected run's `.ec` aside -- the only execution data these classes
    // have: "Rule violated for class io.github.helios57.nitrosonic.media.NitroPlayerFactory: lines covered ratio is 0.00,
    // but expected minimum is 0.90", BUILD FAILED, once per class.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.PlaybackConnection",
        "io.github.helios57.nitrosonic.media.PlaybackConnection*controller*2",
        "io.github.helios57.nitrosonic.media.PlaybackConnection*controller*2*1",
        "io.github.helios57.nitrosonic.media.PlaybackConnection*listener*1",
        // Deliberately `*connect*` and not `*connect*connected*1*1`: the suspend function's own
        // continuation class (`PlaybackConnection$connect$1`) carries zero counters of either kind,
        // so it can never move this ratio, and a pattern pinned to the lambda's exact spelling is
        // the thing that just went stale once. This one survives the body being rearranged again.
        "io.github.helios57.nitrosonic.media.PlaybackConnection*connect*",
        "io.github.helios57.nitrosonic.media.PlaybackConnection*startTicker*1",
        "io.github.helios57.nitrosonic.media.NitroPlayerFactory",
        "io.github.helios57.nitrosonic.media.NitroPlaybackService*Companion",
        // Plan 5 Task 6. `NitroPlaybackService$playFromSearch$1` -- the coroutine that answers the
        // Assistant's cold-start intent -- **6/6 LINE**, instrumented, from
        // `VoiceSearchJourneyTest`'s three intent tests in `:app`.
        //
        // **LINE and deliberately not BRANCH**, which is `NitroPlaybackService`'s own ruling one floor
        // down applied to its lambda: the class measures **3/6 BRANCH**, and all three misses are
        // the give-up arms -- `spokenQueue` answering `null`, which needs a library with nothing
        // expandable in it, and `session?.player` being null, which cannot happen because
        // `onStartCommand` only ever runs after `onCreate` built the session. A BRANCH floor at
        // 0.50 would permit anything, which is the vacuous shape this table exists to refuse.
        // What the LINE rule really holds is that the intent path *ran*: it is 0/6 the moment the
        // three intent journeys stop reaching it.
        "io.github.helios57.nitrosonic.media.NitroPlaybackService*playFromSearch*1",
        // `NitroPlaybackService$LibraryCallback` used to ride here at 6/6. Plan 5 Task 4 replaced it
        // with `io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback`, which has its own LINE rule below;
        // the pattern is deleted rather than left behind, because a pattern that matches nothing
        // gates nothing and reads exactly like one that does.
      ),
      requiresInstrumentedData = true,
    ),
    // `NitroPlaybackService` itself: **100/105 = 0.9524 LINE**, instrumented, measured 2026-12-22. It was
    // 27/31, 39/43 and 63/69 before that: the class takes something on with every plan, so read the
    // report rather than this line.
    //
    // The five lines that never run: `onTaskRemoved`'s four, which only the system calls, when a user
    // swipes the app away -- its *rule* is `TaskRemovalPolicy`, gated at 1.0000 by the fast tier
    // above -- and the lazy message of the `checkNotNull` over the launcher activity, which an
    // installed application always has. Without that check the notification would silently do
    // nothing when tapped.
    //
    // At this size 0.85 lets ten more uncovered lines through (100/117 = 0.8547 passes, 100/118
    // fails). It is where its author put it; somebody should decide whether it is still the number
    // they meant.
    //
    // No BRANCH rule, and that is the honest reading rather than an omission: the class measures
    // 16/40, because most of its branches are null-safe reads of things `onCreate` has always set and
    // the state machines of its launches. `warnUngatedClasses` is satisfied by the LINE rule, because
    // a class matched by any rule is gated.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.85"),
      includes = listOf("io.github.helios57.nitrosonic.media.NitroPlaybackService"),
      requiresInstrumentedData = true,
    ),
    // **`NitroPlaybackService$onCreate$N` is deliberately not gated, and that is a declaration rather
    // than an oversight** -- the same shape `:core:watchlink` uses for `DataLayerWatchLink`.
    // `warnUngatedClasses` names five of them on every run; measured at this commit,
    // instrumented: `$onCreate$2$1` 0/1, `$onCreate$5` 1/2, `$onCreate$5$1` 3/3, `$onCreate$6` 1/1,
    // `$onCreate$6$1` 6/6.
    //
    // A `"CLASS"` rule over `NitroPlaybackService*onCreate*` cannot hold them: two of the five measure
    // 0.00 and 0.50, so the rule would have to sit below 0.50 to be green, which is the vacuous
    // minimum this table exists to refuse.
    //
    // And a rule over only the covered ones would be **worse than none**, because these names are
    // assigned by the compiler in source order. Adding one `launch` above the collector renumbers
    // every lambda below it, and a pattern like `*onCreate*6*` would then silently gate a different
    // lambda -- or nothing, which a `"CLASS"`-element rule passes vacuously. A hand-written list
    // describing something the compiler derives is the drift this repository has already paid for
    // three times.
    //
    // What actually gates these bodies is a test rather than a counter:
    // `NitroPlaybackServiceTest.theSleepTimerTheAppInjectsStopsTheServicesPlayback` and
    // `theSleepTimerTurnsOnTheShakeSensorThatMakesTheGestureReachable` each fail if its collector
    // stops running. Do not silence the warning with a floor.
    // Plan 3 Task 9: `PlaybackLauncherKt` -- `launchQueue`, the one decision `PlaybackLauncher`
    // makes before it touches a `MediaController`. 2/2 = 1.0000 BRANCH and 1/1 LINE from **JVM data
    // alone** (`PlaybackLauncherTest`, six tests, no emulator), which is the entire reason it is a
    // top-level function rather than a private method: everything else in `PlaybackLauncher.play`
    // is a controller handshake that needs a bound media session, but *which item the caller asked
    // to start from* is what a user notices immediately when it is wrong -- tapping track 7 and
    // hearing track 1 -- and it should not cost a device run to notice. Same argument
    // `StreamRetryPolicy` and `ResumePolicy` above already make in this module.
    //
    // Falsified by withholding the covering test rather than by raising the minimum (at a measured
    // 1.0000 JaCoCo rejects a minimum over 1.0 before it compares anything, which proves nothing):
    // with `PlaybackLauncherTest` moved aside, "Rule violated for class
    // io.github.helios57.nitrosonic.media.PlaybackLauncherKt: branches covered ratio is 0.00, but expected minimum is
    // 0.90", BUILD FAILED.
    //
    // **`PlaybackLauncher` itself is gated by the rule below rather than by this one**, and on LINE
    // rather than BRANCH. Between Task 9 and Task 10 it was deliberately unlisted, at 0/2 BRANCH
    // and 0/12 LINE, and named with those ratios in `warnUngatedClasses`'s output on every run --
    // the shape a genuinely-deferred class should have. Task 10's journey is what reached it.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackLauncherKt"),
    ),
    // Often-played songs: what counts as a play (`PlayCountPolicy`) and what is kept, fetched and let
    // go of (`OftenPlayedPolicy`). JVM data alone. A wrong answer here is silent on a phone: it only
    // shows as mobile data spent, or as a favourite that does not play on the train.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.PlayCountPolicy",
        "io.github.helios57.nitrosonic.media.OftenPlayedPolicy",
      ),
    ),
    // ---- Plan 3 Task 6: audio focus, becoming-noisy, wake mode, and the content-type switch ----
    // `PlaybackAudioAttributes` 2/2 = 1.0000 BRANCH from **JVM data alone**
    // (`PlaybackAudioAttributesTest`, six tests, no emulator). That split is the entire reason this
    // object exists apart from the builder call it feeds: `contentTypeFor` takes an `Int` and
    // returns an `Int`, so spec section 5's one-line switch is gated by the fast tier while the
    // `AudioAttributes` construction around it is not. Same argument as `StreamRetryPolicy` behind
    // the Media3 error adapter and `ResumePolicy` behind the player.
    //
    // Two branches, and they are the whole decision: is this media type one of the two audiobook
    // types, or anything else. A wrong answer is **invisible at runtime** -- focus still works, the
    // app still pauses for a call -- and shows up only where nobody looks: a navigation prompt
    // ducking music but interrupting speech, and a car mixing a notification differently over each.
    //
    // Confirmed JVM-measurable by deleting both connected runs' `.ec` and running
    // `jacocoJvmCoverageVerification` alone: green, and this rule among the ones it evaluated.
    // Falsified by withholding the covering test rather than by raising the minimum (at a measured
    // 1.0000 JaCoCo rejects a minimum over 1.0 before it compares anything, which proves nothing --
    // see the Task 8a entry above): with `PlaybackAudioAttributesTest` moved aside, "Rule violated
    // for class io.github.helios57.nitrosonic.media.PlaybackAudioAttributes: branches covered ratio is 0.00, but
    // expected minimum is 0.90", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackAudioAttributes"),
    ),
    // The same class's 8/8 = 1.0000 LINE, JVM, and it gates something the BRANCH rule above cannot:
    // `of` is a branchless builder chain (`setUsage`, `setContentType`), and `USAGE_MEDIA` is what
    // puts this app on the *media* volume stream rather than the notification or assistant stream.
    // Per this table's own doc a LINE floor can only be moved by an added untested line, never by a
    // deleted covered one -- so what this really gates is the class drifting into an untested
    // block; the deleted-call case is `PlaybackAudioAttributesTest.the usage is always media`.
    // Falsified the same way, same run: lines covered ratio 0.00 against a minimum of 0.90.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.PlaybackAudioAttributes"),
    ),
    // `ContentTypeSwitcher` 4/4 and `PlaybackLauncher` 2/2 = 1.0000 BRANCH, instrumented.
    //
    // `ContentTypeSwitcher`'s four are two real decisions with both arms driven: the transition to
    // a null `mediaItem` (a cleared queue) and a null `MediaMetadata.mediaType` (any item built
    // without metadata -- `MediaItem.fromUri`, which is most of this module's own device fixtures).
    // It measured 5/6 as `mediaItem?.mediaMetadata?.mediaType ?: return`, where the middle safe call
    // on a *platform* type emitted a null check nothing can reach; that arm was deleted rather than
    // excused, which is the same treatment `PlaybackConnection`'s ticker got in Task 5.
    //
    // `PlaybackLauncher`'s two are `launchQueue(..) ?: return` -- Task 9 measured them 1/2 and
    // recorded the class as deliberately ungated, because every line of it needs a `MediaController`
    // bound to a real `NitroPlaybackService`. That is still true, and it is exactly what
    // `NitroPlaybackServiceTest` now does: this task pointed its `setQueueAndPlay` helper at the
    // production launcher instead of a hand-rolled `setMediaItems(items, 0, 0L)` (which is how
    // `startIndex` came to be applied nowhere), and added the empty-queue case, so both arms are
    // driven where they are applied.
    //
    // Falsified by moving both connected runs' `.ec` aside -- the only execution data either class
    // has: "Rule violated for class io.github.helios57.nitrosonic.media.ContentTypeSwitcher: branches covered ratio is
    // 0.00, but expected minimum is 0.90", BUILD FAILED, and the same for `PlaybackLauncher`.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.ContentTypeSwitcher",
        "io.github.helios57.nitrosonic.media.PlaybackLauncher",
      ),
      requiresInstrumentedData = true,
    ),
    // 6/6, 12/12 and 6/6 = 1.0000 LINE, instrumented: the same two classes plus
    // `PlaybackLauncher$play$2`, the compiled body of the `withContext(mainDispatcher)` block, which
    // is where the three controller calls actually live (`setMediaItems`, `prepare`, `play`) and
    // carries no BRANCH counter of its own. `*play*2`, not `$play$2`: a literal `$` in a pattern
    // never matches (this table's own doc, gotcha 3). `PlaybackLauncher$play$1` -- the suspend
    // continuation -- measures zero counters of either kind, so `warnUngatedClasses` skips it and no
    // rule could gate it, the same standing exception this module records for its `$Companion`s.
    //
    // Falsified with the same `.ec` files moved aside: lines covered ratio 0.00 for all three.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.ContentTypeSwitcher",
        "io.github.helios57.nitrosonic.media.PlaybackLauncher",
        "io.github.helios57.nitrosonic.media.PlaybackLauncher*play*2",
        // Plan 3 Task 12: the `coroutineScope { async { refreshIfUnknown() } .. }` block, 5/5, and
        // the `async` body itself, 1/1. LINE and deliberately not BRANCH -- `*play*items*1`
        // measures 6/8 branches and the two missing arms are the `coroutineScope`/`async` state
        // machine's own suspension points, not a decision anyone wrote. The decision that *is*
        // there -- negotiate only when the answer is unknown -- lives in `TranscodeOffsetSupport`
        // and is gated on BRANCH there.
        "io.github.helios57.nitrosonic.media.PlaybackLauncher*play*items*",
      ),
      requiresInstrumentedData = true,
    ),
    // Plan 3 Task 11. `ReplayGainPolicy` 12/12 = 1.0000 BRANCH from **JVM data alone** --
    // `ReplayGainPolicyTest`, twelve tests, no emulator -- which is the whole reason the decibel
    // arithmetic lives in a file with no Android import. The twelve are `gainDbFor`'s two elvis
    // arms, and `linearGain`'s null gain, `coerceIn`'s two bounds, the null peak, the `peak <= 0`
    // guard and `minOf`'s two arms.
    //
    // The `requiresInstrumentedData = false` is a measurement: with every project's `.ec` moved
    // aside, `jacocoJvmCoverageVerification` still evaluated 13 of this module's 30 floors and this
    // rule was among them, green.
    //
    // Falsified by withholding the test rather than by predicting what would happen -- and the
    // prediction was wrong, which is why it is worth writing the measured number here. This author
    // guessed 2/12 = 0.17, on the theory that `MediaItems`' instrumented tests would drive
    // `gainDbFor`'s two elvis arms. They do, but not into *this* task's execution data: with
    // `ReplayGainPolicyTest` moved aside, `jacocoJvmCoverageVerification` reports "Rule violated
    // for class io.github.helios57.nitrosonic.media.ReplayGainPolicy: branches covered ratio is **0.00**, but expected
    // minimum is 0.90", BUILD FAILED. No other JVM test in this module touches the class at all.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.ReplayGainPolicy"),
    ),
    // 10/10 and 14/14 = 1.0000 BRANCH, instrumented. Both classes are unreachable from the JVM
    // tier: `GainAudioProcessor` extends a Media3 `BaseAudioProcessor` and `ReplayGainController`
    // reads an `android.os.Bundle` off a `MediaItem`, and this project has no Robolectric.
    //
    // `GainAudioProcessor`'s ten are the empty-drain guard, `onConfigure`'s encoding check, the
    // identity fast path and `queueInput`'s per-sample loop with its two `coerceIn` bounds. The
    // encoding check's refusing arm is **not** reachable through the shipping pipeline -- Media3's
    // own `ToInt16PcmAudioProcessor` runs ahead of this one -- so it is driven directly by
    // `anEncodingThisStageCannotHandleIsRefusedRatherThanPassedThrough`, which is what took this
    // class from 9/10 to 10/10 rather than a floor low enough to tolerate the gap.
    //
    // `ReplayGainController`'s fourteen were sixteen until the same review: `mediaItem
    // ?.mediaMetadata?.extras` emitted an arm nothing can take (`MediaItem.mediaMetadata` is
    // non-null in Media3), and it was deleted rather than excused -- `ContentTypeSwitcher`'s
    // treatment, for `ContentTypeSwitcher`'s reason. `ProgressWriter.gainDbOf` had the identical
    // shape and lost two the same way, which is why that class's own floor above now measures
    // 22/22 where it measured 24/26.
    //
    // Falsified by moving the connected runs' `.ec` aside: "branches covered ratio is 0.00, but
    // expected minimum is 0.90", BUILD FAILED, for both.
    //
    // **Moving this module's own `code_coverage/` is not enough, and getting that wrong the first
    // time is what produced this paragraph.** `Jacoco.kt`'s `mergedExecutionData` reads *every*
    // project's `outputs/code_coverage`, so `:app`'s journey and `:core:database`'s suite still
    // credit these classes: with only `core/media`'s directory moved, `GainAudioProcessor` measured
    // 5/10 BRANCH and 16/22 LINE and `NitrosonicRenderersFactory` a full 13/13 LINE -- the rule fired
    // for two of the three classes and would have been recorded as falsified while the third was
    // not. Move `app/`, `core/database/` and `core/media/`'s together.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.GainAudioProcessor",
        "io.github.helios57.nitrosonic.media.ReplayGainController",
      ),
      requiresInstrumentedData = true,
    ),
    // 22/22, 9/9, 6/6 and 13/13 = 1.0000 LINE. `NitrosonicRenderersFactory` is here and in no BRANCH
    // rule because it has **no branches at all** -- a BRANCH rule over it would match a class with
    // zero counters of its own kind, which JaCoCo scores NaN and reports as "no violation" at every
    // minimum, the vacuous-floor shape this table's own doc describes.
    //
    // Gating those 13 lines matters more than the count suggests: they are the shipping audio
    // pipeline. Four of them put `GainAudioProcessor` into `DefaultAudioSink`'s processor chain --
    // the difference between ReplayGain being applied and being computed and thrown away -- and one
    // is the `buildVideoRenderers` override that makes spec section 11's *"Video"* non-goal a
    // property of the renderer array rather than a sentence.
    //
    // `ReplayGainPolicy` rides its LINE counter here rather than in the JVM-only rule above,
    // because these six lines are covered by both tiers and the merged report is where that shows.
    //
    // Falsified with **every** project's `code_coverage/` moved aside (see the rule above for why
    // this module's own is not enough): lines covered ratio 0.00 for `GainAudioProcessor`,
    // `ReplayGainController` and `NitrosonicRenderersFactory`, BUILD FAILED. `ReplayGainPolicy`'s LINE
    // stays at 6/6 there, because its own JVM test is untouched by that -- it is falsified by
    // withholding `ReplayGainPolicyTest` instead, which is recorded at its BRANCH rule above.
    //
    // That `NitrosonicRenderersFactory` measures 13/13 LINE from `:app`'s journey **alone** is itself
    // the useful fact in this rule: the production service really does build this renderer set.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.GainAudioProcessor",
        "io.github.helios57.nitrosonic.media.ReplayGainController",
        "io.github.helios57.nitrosonic.media.ReplayGainPolicy",
        "io.github.helios57.nitrosonic.media.NitrosonicRenderersFactory",
      ),
      requiresInstrumentedData = true,
    ),
    // `DefaultSurfaceResolver` 8/8 = 1.0000 LINE, instrumented. It arrived with Plan 5 Task 3 and
    // was the one class `warnUngatedClasses` still named on every run at Plan 3 Task 10 -- 8/8 and
    // gated by nothing, which is the *other* half of that warning's job: not only "this is
    // uncovered" but "this is covered and no rule is holding it there".
    //
    // LINE, not BRANCH, and this is the vacuous-rule case rather than a preference: the class is a
    // single expression that forwards four values into `BrowseSurfaces.of`, so it carries **no
    // BRANCH counters at all**, and a BRANCH rule over it would match only zero-total counters,
    // score NaN, and report no violation at every minimum. `SurfaceResolver` (the `fun interface`)
    // is listed beside it for the same reason `:core:cast`'s declaration-only types are: zero
    // counters of either kind, so it cannot move this ratio and `warnUngatedClasses` stops naming
    // it. All 8 of the counters under this rule are `DefaultSurfaceResolver`'s, so the floor is not
    // thereby vacuous.
    //
    // `requiresInstrumentedData`, measured rather than assumed: the covering test is
    // `DefaultSurfaceResolverTest` in this module's *instrumented* tier -- a `ControllerInfo` is
    // not constructible on the JVM. Falsified by withholding execution data rather than by raising
    // the minimum, since it measures 1.0000.
    //
    // **Re-measured by Plan 5 Task 4, and the recorded falsification changed.** When this entry was
    // written the class had no production consumer at all, so `:core:media`'s own `.ec` was its
    // only execution data and withholding that alone read 0/8. Task 4's `MediaModule` binds
    // `SurfaceResolver` to it and `NitrosonicLibraryCallback` calls it on every browse request, so
    // `:app`'s device journey now credits it too: with only `core/media`'s `code_coverage/`
    // withheld it reads **2/8 = 0.25** -- still red against this minimum, so the floor is still
    // falsified, but by a different margin than the sentence above claimed. This is the second
    // caller appearing in another module that CLAUDE.md's own section on stale falsifications
    // describes, caught by re-running it rather than by trusting it.
    //
    // It gained no branches: `surfaceOf` is still one expression, so the "no BRANCH counters"
    // argument above is unchanged -- re-checked in the merged report, `branch n/a`.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.browse.DefaultSurfaceResolver",
        "io.github.helios57.nitrosonic.media.browse.SurfaceResolver",
      ),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 5 Task 4: the browse tree on the wire -------------------------------------------
    // `BrowseItems` 23/23, `NitrosonicLibraryCallback$onGetChildren$1` 4/4 and
    // `NitrosonicLibraryCallback$onGetItem$1` 6/6 = 1.0000 BRANCH, instrumented. (`NitrosonicLibraryCallback`
    // itself carries the connection gate's 2/2 and is gated by its own rule further up, where the
    // argument for gating that decision on BRANCH belongs.)
    //
    // Instrumented, and not by preference: `androidx.media3.common.MediaItem` reaches
    // `android.net.Uri` and `android.os.Bundle`, which are unimplemented stubs in the JVM's
    // `android.jar` -- a plain unit test of this mapping throws *"not mocked"* and the only escape
    // is Robolectric, which spec sections 2 and 10 ban. Everything *decidable* off a device was
    // pushed above this boundary on purpose (`BrowseTree`, `BrowseExtras`, `BrowsePaging` are all
    // `:core:model`, all Tier 1), which is why what is left here is 23 branches of translation.
    //
    // The two lambda classes are where the interesting branches actually are: each is a decode that
    // can fail and a lookup that can miss, i.e. the difference between "this is not a folder" and
    // "this folder is empty" -- an answer a car renders differently and no other tier can observe.
    // Both arms of both are driven by `BrowseTreeBrowserTest`, over a real `MediaBrowser`.
    //
    // `*onGetChildren*1`, not `$onGetChildren$1`: a literal `$` in a pattern never matches (this
    // table's own doc, gotcha 3).
    //
    // Falsified by moving `:core:media`'s connected `.ec` aside -- the only execution data these
    // classes have: "Rule violated for class io.github.helios57.nitrosonic.media.browse.BrowseItems: branches covered
    // ratio is 0.00, but expected minimum is 0.90", BUILD FAILED, once per class.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.browse.BrowseItems",
        "io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback*onGetChildren*1",
        "io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback*onGetItem*1",
      ),
      requiresInstrumentedData = true,
    ),
    // `NitrosonicLibraryCallback$future$1` alone, at **0.85**, and this is the one floor Task 4 sets
    // below 0.90. It measures 6/7 = 0.8571 BRANCH, and the seventh branch cannot be reached by any
    // test: the class is the compiled body of `scope.launch { .. }`, and Kotlin's state machine
    // emits `when (label) { 0 -> ..; 1 -> ..; else -> throw IllegalStateException("call to
    // 'resume' before 'invoke'") }`. Only the coroutine machinery can produce that third arm, and
    // only by being broken. `:core:database`'s `RendererStore` entry above records the same
    // artefact and answers it by not gating BRANCH at all; this entry gates it at what it measures
    // instead, because the other six branches here are worth gating.
    //
    // Those six are real and both driven: the suspension either side of `block()`, and
    // `runCatching { .. }.getOrElse { .. }` in **both** directions -- the failure arm by
    // `aRepositoryFailureBecomesAnErrorResultRatherThanASilentEmptyScreen`, which closes the
    // database under the repository and asserts the browser receives an error result rather than a
    // blank list. That arm is the whole reason this helper exists.
    //
    // 0.85 and not lower: one more genuinely uncovered branch takes it to 6/8 = 0.7500 and fails.
    // Watched failing at 0.90 -- "Rule violated for class
    // io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback.future.1: branches covered ratio is 0.85, but
    // expected minimum is 0.90", BUILD FAILED -- and restored. It also fires with this module's
    // connected `.ec` withheld, at 0.00.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.85"),
      includes = listOf("io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback*future*1"),
      requiresInstrumentedData = true,
    ),
    // 1.0000 LINE, instrumented, on everything this task added to this module: `BrowseItems` 47/47,
    // and `NitrosonicLibraryCallback` 60/60 with its compiled lambdas (`onGetChildren$1` 7/7,
    // `onGetItem$1` 7/7, `future$1` 3/3).
    //
    // `DefaultSurfaceResolver` is deliberately **not** listed here: Plan 3 Task 10's ungated-class
    // sweep gave it a rule of its own, above, and Task 4 dropped its own duplicate rather than
    // shipping a second rule over one class. What Task 4 owed it instead was a re-measurement, and
    // that is recorded at that rule.
    //
    // `NitrosonicLibraryCallback*` matches the outer class and all three lambdas; the suspend
    // continuation classes it also matches carry zero counters of either kind, so they can never
    // move this ratio -- the standing exception this module already records for its `$Companion`s.
    //
    // Falsified by moving `:core:media`'s connected `.ec` aside -- all six classes fired, BUILD
    // FAILED. The **residual ratios are recorded rather than rounded to zero**, because two of them
    // are not zero and a comment that said they were would be the stale-falsification shape
    // CLAUDE.md describes: `BrowseItems` 0.00, `NitrosonicLibraryCallback` **0.45**, `.future.1` 0.00,
    // `.onGetChildren.1` 0.00, `.onGetItem.1` 0.00. The non-zero one comes from `:app`'s own device
    // journey, which starts the real service: that builds the callback and connects a controller
    // through it, and `Jacoco.kt` globs every project's `.ec`. So this floor is enforced by two
    // suites, and withholding either one alone is not enough to fire the whole rule.
    //
    // **`$onSetMediaItems$2` is inside this glob and took the whole rule red**, at LINE 10/12 =
    // 0.8333, which is how this floor came to be one of the five failing on master. The two missing
    // lines were the Assistant's *already-connected* path -- `onSetMediaItems` carrying a
    // `requestMetadata.searchQuery` instead of a usable media id -- and **nothing in the repository
    // had ever set `requestMetadata` at all**. `VoiceSearchJourneyTest` drives the *cold* half of
    // the same feature (an `ACTION_MEDIA_PLAY_FROM_SEARCH` intent into `onStartCommand`) and
    // `BrowseSearchBrowserTest` calls `spokenQueue` directly, so the feature looked well covered
    // from either end while the branch joining them was dead. `BrowsePlaybackTest`'s two spoken
    // tests close it at 12/12, and the first of them pins the *precedence* the source comment
    // claims rather than only that a query is read: the item carries a real, expandable album id
    // and the answer is the book the query names.
    //
    // Re-falsified this round by withholding those two tests and **re-running the device suite**
    // (an `@Ignore` alone leaves JaCoCo crediting the old `.ec`, which measures nothing):
    // `$onSetMediaItems$2` drops to 10/12, "Rule violated for class
    // io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback.onSetMediaItems.2: lines covered ratio is 0.83,
    // but expected minimum is 0.90", BUILD FAILED. Restored.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.browse.BrowseItems",
        "io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback*",
      ),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 4 Task 3: chapters out of the file's own bytes ---------------------------------
    // The Android-free half, gated on the FAST tier: `ChapterAssembly` BRANCH **25/26 = 0.9615**
    // and `BookTimeline` BRANCH **24/24 = 1.0000**, from `./gradlew :core:media:testDebugUnitTest`
    // alone -- confirmed by `jacocoJvmCoverageVerification`, which reads no `.ec` at all. That
    // split is the whole reason these two objects exist apart from `ChapterReader`: sorting, end
    // filling, de-duplication and chapter navigation are the parts most likely to be subtly wrong,
    // and a mutation to any of them costs seconds here rather than an emulator boot.
    //
    // The one missed branch is unreachable and stays in the denominator honestly: the `?.` the
    // compiler emits after `String.trim()` in `title?.trim()?.takeIf { it.isNotEmpty() }` can never
    // take its null path, because `trim()` returns a non-null `String`. Exactly
    // `StreamRetryPolicy`'s situation at the top of this entry, and 0.90 leaves that single dead
    // branch of room and no more -- one genuinely-uncovered branch takes this to 24/26 = 0.9231,
    // two to 23/26 = 0.8846 and fails.
    //
    // **Falsified by withholding tests and re-running, per rule. Every number below is measured,
    // and two of them are not the numbers this comment first predicted.**
    //
    //   * `ChapterAssembly`: withholding `a duplicate that carries nothing the first one lacked
    //     leaves it alone` -- the only test that observes either `&&` in the de-duplication `when`
    //     with its left half true and its right half false -- gives **23/26 = 0.88**, BUILD
    //     FAILED, message *"branches covered ratio is 0.88, but expected minimum is 0.90"*.
    //   * `BookTimeline`: withholding `a book with no files has an empty timeline and no
    //     navigation` ALONE leaves it at **22/24 = 0.9167** and green -- the near-miss, and it is
    //     the point. Withholding `a position past the final chapter's end still answers the final
    //     chapter` as well takes it to **21/24 = 0.8750**, BUILD FAILED.
    //
    // Two withheld tests rather than one, because one is not enough here and guessing which one
    // would have been wrong: `chapterAt is scoped to the item it was asked about` was the first
    // candidate, and withholding it changes nothing at all -- the empty-timeline test reaches the
    // same `inItem.isEmpty()` arm. That is the "second caller" failure this table's own rule about
    // stale falsifications describes, met while writing the falsification rather than a year later.
    //
    // `RawChapter`, `BookFile`, `BookChapter` and the two synthetic `sortedBy` comparator classes
    // ride along with **no BRANCH counter of their own**, included so `warnUngatedClasses` has
    // nothing to say and gating nothing -- the same answer `ReplayGain` and `BookSettings` get.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.ChapterAssembly",
        "io.github.helios57.nitrosonic.media.ChapterAssembly*",
        "io.github.helios57.nitrosonic.media.RawChapter",
        "io.github.helios57.nitrosonic.media.BookTimeline",
        "io.github.helios57.nitrosonic.media.BookTimeline*",
        "io.github.helios57.nitrosonic.media.BookFile",
        "io.github.helios57.nitrosonic.media.BookChapter",
      ),
    ),
    // The same objects' LINE -- `ChapterAssembly` **21/21**, `BookTimeline` **40/40**,
    // `BookChapter` **9/9**, each synthetic comparator **1/1**, all 1.0000 on JVM data alone -- and
    // it is not redundant with the BRANCH rule above, for the reason `PlaybackQueue` and
    // `:core:model`'s `Chapter` both carry the pair: the parts of these objects that are
    // *statements* move no branch when the sole assertion on them is deleted. `BookChapter
    // .durationMs`'s clamp is the sharp case -- `endInItemMs - startInItemMs` and the same
    // expression with `.coerceAtLeast(0L)` compile to the same branch count in this class.
    //
    // Falsified, and it fires exactly where the BRANCH rule cannot -- **and it took two withheld
    // tests, not the one predicted**. `a chapter whose atoms run backwards has a zero duration
    // rather than a negative one` alone leaves `BookChapter` at **9/9 = 1.0000 and green**,
    // because `a multi-file book whose files also carry chapters is neither of the easy cases`
    // maps `durationMs` over all five of its entries and is a second reader of the same line.
    // Withholding both puts `BookChapter` at **8/9 = 0.8889**, BUILD FAILED, **while the BRANCH
    // rule above stays green at `BookTimeline` 24/24** -- `BookChapter` carries no BRANCH counter
    // at all, so nothing else in this table can see that line.
    //
    // `RawChapter` and `BookFile` are deliberately absent: bodiless `data class`es, and a LINE
    // floor over a declaration is a floor that cannot fail.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.ChapterAssembly",
        "io.github.helios57.nitrosonic.media.ChapterAssembly*",
        "io.github.helios57.nitrosonic.media.BookTimeline",
        "io.github.helios57.nitrosonic.media.BookTimeline*",
        "io.github.helios57.nitrosonic.media.BookChapter",
      ),
    ),
    // `ChapterRepository` BRANCH **2/2 = 1.0000**, instrumented: Room and a real Navidrome, so
    // there is no JVM tier for it at all. Those two branches are the `findScan(..)?.let`
    // short-circuit -- the decision that makes "this file has no chapters" a *remembered* answer
    // rather than an HTTP round trip into a `moov` atom every time a screen opens.
    //
    // Falsified by moving `:core:media`'s connected `.ec` aside and running the full gate:
    // *"Rule violated for class io.github.helios57.nitrosonic.media.ChapterRepository: branches covered ratio is
    // 0.00, but expected minimum is 0.90"*, BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.ChapterRepository",
        "io.github.helios57.nitrosonic.media.ChapterRepository*",
      ),
      requiresInstrumentedData = true,
    ),
    // LINE for the two Media3/Room-shaped classes -- `ChapterReader` **19/19**, its `read`
    // continuation **9/9**, `ChapterRepository` **34/34**, all 1.0000 against merged data.
    //
    // **`ChapterReader` deliberately carries no BRANCH rule, and the number is written down rather
    // than rounded away: 14/18 = 0.7778.** All four missed branches are branches the *seeded
    // corpus* cannot take, not branches nobody tested:
    //
    //   * `entry.endTimeMs.takeIf { it != C.TIME_UNSET }` -- two of them. With
    //     `setMediaSourceFactory` wired the sentinel never arrives, which is the entire point of
    //     the line; the only way to cover it is to break the wiring the class exists to get right.
    //   * `entry.title?.value` -- no chapter atom in the corpus is untitled.
    //   * `group.getFormat(..).metadata ?: continue` -- every track format in these four files
    //     carries metadata.
    //
    // A BRANCH rule at any minimum this table would accept is therefore either red on correct code
    // or below 0.78, and this table's own doc rules out a number the check cannot fail at. LINE
    // gates what is left, which is every statement in the read path.
    //
    // Falsified by moving `:core:media`'s connected `.ec` aside and running the full gate: all
    // three fire at **0.00** -- `ChapterReader`, `ChapterReader.read.2` and `ChapterRepository`,
    // each *"lines covered ratio is 0.00, but expected minimum is 0.90"* -- BUILD FAILED.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.ChapterReader",
        "io.github.helios57.nitrosonic.media.ChapterReader*",
        "io.github.helios57.nitrosonic.media.ChapterRepository",
        "io.github.helios57.nitrosonic.media.ChapterRepository*",
      ),
      requiresInstrumentedData = true,
    ),
    // Plan 4 Task 5. `SmartRewind` **10/10 = 1.0000 BRANCH from JVM data alone** --
    // `SmartRewindTest`, thirteen tests, no emulator, no Android type anywhere in the file. Eight
    // of the ten are the band table read from both sides (four thresholds, each asserted at
    // `threshold - 1` and at `threshold`); the other two are `resumePositionMs`'s clamp.
    //
    // **1.00 and not 0.90, because there is nothing in this class a test cannot reach.** This
    // table's own doc rules out a floor a check cannot fail at, and it rules in the opposite too:
    // 0.90 on ten branches passes at 9/10, so it would tolerate losing a whole boundary. Contrast
    // `StreamRetryPolicy` above, whose 0.90 exists to leave room for one genuinely unreachable
    // branch -- `SmartRewind` has none, and an arm that was going to be one (an `awayMs < 0L`
    // guard in front of the table) was deleted rather than gated: removing it changes the answer
    // at no input at all, `Long.MIN_VALUE` included, so it was a branch this rule would have
    // scored 2/2 while no mutation could redden it. See `SmartRewind`'s own KDoc.
    //
    // FALSIFIED, not assumed: `@Disabled` on the three tests that reach `resumePositionMs`'s
    // taken clamp -- `a rewind never goes past the start of the file`, `a negative stored position
    // is treated as the start` and `a stored position at the bottom of the range does not wrap
    // into the far future` -- drops it to **9/10 = 0.90** and `jacocoJvmCoverageVerification`
    // fails with "Rule violated for class io.github.helios57.nitrosonic.media.SmartRewind: branches covered ratio is
    // 0.90, but expected minimum is 1.00". Three, because that is the minimum: every other branch
    // in the class is reached by more than one test, which is what "both sides of every boundary"
    // buys and is also why 0.90 here would have needed five withheld tests to fire.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.media.SmartRewind"),
    ),
    // The decisions `NitroPlayer`, `ProgressWriter` and `SleepTimerController` ask for, kept out of
    // those classes so that this tier can hold them: `PauseRewind` 8/8, `ProgressGate` 2/2,
    // `ChapterStopKt` 4/4 and `FinishedFlag` 6/6 BRANCH, from JVM data alone.
    //
    // FALSIFIED, `@Disabled` on the named tests, in two runs:
    //   - `PauseRewindTest`'s `music never rewinds` -> 7/8 = 0.87.
    //   - both `ProgressGateTest` tests -> 0/2.
    //   - `ChapterStopTest`'s `no end ahead, another file, or nothing loaded has no stop` alone left
    //     `ChapterStopKt` at 4/4: the two other cases walk past ends that are behind and in other
    //     files on their way. All three -> 0/4.
    // `FinishedFlag` was not withheld. It was mutated instead (the tolerance made one-sided), and
    // `listening on from a place that was marked finished by hand clears it` went red.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.PauseRewind",
        "io.github.helios57.nitrosonic.media.ProgressGate",
        "io.github.helios57.nitrosonic.media.ChapterStopKt",
        "io.github.helios57.nitrosonic.media.FinishedFlag",
      ),
    ),
    // Plan 4 Task 8, the sleep timer's two Android-free halves. **8/8 and 14/14 = 1.0000 BRANCH
    // from JVM data alone** -- `SleepTimerFadeTest` (7 tests) and `ShakeDetectorTest` (12), no
    // emulator, which is what `requiresInstrumentedData = false` claims here and what the split in
    // this task is *for*: the fade ramp and the shake decision are arithmetic, and gating them on
    // the fast tier is why `SleepTimerController` and `ShakeSensor` are allowed to be thin.
    //
    // `SleepTimerFade`'s eight are `volumeFor`'s four arms and their guards -- the `fadeMs <= 0`
    // divide-by-zero arm (both of its own halves), the `remainingMs >= fadeMs` boundary and the
    // negative-remaining clamp. `ShakeDetector`'s fourteen are the threshold test, the minimum peak
    // gap, the sliding window's two conditions and the required-peak count, every one of them
    // asserted at two values of its own parameter.
    //
    // `ShakeDetector` measured 14/16 = 0.8750 when it landed, and the two missing branches were the
    // `peaks.isNotEmpty()` inside `while (peaks.isNotEmpty() && ..)` -- unreachable, because the
    // sample just added is always inside its own window. The line is now a `size > 1` test whose
    // false arm a single peak takes, so the pair is covered rather than excused; see that line's
    // own comment.
    //
    // Falsified by withholding both JVM test classes: `SleepTimerFade` and `ShakeDetector` each
    // fire at *"branches covered ratio is 0.00, but expected minimum is 0.90"*, BUILD FAILED.
    // Nothing else in either tier touches them -- `SleepTimerController` calls
    // `SleepTimerFade.volumeFor`, but that is instrumented data, which
    // `jacocoJvmCoverageVerification` does not read.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.SleepTimerFade",
        "io.github.helios57.nitrosonic.media.ShakeDetector",
      ),
    ),
    // `SleepTimerController` **41/42 = 0.9762 BRANCH**, instrumented. Unreachable from the JVM tier:
    // it drives a Media3 `Player` through a real countdown, and this project has no Robolectric.
    //
    // The 42 are what the timer decides: which arm of `SleepTimerRequest` was asked for, whether a
    // shake lands inside the grace window, whether the file named by an "until this position"
    // request is still the one playing, whether the countdown has run out, whether the state says
    // `isFading`, and each of `extend`'s three countdown arms. It measured **55/70 = 0.7857** when
    // it landed; the fifteen that went were not covered by new tests but *deleted* -- three
    // nullable fields expressing one two-armed choice produced an elvis inside a branch that had
    // just proved it non-null, a `player ?: return` in a ticker that only runs while attached, and
    // a `speed.takeIf { it > 0f }` guarding a value `PlaybackParameters`'s own constructor refuses
    // to make non-positive. Six more came from tests that were missing rather than impossible: a
    // shake *before* the deadline, and an extension of an end-of-chapter timer.
    //
    // The one still missing is the `null` arm of `extend`'s `when (val current = countdown)` as the
    // compiler lays it out; the arm's own body is covered (a shake after firing takes it), so this
    // is an exhaustiveness edge rather than an untested case.
    //
    // `SleepTimerController$begin$1` is the ticker's own coroutine body, **2/2**: the
    // `while (tick(..))` that stops when the countdown ends. It is named by the `*begin*1` pattern
    // rather than left to ride along, because it is the loop that makes the fade a ramp rather than
    // one step.
    //
    // Falsified by moving every project's `code_coverage/` aside (this module's own is not enough
    // -- see the ReplayGain rule above for the measurement that proves it): *"branches covered
    // ratio is 0.00, but expected minimum is 0.90"* for both classes, BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.SleepTimerController",
        "io.github.helios57.nitrosonic.media.SleepTimerController*begin*1",
      ),
      requiresInstrumentedData = true,
    ),
    // **`ShakeSensor` deliberately carries no BRANCH rule, and the number is written down rather
    // than rounded away: 10/14 = 0.7143.** All four missed branches are ones this device cannot
    // take, not ones nobody tested:
    //
    //   * `getSystemService(SENSOR_SERVICE) as? SensorManager` -- the null arm needs a platform
    //     with no sensor service at all.
    //   * `val manager = manager ?: return` and `getDefaultSensor(TYPE_ACCELEROMETER) ?: return` --
    //     `theDeviceHasTheAccelerometerThisClassAsksFor` measures that `muplay37` has one, which is
    //     exactly why these two arms are out of reach here.
    //   * `manager?.` inside `stop`'s `listener?.let { .. }` -- unreachable for the same reason: a
    //     listener can only exist if a manager did.
    //
    // A BRANCH rule at any minimum this table would accept is therefore either red on correct code
    // or below 0.72, and this table's own doc rules out a number the check cannot fail at. LINE
    // gates what is left, and what is left is all of it: **17/17** for `ShakeSensor`, **3/3** for
    // `ShakeSensor$start$1` (the anonymous `SensorEventListener`).
    //
    // That 3/3 is the point of the shape rather than a lucky number. The listener used to hold the
    // unpacking -- three array indices and a nanoseconds-to-milliseconds divide -- and measured
    // **1/9 LINE**, because `SensorEvent` has no public constructor and no test can synthesise a
    // jolt without the emulator console changing global device state. The body moved to
    // `ShakeSensor.onSample`, which `ShakeSensorTest` drives directly; the callback is now two
    // expression bodies a still device covers.
    //
    // `SleepTimerController` and its nested types ride this rule's LINE counter: **76/76** for the
    // class itself, and 1/1 apiece for `$Companion`, `$Attachment`, `$Countdown$Until` and
    // `$Countdown$AtPosition` -- holders and `data class`es with no bodies, matched by the `*`
    // pattern so `warnUngatedClasses` has nothing to say about them.
    //
    // Falsified by moving every project's `code_coverage/` aside: *"lines covered ratio is 0.00,
    // but expected minimum is 0.90"* for `ShakeSensor`, `ShakeSensor.start.1` and
    // `SleepTimerController`, BUILD FAILED.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.ShakeSensor",
        "io.github.helios57.nitrosonic.media.ShakeSensor*",
        "io.github.helios57.nitrosonic.media.SleepTimerController",
        "io.github.helios57.nitrosonic.media.SleepTimerController*",
      ),
      requiresInstrumentedData = true,
    ),
    // ---- Plan 4 Task 6: the resume, the snapshot and what "carry on" means --------------------
    // PLACEHOLDER-MEASUREMENTS -- replaced below once the merged report exists.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.AudiobookResumePolicy"),
    ),
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.media.AudiobookResumePolicy", "io.github.helios57.nitrosonic.media.AudiobookItem"),
    ),
    // The four rules below replace the two PLACEHOLDER ones this block shipped with. They were
    // never re-measured, and three of the five violations that had `:core:media`'s emulator-tier
    // gate red on master were theirs. Every number here is measured on this commit, per class, from
    // `core/media/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml`.
    //
    // `AudiobookSnapshot` **14/14 = 1.0000 BRANCH**, instrumented. `$start$1`, `$start$1$2` and
    // `$refresh$1` carry no BRANCH counter at all, so this rule gates exactly the outer class; the
    // one lambda that does carry branches is excluded and gated below at its own honest ceiling.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.AudiobookSnapshot",
        "io.github.helios57.nitrosonic.media.AudiobookSnapshot*",
      ),
      excludes = listOf("io.github.helios57.nitrosonic.media.AudiobookSnapshot*start*1*1"),
      requiresInstrumentedData = true,
    ),
    // **`AudiobookSnapshot$start$1$1` BRANCH 1/2 = 0.5000, and 1/2 is the ceiling.** This is the
    // three-argument `combine` transform -- `{ bookIds, progress, settings -> build(...) }` -- which
    // takes a `suspend` type, so Kotlin compiles it to a `SuspendLambda` whose `invokeSuspend`
    // opens with the coroutine state machine's own dispatch. Read out of the class file:
    //
    //     29: aload_0
    //     30: getfield      #61   // Field label:I
    //     33: tableswitch   { 0: 52, default: 68 }
    //     52: ...            // the body: access$build(this$0, p1, p2, p3), areturn
    //     68: new           #75   // class java/lang/IllegalStateException
    //     72: ldc           #77   // String call to 'resume' before 'invoke' with coroutine
    //     77: athrow
    //
    // The body has **no suspension point** -- `build` is an ordinary private function, and nothing
    // in the compiled method ever writes `label` -- so `label` is 0 on every entry and the
    // `default` arm is the compiler's guard against a resume that cannot happen. It is the
    // synthetic-unreachable-arm family this module already records for `StreamRetryPolicy`'s `?.`
    // after `trim()` and for `CastRoute.Proxied`'s defaulted constructor parameter, and the
    // resolution is the same: leave the dead arm in the denominator and set the floor to the real
    // ceiling rather than excusing the class out of the table.
    //
    // 0.50 still gates something, which is why this is a rule and not an exclusion: the ratio is
    // 1/2 or 0/2 and nothing else, and **0/2 is "the collector never emitted"** -- a snapshot whose
    // `combine` never ran, which is precisely the cold-snapshot defect this class exists to
    // prevent. Falsified by raising the minimum to 0.60: "Rule violated for class
    // io.github.helios57.nitrosonic.media.AudiobookSnapshot.start.1.1: branches covered ratio is 0.50, but expected
    // minimum is 0.60", BUILD FAILED. Restored.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.50"),
      includes = listOf("io.github.helios57.nitrosonic.media.AudiobookSnapshot*start*1*1"),
      requiresInstrumentedData = true,
    ),
    // **`ResumptionQueue` BRANCH 7/8 = 0.8750**, instrumented, and the eighth arm is dead.
    //
    // It read **6/8 = 0.7500** against a 0.90 floor until this round, and what the seventh branch
    // turned out to be is worth more than the number. `mostRecent`'s filter is
    // `.firstOrNull { it.hasStarted && !it.isFinished }`, and the `isFinished == true` arm -- the
    // guard that stops *"carry on"* resuming a book the listener has finished -- **had never once
    // been evaluated**, with all eight of `ResumptionQueueTest`'s tests running. Including
    // `aFinishedBookIsNotWhatYouCarryOnWith`, which is named for exactly that guard:
    // `BookSummaries.order` groups the shelf in-progress, then unstarted, then finished **last**,
    // and `firstOrNull` stops at its first match, so on any shelf holding an in-progress book the
    // finished one is never looked at. That test passes on the ordering and stays green if
    // `&& !it.isFinished` is deleted. `aShelfWhoseOnlyStartedBookIsFinishedHasNothingToCarryOnWith`
    // is the test that actually asks the question, and it took this line to 4/4.
    //
    // The **eighth** arm stays in the denominator honestly and 0.87 is the ceiling: it is the
    // `index < 0` half of `return if (index < 0) null else PlaybackQueue.of(files, startIndex = index)`.
    // Re-verified against `AudiobookRepository` rather than taken from the source comment, and the
    // comment was right for a reason it did not state: `BookSummaries.summarise` computes
    // `positionMs` from `currentFileIndex`, which is `-1` exactly when no file of the book carries a
    // progress row -- and then `positionMs == 0`, so `hasStarted` is false and the filter above
    // never yields the book. `hasStarted == true` therefore *implies* `resumeFileId != null`, and
    // `resumeFileId` reads its id out of the same `filesOf(bookId)` list `files(bookId)` reorders
    // and maps id-preservingly. So under any single consistent snapshot the index is found.
    //
    // It is reachable only by a `replaceLibraryContents` landing **between** `mostRecent`'s three
    // separate reads, which no test can schedule -- untestable rather than impossible, which is the
    // honest way to say it and is not what the source comment said. Falsified by raising the
    // Falsified twice, both watched. **By withholding the test**, with the device suite re-run:
    // 6/8 = 0.7500, "Rule violated for class io.github.helios57.nitrosonic.media.ResumptionQueue: branches covered
    // ratio is 0.75, but expected minimum is 0.87", BUILD FAILED -- which is master's own number,
    // so the test is exactly what closes the gap. **And by raising the minimum** to the 0.90 it had
    // before this round, which is the falsification that matters for the dead arm, since no test
    // can move it: "branches covered ratio is 0.87, but expected minimum is 0.90", BUILD FAILED.
    // Both restored.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.87"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.ResumptionQueue",
        "io.github.helios57.nitrosonic.media.ResumptionQueue*",
      ),
      requiresInstrumentedData = true,
    ),
    // LINE for the whole family, instrumented: `AudiobookSnapshot` **41/41**, `ResumptionQueue`
    // **11/11**, `AudiobookSnapshot$start$1$2` and `$refresh$1` 1/1, and
    // `NitrosonicLibraryCallback$onPlaybackResumption$1` **12/12** -- all 1.0000.
    //
    // `AudiobookSnapshot$start$1` is excluded and gated at its own ceiling below. The exclude glob
    // takes `$start$1$1` with it (it ends in `1`); that class is 1/1 LINE and the rule below holds
    // it at the same 0.85, so nothing stops being gated.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.AudiobookSnapshot",
        "io.github.helios57.nitrosonic.media.AudiobookSnapshot*",
        "io.github.helios57.nitrosonic.media.ResumptionQueue",
        "io.github.helios57.nitrosonic.media.ResumptionQueue*",
        "io.github.helios57.nitrosonic.media.browse.NitrosonicLibraryCallback*onPlaybackResumption*1",
      ),
      excludes = listOf("io.github.helios57.nitrosonic.media.AudiobookSnapshot*start*1"),
      requiresInstrumentedData = true,
    ),
    // **`AudiobookSnapshot$start$1` LINE 6/7 = 0.8571, and 6/7 is the ceiling.** The seventh line is
    // the closing brace of `start`'s `scope.launch { .. }` -- the lambda's normal return, which is
    // reached only if `collect` returns. Read out of the class file, where `line 124` is the whole
    // of offsets 137-141:
    //
    //     120: invokeinterface  Flow.collect:(FlowCollector;Continuation;)Object;
    //     125: dup
    //     126: aload_2          // COROUTINE_SUSPENDED
    //     127: if_acmpne 137
    //     130: areturn          // suspended
    //     137: pop
    //     138: getstatic        Field kotlin/Unit.INSTANCE
    //     141: areturn          // <- line 124, reached only when collect returned normally
    //
    // The three flows it combines are `AudiobookRepository.observeAudiobookItems()`,
    // `MediaProgressDao.observeAll()` and `BookSettingsDao.observeAll()` -- all Room `@Query` flows,
    // which never complete. `combine` completes only when every upstream does, so `collect` never
    // returns normally; `stop()` cancels it, and a cancellation leaves through the exception path,
    // not through line 124. No test can reach it and the class is not restructured to hide it --
    // moving the body into a `private suspend fun` relocates the same unreachable return into
    // another synthetic class and gates less.
    //
    // 0.85 still gates the six lines that do run: it fires at 5/7 = 0.7143, so losing any real line
    // of the collector reddens it. Falsified by raising the minimum to 0.90 -- the value it had
    // before this round: "Rule violated for class io.github.helios57.nitrosonic.media.AudiobookSnapshot.start.1: lines
    // covered ratio is 0.85, but expected minimum is 0.90", BUILD FAILED. Restored.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.85"),
      includes = listOf("io.github.helios57.nitrosonic.media.AudiobookSnapshot*start*1"),
      requiresInstrumentedData = true,
    ),
    // `QueueSnapshotKt` -- `playNextIndexIn`, `canRemoveFrom` and `canMoveWithin`: the three rules
    // that decide which play-queue edits exist at all. They are top-level `internal` functions
    // rather than members of `QueueSnapshot` because two callers need them and only one of them
    // has a snapshot: the screen decides whether to *draw* a control from the snapshot it is
    // looking at, and `QueueEditor` decides whether to *send* it from the live controller. Media3
    // throws `IllegalSeekPositionException` out of the controller for an index that has gone out
    // of range -- it does not ignore it -- so both ends have to agree about which indices are
    // real, and agreeing is what one shared function is for.
    //
    // MEASURED 2026-09-06: 10/10 = 1.0000 BRANCH, 3/3 LINE, from **JVM data alone**
    // (`QueueSnapshotTest`, eleven tests, no emulator). `requiresInstrumentedData` is deliberately
    // absent.
    //
    // 10/10 rather than 10/12 because a branch that could not be reached was **deleted rather than
    // floored around**: `playNextIndex` had an `if (items.isEmpty()) 0 else ..` in front of its
    // clamp, and on an empty queue `coerceIn(0, 0)` already answers 0 whatever `currentIndex`
    // holds. That guard's own KDoc records the measurement. Note what this means for the other
    // direction, which CLAUDE.md has now cost this repository twice: the *clamp itself* compiles
    // to `Math.max`/`Math.min` and carries **no JaCoCo branch counter**, so the tests that prove
    // "append" is `items.size` and not the last index move no number here. They are not redundant;
    // this floor simply cannot see them.
    //
    // `QueueSnapshot` has 10 of its own since 2026-12-22, whether what comes next can be shuffled and
    // how long it plays: 10/10. `QueueSnapshot.Companion` and `QueueItem` have none, and are named so
    // `warnUngatedClasses` has nothing to say about them on every run.
    //
    // FALSIFIED three ways, all measured with `@Disabled` and
    // `:core:media:jacocoTestReport --rerun-tasks`, none of them predicted:
    //
    //   `moving a row to where it already is is not a move` withheld            -> 9/10 = 0.9000
    //   `a row that is on the queue can be removed and one past the end cannot` -> 9/10 = 0.9000
    //   both move tests withheld together                                       -> 4/10 = 0.4000
    //
    // The minimum is **1.00 and not this table's usual 0.90 precisely because of the first two
    // rows**: at 0.90 a single withheld test lands exactly *on* the floor and passes, so the floor
    // would defend neither of the two tests it exists for. There is no unreachable counter here to
    // buy margin for -- all ten branches are reached -- so 1.00 is the honest number and any new
    // untested branch in these three functions fires it.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.media.QueueSnapshotKt",
        "io.github.helios57.nitrosonic.media.QueueSnapshot",
        "io.github.helios57.nitrosonic.media.QueueSnapshot.Companion",
        "io.github.helios57.nitrosonic.media.QueueItem",
        // Where an undo puts what it brings back, what Clear takes, and an order that is another one:
        // 18/18 on the JVM tier, 2026-12-22.
        "io.github.helios57.nitrosonic.media.QueueOrderKt",
      ),
    ),
    // `QueueEdit.Appended` and `QueueEdit.InsertedNext` (LINE 0/1 each, no branches) are ungated
    // for a reason worth writing down. They are *exercised* -- six tests
    // in `:feature:player`'s `QueueFeedbackTest` construct them -- but that is another module's
    // JVM tier, and `jacocoTestReport` here merges only this module's execution data. So the two
    // classes read 0/1 in this report and 1/1 in the run that actually covers them. A floor here
    // would be gating `:core:media` on `:feature:player`'s suite without saying so, which is the
    // dependency this table's own doc warns about; the sentences those two arms produce are
    // floored where they are decided, at `io.github.helios57.nitrosonic.player.QueueFeedbackKt`.
  ),
  // See coverageFloors's own doc above for the exact measurements and why CLASS-element.
  // ThemeKt 23/23, ColorKt 12/12, TypeKt 13/13 -- all 1.0000 LINE once the emulator journey
  // composes NitrosonicTheme (MainActivity wraps the whole app in it). Task 7 could only gate ThemeKt,
  // at 0.63, and left the other two with no rule at all.
  ":core:designsystem" to listOf(
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.designsystem.theme.ThemeKt",
        "io.github.helios57.nitrosonic.designsystem.theme.ColorKt",
        "io.github.helios57.nitrosonic.designsystem.theme.TypeKt",
        // Plan 8's design pass. `NitrosonicIcons` is the ten hand-drawn transport glyphs, `DimensKt`
        // the shape set and `NitrosonicSpacing` the 4dp grid. Each is a plain `object`/top-level `val`
        // set, so its whole body is one `<clinit>` and its LINE ratio is all-or-nothing: covered
        // the moment anything touches the class, 0 otherwise. That is exactly what makes them
        // worth a floor -- it reads "a real composition on a real device drew with these", which
        // is the only thing a coverage counter can say about a token set.
        //
        // MEASURED at this commit from a full `:app` + `:core:media` + `:feature:*` device run:
        // `NitrosonicIcons` LINE **105/105**, `NitrosonicSpacing` **10/10**, `DimensKt` **6/6** -- and
        // `ThemeKt` 78/78, `ColorKt` 65/65, `TypeKt` 17/17, all of which grew with the palette and
        // the scale (`ThemeKt` was smaller when this entry was written).
        //
        // `NitrosonicIcons` carries 8 BRANCH counters and measures 7/8, from the segment loop and the
        // arrowhead's direction arm. It gets no BRANCH rule of its own: at 0.875 a floor would sit
        // under the measurement with nowhere useful to stand, and the eighth branch is the
        // `coerceAtLeast` guard on a sweep no icon in the set is small enough to reach.
        "io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons",
        "io.github.helios57.nitrosonic.designsystem.theme.DimensKt",
        "io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing",
      ),
      // NitrosonicTheme is composed only by the emulator journey; from the JVM alone ThemeKt measures
      // 0.65 and TypeKt 0.00.
      //
      // FALSIFIED for the three new entries the same way, and observed rather than reasoned about:
      // on the JVM tier alone `./gradlew check`'s own `warnUngatedClasses` reported `NitrosonicIcons`
      // **0/105**, `NitrosonicSpacing` **0/10** and `DimensKt` **0/6** while they were still ungated.
      // Withhold the instrumented execution data and every one of them fails this rule at 0.00.
      requiresInstrumentedData = true,
    ),
    // The fast scroll's arithmetic: which letters an A-Z bar offers over a list, whether the bar
    // is worth drawing at all, and which row of a `LazyColumn` a tapped letter names. All of it is
    // plain functions over a `List<String>` and three `Int`s, deliberately -- `FastScrollBar` is
    // the composable and it holds no decision of its own, so every rule this feature has is gated
    // on the fast tier and none of it waits for an emulator.
    //
    // MEASURED 22/22 BRANCH and 24/24 LINE from `:core:designsystem:test` alone, so BRANCH at the
    // full 1.00. `FastScrollBarKt` is deliberately **not** in this rule: it is a Composable file,
    // measures 0/56 BRANCH from the JVM, and the module's other Composable floor is the LINE rule
    // above -- which this cannot join, because that one is `requiresInstrumentedData` and this must
    // not be.
    //
    // FALSIFIED, and the result is worth reading rather than filing. Withholding
    // `a name that is nothing but a combining mark still has somewhere to go` drops it to **0.90**
    // and the floor fires; so does withholding `a list that is not in alphabetical order gets no
    // bar`. Two others do **not**, and both are informative:
    //
    //  - `an accent is not a bucket of its own` leaves it at 1.00, because the combining-mark test
    //    above walks the same fold. Each still earns its place -- one proves `\u00c4` lands under `A`,
    //    the other proves a label with nothing left after the fold lands under `#` -- but neither
    //    is held here by a number, and the next person to delete one on this floor's say-so learns
    //    nothing from the green.
    //  - `a list that has not been laid out yet is scrolled to its top` leaves it at 1.00 too, and
    //    that is the `coerceIn`/`coerceAtLeast` blindness this repository has already paid for
    //    twice (see CLAUDE.md). `listIndexOf`'s two clamps compile to `Math.max`/`Math.min`, which
    //    carry no JaCoCo branch counter at all, so the tests that prove a jump cannot land past the
    //    end of the list move no number here. They are not redundant; this floor simply cannot see
    //    them, and saying so is the only thing that stops them being deleted as uncovered weight.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.designsystem.component.FastScrollIndexKt"),
    ),
    // `SongMenuButtonKt` -- the overflow menu every track row carries ("Play next" / "Add to queue" /
    // "Add to playlist") -- has **no rule**, for the same reason `FastScrollBarKt` above has none: it is a
    // Composable file, it measures 0 from the JVM, and this module's only Composable floor is the
    // `requiresInstrumentedData` LINE rule above, which it cannot join without making that rule
    // unenforceable on the fast tier. It is a menu with no arithmetic in it -- the decision of
    // *what* its items do belongs to the view models behind `QueueSink` in
    // `:feature:library` and is tested there on the fast tier -- so what a device run would add
    // here is only that the menu opens. It goes on being
    // reported by `warnUngatedClasses` until one of them composes it on a device.
  ),
  // Plan 2 Task 9 (:feature:library), floors 2 and 3 added in its review round 1 (N-7). Every
  // number below is measured from `./gradlew :feature:library:test :feature:library:jacocoTestReport`
  // at commit-time; see this table's own doc above for the two arguments the review overturned and
  // for what is still, genuinely, Task 10's.
  ":feature:library" to listOf(
    // The sentence about a playlist kept on the phone: 24/24 on the JVM tier, 2026-12-22.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.OfflineStatusKt",
      ),
    ),
    // 79/79 -- libraryContent's own branches: the empty-libraries early return, the
    // firstOrNull-elvis-firstOrNull selection repair, whether the library or a search's albums are
    // listed, which found song is a book's, the letters beside the list for each order, and the four
    // empties -- all covered by LibraryUiStateTest's own cases.
    //
    // LibraryUiState* rides along for the same reason SetupUiState did in :feature:setup's own
    // rule above: Content/Loading/NoLibraries carry 0 branches of their own (a sealed interface
    // and data classes with no body), so they can never move this ratio, and including them is
    // what keeps warnUngatedClasses from flagging their own fully-covered lines as an ungated
    // class.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.LibraryUiStateKt",
        "io.github.helios57.nitrosonic.library.LibraryUiState",
        "io.github.helios57.nitrosonic.library.LibraryUiState*",
        "io.github.helios57.nitrosonic.library.FoundRows",
        "io.github.helios57.nitrosonic.library.SearchAnswer",
        // AlbumUiState rides along on exactly the same reasoning -- Loading/NotFound/Content carry
        // no BRANCH counter at all (measured: branch n/a, line 1/1 for Content) -- rather than
        // being left to warn forever about three types with nothing a floor could gate. It has no
        // Kt file-class of its own to name here: `AlbumUiState.kt` declares no top-level function.
        "io.github.helios57.nitrosonic.library.AlbumUiState",
        "io.github.helios57.nitrosonic.library.AlbumUiState*",
      ),
    ),
    // Both ViewModels' own bodies. **Exact names, not `"LibraryViewModel*"`** -- that wildcard is
    // what cannot hold a floor here (LibraryViewModel$shuffle$1 is 6/12, LibraryViewModel$1 is the
    // Hilt-only LibrarySource adapter at 0/8 LINE), and it was mistaken for the class itself being
    // ungateable when this module shipped. The exact form gates the outer class and leaves the
    // nested ones to go on warning, which is what warnUngatedClasses is for. Precedent for exact
    // names beside wildcards in this same table: "io.github.helios57.nitrosonic.setup.SetupViewModel".
    //
    // Measured 2026-12-22: LibraryViewModel 38/38 BRANCH (65/68 LINE, hence no LINE rule -- the three
    // are the @Inject secondary constructor's own body, reachable only through Hilt), AlbumViewModel
    // 30/30, ArtistViewModel 4/4 and PlaylistEditViewModel 4/4, each with the same kind of remainder.
    //
    // AlbumViewModel*Fetch* rides along, same reasoning as LibraryUiState* above: `Fetch`,
    // `Fetch.Pending` and `Fetch.Done` carry no BRANCH counters at all (an `object` and a `class`
    // with no generated equals, on purpose -- see AlbumViewModel), so they cannot move this ratio,
    // and including them keeps warnUngatedClasses quiet about three types with nothing to gate.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.LibraryViewModel",
        "io.github.helios57.nitrosonic.library.AlbumViewModel",
        "io.github.helios57.nitrosonic.library.AlbumViewModel*Fetch*",
        "io.github.helios57.nitrosonic.library.ArtistViewModel",
        "io.github.helios57.nitrosonic.library.PlaylistEditViewModel",
      ),
    ),
    // What the album's and the artist's page say and in which order, and what is said about a
    // playlist that was edited. Each in a file without a `@Composable`, so that the JVM reaches it.
    // Measured 2026-12-22: AlbumTracksKt 22/22, ArtistUiStateKt 6/6, DurationsKt 16/16. The types
    // beside them have no branch of their own.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.AlbumTracksKt",
        "io.github.helios57.nitrosonic.library.AlbumTrack",
        "io.github.helios57.nitrosonic.library.ArtistUiStateKt",
        "io.github.helios57.nitrosonic.library.ArtistUiState",
        "io.github.helios57.nitrosonic.library.ArtistUiState*",
        "io.github.helios57.nitrosonic.library.DurationsKt",
        "io.github.helios57.nitrosonic.library.PlaylistEditUiState",
        "io.github.helios57.nitrosonic.library.PlaylistQuestion",
        "io.github.helios57.nitrosonic.library.PlaylistQuestion*",
      ),
    ),
    // 15/16, and that is the ceiling: `songs.singleOrNull()?.title ?: ..` checks a non-null title for
    // null. See `CoverArtCacheKeyKt` below.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.93"),
      includes = listOf("io.github.helios57.nitrosonic.library.PlaylistEditingKt"),
    ),
    // 3/4 = 0.75, and 0.75 is the honest ceiling rather than a rounded-down 0.90: the fourth
    // branch is the non-null path of `sizePx?.toString() ?: "full"` on a value Kotlin has already
    // proven non-null, which no test can reach. Same shape and same reason as SetupFailureReasonKt
    // at 0.85 above. LINE is 1/1 and carries no rule of its own -- one expression body, nothing a
    // second counter would add.
    //
    // Live, and proved able to fail rather than merely to pass: at minimum = 1.00 this entry
    // reports `Rule violated for class io.github.helios57.nitrosonic.library.CoverArtCacheKeyKt: branches covered
    // ratio is 0.75, but expected minimum is 1.00` and fails the build.
    //
    // This floor exists because `coverArtCacheKey` was moved out of `CoverArt.kt` into its own
    // file -- see `CoverArtCacheKey.kt`'s own header. Folding it back in would silently delete
    // this gate (the merged CoverArtKt measured 3/56 BRANCH, well under any floor worth setting).
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.75"),
      includes = listOf("io.github.helios57.nitrosonic.library.CoverArtCacheKeyKt"),
    ),
    // `LibraryNoticeKt` -- the three `when` cascades that decide every sentence this screen can
    // put in front of a user: `LibraryEmptyReason.toMessage`, `LibraryNotice.toMessage(hasMirror)`
    // and the `SyncFailure.describe` they share. **40/40 BRANCH, 33/33 LINE**, re-measured
    // 2026-09-05 after the playlists screens became a second caller of `describe`.
    //
    // The numbers moved (they were 30/30 and 28/28 when this floor was written the same day) and
    // are re-measured rather than carried forward, per this file's own rule about recorded
    // falsifications going stale.
    //
    // **This is a fast-tier floor, and that was measured rather than assumed.** With every
    // module's `.ec` withheld -- `mergedExecutionData` hands this module the whole fleet's
    // instrumented data, so the question is real -- the report reads BRANCH 30/30 and LINE 28/28
    // unchanged. No `requiresInstrumentedData`; the device journeys contribute nothing here, and
    // a pure function over two sealed interfaces should not be gated behind an emulator.
    //
    // The sealed members ride along for the reason `LibraryUiState*` rides along above: measured,
    // every one of them carries **no BRANCH counter at all** (`LibraryNotice$Failed`,
    // `$ShuffleFailed`, `LibraryEmptyReason$SyncFailed`, `$SearchNoMatch` are each branch n/a,
    // line 1/1; the six `data object`s carry neither counter). They cannot move this ratio, and
    // naming them is what stops `warnUngatedClasses` reporting ten types with nothing to gate.
    //
    // Falsified, measured, not predicted: withhold all four of `LibraryNoticeTest`'s original
    // 2026-09-05 tests and this read **BRANCH 27/30 = 0.9000** (LINE 27/28), which fires.
    //
    // **And here is what a re-run of that falsification found, which is the more useful half.**
    // `describe` grew a `unknown: String = ...` parameter so the playlists screens can name their
    // own fallback -- "The last sync did not finish" is simply false on a screen that never syncs.
    // Withholding the two tests written for it moves this floor **not at all**: JaCoCo filters
    // Kotlin's default-argument bridge, so `describe("...")` and `describe()` execute the same
    // branches. Withholding all three of that day's later tests reads **39/40 = 0.9750**, and the
    // single branch that moves is the `SyncProgress.Idle` arm of `countSuffix`.
    //
    // So this floor holds the `Idle` case and does not hold the caller-named fallback. What holds
    // that is the mutation it was written against, measured both ways on one tree: replace
    // `SyncFailure.Unknown -> unknown` with the hardcoded sync sentence and
    // `a screen that does not sync names its own failure instead of the sync's` goes red.
    //
    // **But note what the falsification also proved, because it is the more useful half.**
    // Withholding only `a server mid-scan is told apart from a server that failed` leaves this at
    // **30/30 -- the floor does not move at all** -- because `LibraryViewModelTest` already drives
    // `SyncState.ScanInProgress` through the view model and so executes that branch without ever
    // reading the sentence it produces. So this floor does not hold that test in place, and
    // deleting it would cost nothing any number here can see. What holds it is the mutation it was
    // written against: rendering `ScanInProgress` as `"The last sync did not finish."` -- a server
    // that is working reported to the user as a sync that failed -- is caught by that test and by
    // nothing else in this module. Same for the other three, each against its own collapse into
    // "Could not reach the server.", which is the precise defect `LibraryNotice`'s own KDoc
    // records as the reason this type exists.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.LibraryNoticeKt",
        "io.github.helios57.nitrosonic.library.LibraryNotice",
        "io.github.helios57.nitrosonic.library.LibraryNotice*",
        "io.github.helios57.nitrosonic.library.LibraryEmptyReason",
        "io.github.helios57.nitrosonic.library.LibraryEmptyReason*",
      ),
    ),
    // ---- The folders and playlists screens (2026-09-05). ----
    //
    // `folderContent` is the whole of what a folder screen shows -- the title it puts in the top
    // bar, whether Shuffle is offered, and which of the two genuinely different empty states it
    // renders -- plus the sentences and the track count it renders them as. **26/26 BRANCH,
    // 19/19 LINE**, measured; pure functions over a `FolderListing`, a count and an enum, so no
    // `requiresInstrumentedData`.
    //
    // `toMessage`, `trackCountLabel` and `folderTitle` live in this file rather than beside the
    // `Composable`s that render them, and that is what put them behind this floor at all:
    // `FolderScreenKt` measures **0/190 BRANCH** on the fast tier and cannot be gated without a
    // device. A user-visible sentence in an ungateable file is a sentence no test reads back.
    //
    // `FolderUiState` and `FolderEmptyReason` ride along for the reason `LibraryUiState*` does
    // above: measured, both carry **no BRANCH counter at all** (line 8/8 and 2/2), so they cannot
    // move this ratio, and naming them is what stops `warnUngatedClasses` reporting two types with
    // nothing to gate.
    //
    // The distinction this gates is the one the empty state exists for: a folder tree that is
    // empty because no sync has yet written a `path` is not a folder that is empty. Before
    // `songs.path` existed every install had a `NULL` there, so an upgraded install with a full
    // library renders an empty Folders tab until the next sync -- and "Nothing here" would be a
    // lie told to somebody whose music is right there on the Albums tab.
    //
    // Falsified, measured not predicted: withholding the single test
    // `an empty library with no paths yet says so, rather than claiming it has no folders` read
    // **18/20 = 0.9000** against the 20-branch version of this class, which fires.
    //
    // The two wording functions are held by mutation rather than by this number, and both were run
    // rather than predicted: `trackCountLabel` returning `"$count tracks"` unconditionally fails
    // `one track is one track`, and `AwaitingSync` mapped to `EMPTY_FOLDER_LABEL` -- the two empty
    // states saying the same thing, which is the defect the enum exists to prevent -- fails
    // `a mirror with no paths yet is told how to get some, not that it has no folders`.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.FolderUiStateKt",
        "io.github.helios57.nitrosonic.library.FolderUiState",
        "io.github.helios57.nitrosonic.library.FolderEmptyReason",
      ),
    ),
    // `PlaylistsContentKt` -- which playlists the chosen library leaves on screen, and which of the
    // two empty sentences is shown when it leaves none.
    //
    // The decision is pure and lives in its own file for the reason `FolderUiStateKt` above does:
    // `PlaylistScreensKt` measures **0/194 BRANCH** on the fast tier and cannot be gated without a
    // device, and a rule about what the user sees, sitting in an ungateable file, is a rule no test
    // reads back.
    //
    // **60/60 BRANCH, 46/46 LINE**, from the JVM alone, since the stored copy became what is shown:
    // it also decides what a failed refresh does to a list that is already there -- nothing, beside
    // one line that says so -- and when "loading" is true at all. No LINE rule of its own: a second
    // counter over the same statements adds nothing the BRANCH rule does not already hold.
    //
    // The riders carry no BRANCH counter at all and so cannot move this ratio. `LibraryFilterState`
    // is **not** a rider: it carries 2/2 BRANCH of its own -- `offersChoice`'s `libraries.size > 1`,
    // which is what decides whether any of the three browse tabs draws a chip row at all.
    //
    // What this gates is the rule that a **derived** scope must not become a filter that deletes
    // playlists. Subsonic answers nothing about which library a playlist belongs to -- `getPlaylists`
    // accepts `musicFolderId` and ignores it, measured twice against the CI Navidrome -- so the scope
    // comes from the stored songs joined with the mirror (`StoredPlaylists.libraries`), and no entry
    // means "could not place it".
    //
    // What no ratio here holds is the wording and the scoping, and both are held by mutation in
    // `ci/mutation-probes.sh`: `playlists/refreshing-hides-the-stored-list` (2 red) and
    // `playlists/out-of-date-not-said` (3 red) leave every branch of this file executed.
    //
    // Falsified 2026-12-22, run rather than predicted: withholding the single test `two libraries
    // with none of them chosen yet filters nothing` reads **0.98**, which fires, because `before any
    // library is known nothing is filtered` short-circuits on `!offersChoice` and never evaluates
    // the null check. Withholding the whole of `PlaylistsContentTest` reads **0.75**: the view
    // models' own tests cover the rest, so this rule holds the paths and not that class.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.PlaylistsContentKt",
        "io.github.helios57.nitrosonic.library.LibraryFilterState",
        "io.github.helios57.nitrosonic.library.LibraryFilterState.Companion",
        "io.github.helios57.nitrosonic.library.LibraryFilterSource",
        "io.github.helios57.nitrosonic.library.PlaylistsUiState",
        "io.github.helios57.nitrosonic.library.PlaylistsUiState.*",
        "io.github.helios57.nitrosonic.library.PlaylistsRefresh",
        "io.github.helios57.nitrosonic.library.PlaylistsRefresh.*",
        "io.github.helios57.nitrosonic.library.PlaylistRefresh",
        "io.github.helios57.nitrosonic.library.PlaylistRefresh.*",
        "io.github.helios57.nitrosonic.library.PlaylistUiState",
        "io.github.helios57.nitrosonic.library.PlaylistUiState.*",
        "io.github.helios57.nitrosonic.library.PlaylistsEmptyReason",
      ),
    ),
    // The three new view models' own bodies. **Exact names, not a wildcard**, for the reason the
    // `LibraryViewModel` floor above gives at length: the nested `$1` adapters and suspend state
    // machines measure 0/6 LINE and 4/7 or 6/12 BRANCH (Hilt-only constructors and coroutine
    // machinery), and a wildcard that swept them in could hold no floor at all.
    //
    // Measured 2026-09-05: `FolderViewModel` **12/12** BRANCH (21/24 LINE -- the three are the
    // `@Inject` secondary constructor's body, reachable only through Hilt, exactly as
    // `LibraryViewModel`'s own note records). Since the stored copy: `PlaylistViewModel` **58/58**
    // and `PlaylistsViewModel` **6/6** BRANCH (44/54 and 24/33 LINE, same reason).
    //
    // Every branch here is a guard against starting playback of something that is not there, and
    // each was falsified by mutation rather than predicted:
    //
    // - delete `FolderViewModel`'s `startIndex !in tracks.indices` and a stale row index starts a
    //   queue at a position the list does not have;
    // - weaken either range check to a length-only `startIndex >= size` and a `-1` starts a queue
    //   at -1 -- which is why both tests tap both ends of the range;
    // - delete `withSongsUnder`'s `path.value ?: return` and a shuffle tapped before the screen's
    //   `LaunchedEffect` has run queries the whole library at the null path;
    // - delete its `selectedLibraryId.first() ?: return@launch` and the same shuffle runs against
    //   a library that does not exist;
    // - delete the comparison with the playlist already open in `PlaylistViewModel.open` and every
    //   rotation blinks the list away to Loading while the server is asked again;
    // - delete `shuffle`'s `songs.isEmpty()` guard and an emptied playlist puts the player on
    //   screen with nothing in it.
    //
    // Two guards were **removed** rather than gated, because the falsification proved no test
    // could see them: `uiState.value?.tracks ?: return` beside a range check, and the identical
    // pair in `PlaylistViewModel.play`. A null state and an out-of-range index are one behaviour,
    // so the second guard was a branch nothing could ever hold. Both are now `orEmpty()`.
    //
    // Falsified as a floor as well, 2026-12-22: withholding `trying again with no playlist open reads
    // nothing` alone reads `PlaylistViewModel` at **0.98**, and the two `... before the playlist has
    // loaded touches nothing` queue tests together at **0.87**. Two withholdings leave it green and
    // are held by mutation only: `shuffling an empty playlist starts nothing`, and `reopening the
    // playlist on screen asks again without taking it away`, which is the one test that goes red
    // when `open`'s comparison is deleted.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.FolderViewModel",
        "io.github.helios57.nitrosonic.library.PlaylistViewModel",
        "io.github.helios57.nitrosonic.library.PlaylistsViewModel",
      ),
    ),
    // ---- The browse screens' own Composable file-classes, which only a device can reach. ----
    //
    // LINE, not BRANCH, per this table's own doc: `LibraryScreenKt` measures 215/362 = 0.5939
    // BRANCH and `AlbumScreenKt` 61/124 = 0.4919, and essentially all of that shortfall is Compose
    // codegen -- every `@Composable` call site compiles to `$changed`-bitmask branches and skipping
    // checks that no user-reachable behaviour corresponds to. Gating those would be gating the
    // Compose compiler. LINE is the counter that answers the question worth asking of a screen:
    // did this row, this message, this control actually render on a device.
    //
    // **Re-measured 2026-09-09 from a fresh 76-test `:app` run, because both numbers had moved and
    // the old note described a file a third of the current size**, and then again the same day once
    // this module grew a device tier of its own (`LibraryScreenTest`, `FolderScreenTest`). The
    // figures recorded before either re-measurement were `LibraryScreenKt` 56/62 and `AlbumScreenKt`
    // 23/24; the screens have since grown the shelf layout, the A-Z fast scroll and the per-row
    // queue actions, and the chip row has *left* `LibraryScreen.kt` for `LibraryChips.kt`. Now:
    //   LibraryScreenKt   191/193 = 0.9896 LINE   (`:app` alone: 182/193)
    //   FolderScreenKt    124/127 = 0.9764 LINE   (`:app` alone:  90/127)
    //   AlbumScreenKt      88/90  = 0.9778 LINE
    //   LibraryChipsKt     26/26  = 1.0000 LINE
    //
    // Re-measured 2026-12-22 with `LibraryScreenKt`'s search rows and the playlists tab in it, from
    // this module's three classes and five of `:app`'s:
    //   LibraryScreenKt   274/276 = 0.9928 LINE   (this module alone: 233/276)
    //   PlaylistScreensKt 185/191 = 0.9686 LINE   (this module alone: 184/191, `:app` alone: 46/191)
    //
    // And 2026-12-23, after the rows, menus and dialogs moved to files of their own, both suites
    // complete: `LibraryScreenKt` 232/234, `FolderScreenKt` 77/79, `AlbumScreenKt` 120/127,
    // `PlaylistScreensKt` 164/168, `ArtistScreenKt` 72/74. The last read 0.62 and fired this rule
    // until `:app`'s `ArtistJourneyTest` opened the page: this module draws its stateless half only.
    //
    // `PlaylistScreensKt` had a rule of its own at 0.20 until its two screens were split into a
    // stateful and a stateless half. The shared Navidrome is seeded with **no playlists**, so no
    // journey can ever draw a row of that tab or open one; `PlaylistScreenTest` composes the
    // stateless halves from states built by hand. With this module's `coverage.ec` moved aside it
    // reads **0.24** and this rule fires, so here it is that one class which holds the floor.
    //
    // `FolderScreenKt` joins this rule at 0.90 rather than keeping its own 0.65 entry, which is
    // what the module's own tier bought: the reason it sat at 0.7087 was never a missing test but
    // a fixture -- `BrowseFilterJourneyTest` walks both libraries' trees and never opens a row's
    // overflow menu, and the deepest seeded folder holds two files where the A-Z rail needs twenty.
    //
    // The two lines `LibraryScreenKt` still misses, and the three `FolderScreenKt` does, are the
    // stateless overloads' own declaration lines and `SongRow`'s -- the declaration-line
    // artifact `SetupScreenKt` carries, documented on that floor above. Everything else on both
    // screens now executes somewhere, including the four empty states, the `NoLibraries` sentence
    // and the out-of-scope shuffle warning, none of which any `:app` journey can render.
    //
    // **`SyncingMessage` used to be covered by a race, and that is worth keeping.** Two `:app` runs
    // on the identical tree an hour apart measured `LibraryScreenKt` at 171/193 and 182/193: the
    // difference is whether a journey happened to look at the browse screen while the very first
    // sync was still in flight. A floor going red with nothing changed is the shape this table
    // exists to keep out of itself, and rendering that state from a hand-built `LibraryUiState` in
    // `LibraryScreenTest` is what took the timing out of it.
    //
    // `LibrarySelectionFilter` -- the one implementation all three browse tabs reach
    // `LibrarySelection` through -- rides here at 5/5 rather than being left to warn: it is a
    // delegate with no branch of its own, and nothing on the JVM tier constructs it.
    //
    // **Falsified 2026-09-09, run rather than predicted, in both directions.** With `:app`'s
    // `coverage.ec` moved aside and `:feature:library:jacocoTestReport` re-run on the identical
    // tree, every class named here reads **0** -- `LibraryScreenKt` 0/193, `AlbumScreenKt` 0/90,
    // `LibraryChipsKt` 0/26, `LibrarySelectionFilter` 0/5. With **this module's** `.ec` moved
    // aside instead, `LibraryScreenKt` falls to 182/193 and `FolderScreenKt` to 90/127, which is
    // the second half worth having: neither tier alone clears 0.90 for `FolderScreenKt`, so this
    // floor now holds both of them rather than whichever one happens to run.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.LibraryScreenKt",
        "io.github.helios57.nitrosonic.library.FolderScreenKt",
        "io.github.helios57.nitrosonic.library.AlbumScreenKt",
        "io.github.helios57.nitrosonic.library.PlaylistScreensKt",
        "io.github.helios57.nitrosonic.library.ArtistScreenKt",
        "io.github.helios57.nitrosonic.library.PlaylistEditDialogsKt",
        "io.github.helios57.nitrosonic.library.AlbumRowKt",
        "io.github.helios57.nitrosonic.library.SongRowKt",
        "io.github.helios57.nitrosonic.library.LibraryChipsKt",
        "io.github.helios57.nitrosonic.library.LibrarySelectionFilter",
      ),
      requiresInstrumentedData = true,
    ),
    // `CoverArtKt` -- what is left in `CoverArt.kt` once `coverArtCacheKey` moved out: the
    // `CoverArtImage` Composable alone. 18/23 = 0.7826 LINE, and **0.90 is not reachable, which is
    // a statement about the fixtures rather than about the tests**.
    //
    // The five missed lines are the whole `coverArtId == null` placeholder branch (the `Box`, its
    // three modifier lines, and the early `return`). Navidrome synthesises a `coverArt` id for
    // every album it serves, including ones whose files carry no embedded artwork -- both seeded
    // albums do -- so no journey against this container can put a null through that parameter, and
    // a JVM test cannot compose at all (no Robolectric, by constraint). Raising this to 0.90 would
    // therefore not buy a test; it would buy a permanently red gate, which is how a gate gets
    // switched off.
    //
    // 0.75, not 0.7826: one line of headroom, deliberately, for the same reason the floor above
    // has one. What it still catches is the thing worth catching -- if `AsyncImage` and the
    // `produceState` lookup stopped executing, this class drops to about 10/23 = 0.43.
    //
    // **This floor is permanent, not provisional.** An earlier draft said it returns to 0.90 "the
    // day a fixture album with genuinely no cover art exists" -- but this task's own live check
    // against `ci-navidrome-1` found Navidrome **synthesises a `coverArt` id for every album**,
    // including both artwork-free seeded ones. So that day cannot arrive from a fixture, and the
    // route back to 0.90 is a placeholder branch reached only by a server that does not behave
    // like Navidrome. Raising it would need a hand-built response, not a corpus change. The
    // five lines above come with it. Recorded here so that is a decision somebody can act on
    // rather than a number nobody can explain.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.75"),
      includes = listOf("io.github.helios57.nitrosonic.library.CoverArtKt"),
      requiresInstrumentedData = true,
    ),
    // The Compose compiler's own nested classes for these three files: `LazyColumn`'s four
    // `$$inlined$items$default$N` adapters, the `FilterChip` label lambda, `AlbumScreen`'s
    // `LaunchedEffect` body, and `CoverArtImage`'s `produceState` body. Gated rather than excluded,
    // and gated low rather than not at all -- the same ruling `:core:database`'s 0.50 rule for
    // suspend/`Flow.map` artefacts already makes, and for the same reason: a pattern broad enough
    // to catch every Compose artefact would also catch author-written nested classes, and this
    // project would rather carry an honest low floor than a silent hole.
    //
    // Measured LINE, 2026-09-09 after this module gained a device tier: the `$$inlined$items$default$4`
    // and `$$inlined$itemsIndexed$default$3` adapters read 2/3 = 0.6667 -- the lowest, and the only
    // ones under 1.00, because they are the key/contentType adapters whose `contentType` arm is
    // never taken (both screens pass `key =` and not `contentType =`). Every other class matched
    // here reads 1/1 to 3/3 at 1.0000, including all five author-written callbacks named below.
    // Floored at 0.65 -- a real number this run produced, one line of headroom under the lowest of
    // them, not a round one.
    //
    // `excludes` names the four file-classes explicitly: a `"...Kt*"` include matches the bare
    // `"...Kt"` too (JaCoCo's `*` matches the empty string), and folding them in here would drop
    // all four from their own floors above to this one.
    //
    // ### This floor was RED from 2026-09-06 to 2026-09-09, and what closed it
    //
    // Three nested classes read **0.00** for three days:
    //
    //   LibraryScreenKt.LibraryScreen.10.1.1.7.2.1   the shuffled row's `onPlayNext` lambda
    //   LibraryScreenKt.LibraryScreen.10.1.1.7.3.1   the shuffled row's `onAddToQueue` lambda
    //   LibraryScreenKt.LibraryScreen.10.3.1.1       the A-Z rail's `scope.launch { scrollToItem }`
    //
    // None of them is Compose codegen -- they are author-written callbacks, from `a060e96`
    // ("the queue tells you what it did", 2026-09-06) and `c04a942` ("an A-Z bar that refuses to
    // appear over a list it would lie about", the same day). **They predate the browse-filter work
    // that found them**, and the reason nobody noticed is the one this file records at length: this
    // rule is `requiresInstrumentedData`, so it is evaluated only in the emulator job, and its
    // recorded measurement still named `LibraryScreen$7$5$1$2$2$1` from a version of the screen
    // three features ago.
    //
    // It was **not** repaired by lowering the minimum or excluding the three: a minimum cannot be
    // lowered under 0.00, and excluding author-written callbacks is the silent hole this rule
    // exists to refuse. It was repaired by a device tier in this module -- `LibraryScreenTest` --
    // and the important part is *why `:app` could not do it*, because the floor comment that went
    // red had guessed wrong about that. It is not that no journey happens to drag the rail; it is
    // that **no journey can**. `FastScrollBar` refuses to draw over fewer than
    // `FAST_SCROLL_MIN_ITEMS` = 20 rows, correctly, and the shared CI Navidrome's music library
    // holds one album. A hand-built twenty-four-album shelf can, and so can a hand-built folder.
    //
    // `FolderScreenKt*` is included here for the same reason and by the same measurement: the
    // folders tab carried the identical three callbacks plus its own rail at 0.00, ungated, found
    // by reading this report rather than by anything failing. `FolderScreenTest` closes them.
    //
    // `PlaylistScreensKt*` joined them when those two screens were split the same way and
    // `PlaylistScreenTest` was written: its row callbacks and list adapters were at 0.00 until then,
    // and go back there when this module's `coverage.ec` is moved aside (measured 2026-12-22).
    //
    // **Falsified 2026-09-09 by removing this module's `coverage.ec` and re-running the report on
    // the identical tree**: all three original classes returned to 0.00 and the rule fired with
    // exactly the three violations it carried for three days. The `FolderScreenKt` four went to
    // 0.00 in the same run.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.65"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.LibraryScreenKt*",
        "io.github.helios57.nitrosonic.library.FolderScreenKt*",
        "io.github.helios57.nitrosonic.library.PlaylistScreensKt*",
        "io.github.helios57.nitrosonic.library.AlbumScreenKt*",
        "io.github.helios57.nitrosonic.library.ArtistScreenKt*",
        "io.github.helios57.nitrosonic.library.PlaylistEditDialogsKt*",
        "io.github.helios57.nitrosonic.library.AlbumRowKt*",
        "io.github.helios57.nitrosonic.library.SongRowKt*",
        "io.github.helios57.nitrosonic.library.CoverArtKt*",
      ),
      excludes = listOf(
        "io.github.helios57.nitrosonic.library.LibraryScreenKt",
        "io.github.helios57.nitrosonic.library.FolderScreenKt",
        "io.github.helios57.nitrosonic.library.AlbumScreenKt",
        "io.github.helios57.nitrosonic.library.PlaylistScreensKt",
        "io.github.helios57.nitrosonic.library.ArtistScreenKt",
        "io.github.helios57.nitrosonic.library.PlaylistEditDialogsKt",
        "io.github.helios57.nitrosonic.library.AlbumRowKt",
        "io.github.helios57.nitrosonic.library.SongRowKt",
        "io.github.helios57.nitrosonic.library.CoverArtKt",
      ),
      requiresInstrumentedData = true,
    ),
    // The two ViewModels' own coroutine and `Flow` codegen -- `$uiState$1`/`$2`, `$search$1`,
    // `$refresh$1`, `$shuffle$1`, `$albums$1`, `$load$1`, the `$$inlined$flatMapLatest$1` pair, and
    // the two anonymous `LibrarySource`/`AlbumSource` adapters the `@Inject` secondary constructors
    // wire to the real repositories. Task 9's own floor comment explains why the *outer* classes
    // need exact-name includes: a `"LibraryViewModel*"` wildcard cannot hold a BRANCH floor here,
    // because these nested classes measure 0.50-0.90 BRANCH and would drag it under any minimum
    // worth setting. This is the other half of that ruling -- the nested classes get their own
    // rule, on the counter that suits them.
    //
    // LINE, for the same reason `:core:database`'s equivalent rule is LINE: what is worth knowing
    // about compiler-generated continuation machinery is whether it ran, not which of its
    // state-machine arms the compiler emitted. Measured: `LibraryViewModel$1` 19/21 = 0.9048 (the
    // Hilt-only `LibrarySource` adapter -- its two others are `allIds`, which the journeys never
    // reach because a library is always selected by then, and an artist's albums); every other class here 1/1 to 10/10 at
    // 1.0000, and `$currentLibraryId$1`/`$Companion` at 0/0, JaCoCo's isNaN pass. Floored at 0.85.
    //
    // `AlbumViewModel*Fetch*` is excluded rather than left to ride along: Task 9's BRANCH rule
    // above already names it, and a class matched by two floors is a class whose failure message
    // names the wrong rule.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.85"),
      includes = listOf("io.github.helios57.nitrosonic.library.LibraryViewModel*", "io.github.helios57.nitrosonic.library.AlbumViewModel*"),
      excludes = listOf(
        "io.github.helios57.nitrosonic.library.LibraryViewModel",
        "io.github.helios57.nitrosonic.library.AlbumViewModel",
        "io.github.helios57.nitrosonic.library.AlbumViewModel*Fetch*",
        "io.github.helios57.nitrosonic.library.LibraryViewModel.1.special..inlined.map*",
        "io.github.helios57.nitrosonic.library.LibraryViewModel.albums.lambda.0..inlined.map*",
      ),
      requiresInstrumentedData = true,
    ),
    // The `Flow.map`s inside the Hilt-only source, and the one that pairs the albums with their
    // order (2/3 = 0.6667, 2026-12-23). 2/3 each with every collector driven: the third
    // line is the one after a `collect` that never returns. `:core:database` has the same family at
    // the same minimum.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.50"),
      includes = listOf(
        "io.github.helios57.nitrosonic.library.LibraryViewModel.1.special..inlined.map*",
        "io.github.helios57.nitrosonic.library.LibraryViewModel.albums.lambda.0..inlined.map*",
      ),
      requiresInstrumentedData = true,
    ),
  ),
  // Plan 4 Task 9, pieces 1-2 (`:feature:book`): the audiobook launcher and the pure state this
  // feature derives. Every number below is MEASURED from
  // `./gradlew :feature:book:test :feature:book:jacocoTestReport` on this tree, and every
  // falsification quoted was actually run (`@Disabled` on the named tests, report regenerated,
  // number read back) rather than predicted.
  //
  // BRANCH only, and no LINE rule anywhere in this module. That is this table's standing ruling
  // applied to a module that, at this point in the task, contains no `@Composable` at all: every
  // line here is either author-written logic with branches of its own -- which BRANCH gates
  // strictly harder -- or `data class` codegen, which a LINE floor would measure instead of
  // measuring a test.
  //
  // What is deliberately NOT gated, and will stay ungated until the piece that adds the
  // ViewModels and an instrumented suite: `BookPlaybackLauncher` itself, measured LINE 0/20,
  // BRANCH n/a. Its four statements need an `AudiobookRepository` over Room, a bound
  // `MediaSession` and an `AudiobookSnapshot`, none of which exists on the JVM tier and none of
  // which may be faked here (no mock framework, project-wide). `0.00` is the unfireable floor
  // this project has shipped once already, so it gets no rule and goes on being named by
  // `warnUngatedClasses` on every run -- which is the honest signal. What *is* gated is the one
  // decision in that file a listener notices immediately when it is wrong, and it is a top-level
  // function precisely so that it can be: `startIndexFor`, in `BookPlaybackLauncherKt`.
  ":feature:book" to listOf(
    // Re-measured on 2026-12-22, when the shelf learnt to sort and filter. Each class is at 1.0000 (a
    // `"CLASS"`-element rule evaluates `minimum` per matched class, never as a blend):
    //
    //   `BookPlaybackLauncherKt`    4/4 -- and read what those four ARE before trusting this
    //                               number. Two are `resumeAt?.mediaId`'s own null check in
    //                               `startIndexFor`'s `ResumePoint?` overload, two are the "is it
    //                               the item being played" test in `queueIndexOf`. Neither
    //                               `coerceAtLeast` is there: it compiles to `Math.max` and JaCoCo
    //                               records no branch on it. So the -1-to-0 fold `startIndexFor`
    //                               exists FOR is invisible to any BRANCH floor, and
    //                               `StartIndexTest`'s missing-id cases are the only thing holding
    //                               it. Recorded because the opposite was assumed here first and
    //                               measured false.
    //   `BookshelfUiStateKt`        31/31 -- not loaded, no books, the three filters, the three
    //                               orders, and which book is in which group.
    //
    // `BookshelfUiState` and everything nested in it ride along with no BRANCH counter, for the
    // reason `LibraryUiState*` rides along in `:feature:library`'s rule above: they cannot move any
    // ratio, and naming them keeps `warnUngatedClasses` from reporting types with nothing a floor
    // could gate. (`$Content` had 8 branches until the grouping moved out of it.)
    //
    // FALSIFIED, `@Disabled` on the named tests, report regenerated, number read off the XML:
    //   - `BookshelfUiStateTest`'s `each filter shows its own books, in one list` and `a filter
    //     nothing passes is an empty list on a shelf with books, not an empty shelf`
    //     -> `BookshelfUiStateKt` 25/31 = 0.80.
    //   - `StartIndexTest`'s `a book nobody has opened starts on its first file`
    //     -> `BookPlaybackLauncherKt` 3/4 = 0.75. The only case that passes a null `ResumePoint`.
    //   - `StartIndexTest`'s two `queueIndexOf` cases of a file queued elsewhere or twice
    //     -> 3/4 = 0.75.
    //
    // **One falsification recorded here died.** It used to read: `nothing loaded yet is loading, and
    // no books is empty` -> `BookshelfUiStateKt` 2/4. Withheld again it leaves 31/31, because
    // `BookshelfViewModelTest` runs the real function through its own loading and empty shelves.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.book.BookPlaybackLauncherKt",
        "io.github.helios57.nitrosonic.book.BookshelfUiStateKt",
        "io.github.helios57.nitrosonic.book.BookshelfUiState",
        "io.github.helios57.nitrosonic.book.BookshelfUiState*",
      ),
    ),
    // `BookPlayerUiStateKt` -- `bookPlayerUiState`, `formatClock` and `formatRemaining` -- measured
    // 23/24 = 0.9583 BRANCH, 53/53 LINE, from JVM data alone.
    //
    // 0.95, not 1.00, and it is the honest ceiling rather than a rounded-down number: the
    // twenty-fourth branch is Kotlin's unreachable "the property was null" arm of
    // `chapter?.title ?: book.title`, where `BookChapter.title` is a non-null `String`, so the
    // safe call's own null check can never be true. Exactly the shape, and exactly the reason,
    // that `:feature:library`'s `CoverArtCacheKeyKt` sits at 0.75 and `:feature:setup`'s
    // `SetupFailureReasonKt` at 0.85.
    //
    // Note what 0.95 costs, which is nothing: losing ANY single reachable branch takes this to
    // 22/24 = 0.9167 and fails. This floor is exactly as strict as 1.00 would be over the reachable set.
    //
    // `BookPlayerUiState` and `$NothingPlaying` ride along with no BRANCH counters, as above.
    // `BookPlayerUiState$Content` rides along too and is the one rider that is not branchless-
    // and-tiny: it measures LINE 24/25 (a `data class` of two dozen properties), so naming it here is
    // what keeps `warnUngatedClasses` quiet about generated `component`/`copy`/`equals` lines
    // that no BRANCH rule can reach and that no LINE rule should be measuring.
    //
    // FALSIFIED: withhold `BookPlayerUiStateTest`'s `a book whose chapters have not loaded yet
    // still shows the transport` and `with no chapters the chapter length falls back to the
    // playing item's own duration`, AND the whole of `BookPlayerViewModelTest`, and this drops to
    // 19/24 = 0.79, reported and failed by `jacocoJvmCoverageVerification`. The two tests alone used
    // to be enough (15/20). They no longer are, measured: the view model's tests now play a book
    // before its chapters are read, through this same function.
    //
    // A withholding that did NOT move it is worth recording, because it looked like the obvious
    // falsification and would have been written down as one: withhold `a position past the
    // declared duration has nothing remaining rather than less than nothing` and this class stays
    // at its full count. That test guards a `coerceAtLeast`, and `coerceAtLeast` on a `Long` compiles to
    // `Math.max` -- the per-line report records no branch on any of the four clamped expressions
    // in `bookPlayerUiState`, so `a position before the first chapter's own start reports zero
    // rather than a negative` is invisible here for the same reason. Both gate real behaviour and
    // no BRANCH floor in this table can see either of them.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.95"),
      includes = listOf(
        "io.github.helios57.nitrosonic.book.BookPlayerUiStateKt",
        "io.github.helios57.nitrosonic.book.BookPlayerUiState",
        "io.github.helios57.nitrosonic.book.BookPlayerUiState*",
      ),
    ),
    // Plan 4 Task 9, piece 3. `BookUiStateKt` -- `bookUiState`, which turns the shelf plus a book id
    // into one book screen's state -- measured BRANCH 8/8 = 1.0000, LINE 13/13, from JVM data alone.
    //
    // `firstOrNull`'s predicate is not among the eight: it compiles to a `String.equals` call and
    // an `ireturn` with no jump of its own, so JaCoCo records no branch on it -- the same shape
    // `BookPlaybackLauncherKt`'s entry above records for `coerceAtLeast`. So `a book on the shelf is
    // the book that is shown`, which is the test that proves the lookup uses its own `bookId`
    // argument, moves no number here; it is gated by being asserted, not by being counted.
    //
    // The previous piece removed this type rather than ship an unfireable floor: it was measured
    // then at LINE 0/4 with nothing on any tier able to reach it, because it existed only as a
    // shape inside `BookViewModel`'s `combine`. Extracting the lookup as a top-level function is
    // what made the `NotFound`-vs-`Content` decision gateable at all.
    //
    // `BookUiState`, `$Loading`, `$NotFound` and `$Content` ride along: the first three carry no
    // counters of either kind, and `$Content` carries LINE 7/7 and no BRANCH, so none of them can
    // move this ratio. They are named so `warnUngatedClasses` has nothing to say about them.
    //
    // FALSIFIED: `@Disabled` on `BookUiStateTest`'s `a book that is not on the shelf is not found
    // rather than a crash`, `an empty shelf finds nothing` and `an undo is offered only while there
    // is something to put back`, AND on `BookViewModelTest`'s `a book the shelf does not have is not
    // found` and `a bookmark deleted here is off the list, and undo puts it back` -> 6/8 = 0.75. The
    // first two alone, which this comment used to name, leave it at 8/8 now: the view model's tests
    // reach the same arms.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.book.BookUiStateKt",
        "io.github.helios57.nitrosonic.book.BookUiState",
        "io.github.helios57.nitrosonic.book.BookUiState*",
      ),
    ),
    // What the two book screens decide about bookmarks, scrubbing and their own layout, in files
    // without a composable so that this tier reaches them: `BookmarkRowsKt` 14/14,
    // `BookmarkEditor` 6/6, `BookActionsKt` 8/8, `ScrubbingKt` 2/2, `PlayerLayoutKt` 2/2 BRANCH.
    // The rest ride along with no BRANCH counter.
    //
    // FALSIFIED, `@Disabled` on the named tests:
    //   - `BookmarkEditorTest`'s `a second press of save stores nothing more` and `a discarded
    //     bookmark is not stored` -> 5/6 = 0.83.
    //   - `BookmarkRowsTest`'s two tests of a file the server no longer has -> 12/14 = 0.85.
    //   - `ScrubbingTest`'s chapter nobody has measured -> 1/2.
    //   - `BookActionsTest`'s `a finished book says it is finished rather than how little is left`
    //     -> 6/8 = 0.75.
    //   - `PlayerLayoutTest`: `chapterItemIndex`'s case alone left it at 2/2, because `coerceAtLeast`
    //     is no branch. The two header tests -> 0/2.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.book.BookmarkRowsKt",
        "io.github.helios57.nitrosonic.book.BookmarkRow",
        "io.github.helios57.nitrosonic.book.BookmarkEditor",
        "io.github.helios57.nitrosonic.book.BookmarkEdits",
        "io.github.helios57.nitrosonic.book.BookmarkDraft",
        "io.github.helios57.nitrosonic.book.BookActions",
        "io.github.helios57.nitrosonic.book.BookActionsKt",
        "io.github.helios57.nitrosonic.book.BookMenuItem",
        "io.github.helios57.nitrosonic.book.BookPrimary",
        "io.github.helios57.nitrosonic.book.ScrubbingKt",
        "io.github.helios57.nitrosonic.book.ChapterDrag",
        "io.github.helios57.nitrosonic.book.PlayerLayoutKt",
        "io.github.helios57.nitrosonic.book.ShelfRow",
        "io.github.helios57.nitrosonic.book.ShelfFilter",
        "io.github.helios57.nitrosonic.book.LoadedBook",
      ),
    ),
    // ---- Plan 4 Task 9, piece 4: the three view models. ----
    //
    // Reachable from the fast tier at all because each is constructed over a seam
    // (`BookshelfSource`, `BookSource`, `BookPlayerControls`) rather than over
    // `AudiobookRepository`/`PlaybackConnection`/`SleepTimerController` directly -- the same
    // shape, and the same stated reason, as `:feature:library`'s `LibrarySource` and
    // `:feature:player`'s `PlaybackControls`. Every number below is MEASURED from
    // `./gradlew :feature:book:test :feature:book:jacocoTestReport` on this tree.
    //
    // `BookViewModel` 8/8 BRANCH (44/47 LINE) and `BookPlayerViewModel` 14/14 BRANCH (81/87 LINE).
    // No LINE rule over either, for the reason `:feature:library` gives for its own two: the
    // missed lines are the `@Inject` secondary constructor's own body, which only Hilt reaches.
    //
    // FALSIFIED, both, and each number was read back off the XML rather than predicted:
    //   - `BookViewModel`: `@Disabled` on `loading the same book twice never reads its chapters a
    //     second time` -> 7/8 = 0.87.
    //
    //     **The second falsification recorded here died, and this is what killed it.** It used to
    //     read: `@Disabled` on `an action before a book is loaded touches nothing rather than
    //     throwing` -> 3/4 = 0.7500. Re-measured after the chapter-failure fix added `if (retry)`:
    //     that same withholding now reads **6/6 = 1.0000**, because the fix's own `a retry before
    //     a book is loaded` test takes the identical `onBook` arm and covers the branch the
    //     withheld test used to be the only cover for. Withholding *both* is 5/6.
    //
    //     Recorded rather than quietly rewritten, because it is this table's own warned-about
    //     failure: a comment that predicts a red, left standing after a second caller appeared,
    //     teaches the next reader nothing when they withhold the test and see green.
    //   - `BookPlayerViewModel`: `@Disabled` on `the scrubber and skip silence with nothing loaded
    //     touch the player not at all` -> 12/14 = 0.85. One test is enough since the actions here
    //     began to ask whether a book is loaded. Before that no single test moved this class.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.book.BookViewModel",
        "io.github.helios57.nitrosonic.book.BookPlayerViewModel",
      ),
    ),
    // `BookshelfViewModel` carries **no BRANCH counter at all** -- it collects one flow and
    // forwards two calls, with no author conditional anywhere -- so a BRANCH rule over it would be
    // JaCoCo's NaN path and could not fail at any minimum. It gets a LINE rule instead, and the
    // reason is written down here because "it rides along on the BRANCH rule above" is exactly the
    // silent hole this table's own doc warns about.
    //
    // Measured LINE 18/22 = 0.8182. The missed lines are the `@Inject` secondary constructor's
    // body, as above. Floored at 0.75.
    //
    // FALSIFIED: `@Disabled` on `BookshelfViewModelTest`'s `resuming names the book it was asked
    // for` -> 16/22 = 0.7273, reported and failed. (One test, two lines: `resume`'s
    // `viewModelScope.launch` and its body.)
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.75"),
      includes = listOf("io.github.helios57.nitrosonic.book.BookshelfViewModel"),
    ),
    // The three view models' coroutine and `Flow` codegen -- `$resume$1`, `$load$1`, `$onBook$1`,
    // `$playChapter$1`, `$seekToChapter$1`, `$endOfChapterTimer$1`, `$nudge$1`, `$playPause$1`, the
    // `$$inlined$map$1` and `$$inlined$flatMapLatest$1` families, and the `$2`/`$3` bodies of
    // `BookPlayerViewModel`'s `init`.
    //
    // LINE, and this is the other half of the ruling the BRANCH rules above make: these classes
    // measure 0.375-0.60 BRANCH because a `suspend` continuation's state machine emits arms the
    // compiler chose, not arms an author wrote. What is worth knowing about them is whether they
    // ran. Exactly the split `:feature:library` and `:core:database` already make for the same
    // codegen.
    //
    // MEASURED, all of them, LINE: `$$inlined$map$1` 2/3 = 0.6667 (twice -- `BookshelfViewModel`'s
    // and `BookPlayerViewModel`'s; the lowest here, and its third line is `map`'s collector
    // adapter); `BookPlayerViewModel$3` 4/5 = 0.8000; every other class 1/1 to 6/6 at 1.0000.
    // Floored at 0.65 -- one line of headroom under the lowest, a real number this run produced.
    //
    // EXCLUDED, and each exclusion is a class that measures 0 rather than one that is unimportant:
    // the three outer view-model classes (their own rules are above; a `*` include matches the
    // bare name too, since JaCoCo's `*` matches the empty string), and the three anonymous seam
    // adapters `BookshelfViewModel.1` (0/4), `BookViewModel.1` (0/12) and
    // `BookPlayerViewModel.1` (0/19), which exist only to be constructed by Hilt and cannot run
    // without Room and a bound `MediaSession`. **They are written with a literal `.`, not a `$`**:
    // `JavaNames.getQualifiedClassName` replaces `$` with `.` before any pattern sees the name, so
    // a pattern containing `$` can never match -- this table's own header records that, and this
    // is the first entry in it to need the dotted form for an exclude rather than a `*`.
    //
    // FALSIFIED: the same withholding that falsifies the `BookshelfViewModel` rule above --
    // `@Disabled` on `resuming names the book it was asked for` -- takes
    // `BookshelfViewModel$resume$1` from 1/1 to **0/1 = 0.0000**, which this rule reports and
    // fails on independently of the LINE rule over the outer class.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.65"),
      includes = listOf(
        "io.github.helios57.nitrosonic.book.BookshelfViewModel*",
        "io.github.helios57.nitrosonic.book.BookViewModel*",
        "io.github.helios57.nitrosonic.book.BookPlayerViewModel*",
      ),
      excludes = listOf(
        "io.github.helios57.nitrosonic.book.BookshelfViewModel",
        "io.github.helios57.nitrosonic.book.BookViewModel",
        "io.github.helios57.nitrosonic.book.BookPlayerViewModel",
        "io.github.helios57.nitrosonic.book.BookshelfViewModel.1",
        "io.github.helios57.nitrosonic.book.BookViewModel.1",
        "io.github.helios57.nitrosonic.book.BookPlayerViewModel.1",
      ),
    ),
    // ---- Plan 4 Task 9, piece 5: the screens. ----
    //
    // `BookLabelsKt` -- `formatSpeed`, `chapterRowLabel` and the other words these screens put
    // together -- LINE 33/33 = 1.0000 (BRANCH 11/11). `ListeningTimeKt`, one line, is the sum behind
    // every "left" and has no branch at all.
    //
    // **These functions are in their own files so that they can be gated at all**, which is
    // this module's most load-bearing convention and the one `CoverArtCacheKey.kt` was split out
    // of `CoverArt.kt` to obey: every top-level declaration in a Kotlin file compiles into one
    // file-class, and the three `@Composable` file-classes beside them measure LINE **0**. Folding
    // one of them into a screen would silently delete this gate.
    //
    // FALSIFIED: `@Disabled` on `BookLabelsTest`'s three `formatSpeed` cases (`the speed reads as
    // one decimal place with an x`, `a speed arrived at by stepping still reads as one decimal
    // place`, `the speed's decimal separator is a dot under any default locale`) -> 32/33 = 0.97.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.book.BookLabelsKt",
        "io.github.helios57.nitrosonic.book.ListeningTimeKt",
      ),
    ),
    // WHAT THIS MODULE DELIBERATELY DOES NOT GATE, and why it is a list rather than a rule.
    //
    // Measured on this tree, from a plain `:feature:book:test` + `jacocoTestReport` -- i.e. from
    // the **JVM tier alone**, which is still what these numbers describe:
    //
    //   `BookshelfScreenKt`   LINE 0/64    `BookScreenKt`     LINE 0/82
    //   `BookPlayerScreenKt`  LINE 0/115   `BookCoverKt`      LINE 0/23
    //   plus their Compose-generated `$$inlined$items$default$N` adapters, all 0/1 or 0/3
    //   `BookPlaybackLauncher`  LINE 0/20  `BookTimelineReader`  LINE 0/9
    //   the three anonymous seam adapters, LINE 0/4, 0/12 and 0/19
    //
    // A `@Composable` executes only inside a real composition, which is why every one of those
    // reads 0 and why no JVM floor can ever reach them. This paragraph used to go on to say that
    // "no tier that has ever run in this repository can execute one line of these files", and
    // **that half is now false**: `:feature:book:connectedDebugAndroidTest` runs a real
    // composition, it has now been executed, and the four Composable file-classes are no longer
    // at 0. See the STATUS block below for what they actually measure. The two non-Composable
    // entries -- `BookPlaybackLauncher` and `BookTimelineReader` -- are still 0 on both tiers.
    //
    // **STATUS: THE SUITE HAS NOW RUN, THE NUMBERS BELOW ARE MEASURED, AND THERE IS STILL NO
    // FLOOR. READ ALL THREE PARTS OF THAT BEFORE ADDING ONE.**
    //
    //   - Three instrumented suites exist -- `BookshelfContentTest`, `BookContentTest` and
    //     `BookPlayerContentTest` -- over the stateless halves of the three screens, and this
    //     module is on `.forgejo/workflows/e2e.yml`'s emulator line and `pr.yml`'s
    //     androidTest-compile line (both re-checked at this commit, not inherited from the note
    //     that first claimed them).
    //   - **They were executed for the first time on 2026-08-31 and are 42/42 green.**
    //     `feature/book/build/outputs/androidTest-results/.../TEST-*.xml` read
    //     `tests="42" failures="0" errors="0" skipped="0"`. The paragraph that used to stand here
    //     -- "not one of those tests has ever been executed" -- is therefore retired, and the
    //     prediction it carried was wrong in the good direction: nothing failed, and neither of
    //     the two failures it told the next reader to expect (`SleepTimerRow`'s seven controls in
    //     a non-scrolling `Row`, the lazy-list scroll positions) materialised.
    //
    // MEASURED, from `feature/book/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml`
    // after that run, with the instrumented `.ec` merged in -- the four classes this block exists
    // to talk about, all of which read LINE **0** before it:
    //
    //   BookCoverKt          LINE 22/23  = 0.9565     (BRANCH 23/52  = 0.4423)
    //   BookPlayerScreenKt   LINE 93/115 = 0.8087     (BRANCH 118/322 = 0.3665)
    //   BookshelfScreenKt    LINE 46/64  = 0.7188     (BRANCH 59/172 = 0.3430)
    //   BookScreenKt         LINE 55/82  = 0.6707     (BRANCH 49/196 = 0.2500)
    //
    // The BRANCH column is recorded only to show why LINE is the counter here and is not a
    // candidate for a floor: it is the Compose compiler's `$changed`/`$dirty` weave, measured at a
    // third to a half whatever the tests do, exactly as this table's own doc comment predicts.
    //
    // **These four ratios come from `:feature:book`'s own suite alone, and that was measured
    // rather than assumed.** `mergedExecutionData` hands every module every project's `.ec`, so
    // `:app`'s audiobook journeys could in principle have been paying for part of the numbers
    // above. With `:app`'s, `:core:media`'s, `:core:database`'s and `:feature:requests`'s
    // `outputs/code_coverage` moved aside and the report regenerated over this module's `.ec`
    // alone, all four ratios came back **byte-identical**. So a floor here would gate this
    // module's suite and nothing else -- which is the property a per-module floor is supposed to
    // have, and the first time anyone in this table has checked it rather than hoping for it.
    //
    // **WHY THERE IS STILL NO FLOOR, AND IT IS NOT THE OLD REASON.** The blocker used to be that
    // no number existed. A number exists now. What does not exist is a **falsification**, and this
    // table's standing rule is that a floor arrives with one it actually ran -- a minimum that was
    // reasoned about rather than fired is the defect the whole table is built against, and it is
    // the one defect a plausible-looking number makes *harder* to spot, not easier.
    //
    // The falsification cannot be faked from what is on disk, and the reason is specific rather
    // than procedural. Withholding a test changes the *test* class; the production class is
    // untouched, so JaCoCo goes on matching the previous run's `.ec` to it by class id and credits
    // every line that test used to cover. `Jacoco.kt`'s own header records this footgun. Re-reading
    // the XML after an `@Disabled` therefore measures nothing at all -- it reproduces the baseline
    // and reads like a floor that cannot fire. **A falsification here needs a fresh
    // `connectedDebugAndroidTest`, i.e. a device.**
    //
    // The emulator died between this module's run and `:feature:requests`'s, mid-task, with no
    // host reboot behind it (`last reboot` still reads 2026-08-27) and no OOM in the kernel log --
    // `adb devices` empty, the adb server itself still alive, and no `qemu-system-x86_64` for
    // `muplay37` left on the host. That is *not* the failure mode CLAUDE.md records under "Neither
    // the emulator nor the container survives a session restart", where qemu survives and only the
    // adb server dies; here the emulator process itself is gone, and `adb start-server` cannot
    // reach a device that is not running.
    //
    // WHAT HAS TO HAPPEN, AND WHO DOES IT. Whoever next has a working emulator, in this order:
    //   1. `./gradlew :feature:book:assembleDebugAndroidTest :feature:book:assembleDebug` (no
    //      device needed), then
    //      `ci/device-lock.sh ./gradlew :feature:book:connectedDebugAndroidTest`, then
    //      `./gradlew :feature:book:jacocoTestReport`. Confirm the four ratios above still hold
    //      before trusting them -- they are a measurement of one commit, not a property, and this
    //      file records twice what a stale recorded number costs the reader who believes it.
    //   2. For each class, withhold the test(s) that drive it with JUnit 4's **`@Ignore`** -- not
    //      the `@Disabled` every other falsification in this table names. Those are all JVM-tier
    //      withholdings and this module's JVM tier is JUnit 5; `src/androidTest` here imports
    //      `org.junit.Test`, so `@Disabled` is not even on its classpath. Then re-run
    //      `connectedDebugAndroidTest` (**not** just the report -- see the paragraph above on why
    //      the `.ec` lies otherwise), re-read the XML, and confirm
    //      `jacocoTestCoverageVerification` goes BUILD FAILED at the minimum you intend to ship.
    //   3. Add the four LINE floors with `requiresInstrumentedData = true`, each carrying the
    //      number its falsification actually dropped to, written down beside it like every other
    //      entry in this table.
    //
    // One thing step 2 should expect, because it decides whether three of these four floors are
    // worth having at the minimum they look like they deserve: `BookScreenKt` at 0.6707 and
    // `BookshelfScreenKt` at 0.7188 are a long way below this project's usual 0.90, and the gap is
    // not slack a test can take up. It is the stateful `BookScreen`/`BookshelfScreen` halves,
    // which these suites deliberately do not compose at all -- only the `*Content` halves. A floor
    // set just under the measured ratio gates the stateless half honestly; one set at 0.90 would
    // be red on the first CI run for a reason no test can fix.
    //
    // Until step 3 happens these classes go on being named by `warnUngatedClasses` on every run,
    // which is the honest signal. The two non-Composable entries above -- `BookPlaybackLauncher`
    // and `BookTimelineReader` -- are not covered by the new suites either and keep the same
    // admission for a different reason: both need Room and a bound `MediaSession`, and mocks are
    // banned project-wide.
  ),
  // Plan 3 Task 9 (`:feature:player`). Every number below is MEASURED from
  // `./gradlew :feature:player:jacocoTestReport` (JVM) and from this module's own
  // `connectedDebugAndroidTest` run (instrumented) at commit time.
  //
  // The BRANCH/LINE split is this table's standing ruling, applied to a module that is mostly
  // Compose: the author-written logic (the pure state mapping, the formatter, the ViewModel) gets
  // BRANCH, and the `@Composable` file-classes get LINE, because the Compose compiler weaves
  // `$changed`/`$dirty` skip branches into the same method bodies as the author's own `if`s and no
  // class-granular exclusion can separate them.
  ":feature:player" to listOf(
    // `PlayerUiStateKt` -- `playerUiState`, `displayPosition` and `formatDuration` -- 10/10 =
    // 1.0000 BRANCH, 14/14 LINE, from **JVM data alone** (`PlayerUiStateTest`, fifteen tests, no
    // emulator). That is the whole
    // reason this mapping is a top-level function in its own file rather than a `ViewModel` method
    // or a line inside `PlayerScreen.kt`: `:feature:library`'s `CoverArtCacheKey.kt` header records
    // what happens otherwise -- a pure function sharing a file-class with a Composable measures its
    // own branches drowned in the Composable's synthetic ones, and no floor can reach it.
    //
    // `PlayerUiState`/`PlayerUiState*` ride along, carrying zero BRANCH counters of their own (a
    // sealed interface, a `data object` and a `data class` with no body), so they cannot move this
    // ratio; they are listed only so `warnUngatedClasses` has nothing to say about them on every
    // run. The floor is not thereby vacuous: all 14 branches (2026-12-22) come from `PlayerUiStateKt`.
    //
    // Falsified by withholding the covering test, not by raising the minimum: at a measured 1.0000
    // a higher minimum is rejected by JaCoCo before it compares anything ("given minimum ratio is
    // 1.01, but must be between 0.0 and 1.0"), which is the same configuration error zero-coverage
    // code would produce. With `PlayerUiStateTest` moved aside this floor reports "Rule violated
    // for class io.github.helios57.nitrosonic.player.PlayerUiStateKt: branches covered ratio is 0.00, but expected
    // minimum is 0.90", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.player.PlayerUiStateKt",
        "io.github.helios57.nitrosonic.player.PlayerUiState",
        "io.github.helios57.nitrosonic.player.PlayerUiState*",
      ),
    ),
    // `PlayerViewModel`'s own decisions, both measuring 1.0000 BRANCH from **JVM data alone**
    // (`PlayerViewModelTest`, thirteen tests, no emulator) -- which is the whole reason the class
    // is constructed over a `PlaybackControls` seam rather than over `PlaybackConnection` directly.
    //
    //   `PlayerViewModel`                 4/4 -- `commitScrub`'s `?: return` (the tap that moved
    //                                     nothing must not seek) and `thumb`'s (a thumb with
    //                                     nothing playing rates nothing).
    //   `PlayerViewModel$playPause$1`     2/2 -- pause-if-playing / play-if-paused, the one
    //                                     decision in the class a user meets on every tap.
    //
    // It read 2/2 until the thumbs landed, and the line above it used to name `scrubTo`'s
    // coerce-at-zero as the second pair. That was wrong, and wrong in this repository's
    // most-recorded way: `coerceAtLeast` compiles to `Math.max`, which carries no JaCoCo branch
    // counter at all (CLAUDE.md), so the test that proves a scrub cannot go negative moves nothing
    // here and never did. The pair actually counted was `commitScrub`'s elvis. Said plainly because
    // the next person to withhold `a scrub before the start of the track is clamped to zero` on
    // this comment's say-so would see green and learn the wrong lesson.
    //
    // `thumb`'s guard reads `controls.state.value.mediaId ?: return`. Its first version went
    // through `uiState` -- `(uiState.value as? Content)?.playback?.mediaId ?: return` -- which put
    // this class at 8/10 and red, because `Content` exists only where `playback.mediaId` is
    // non-null and two of that chain's four null checks were therefore unreachable. The fix was to
    // read the live state rather than to lower the floor: an unreachable branch is a counter no
    // test can ever move, and a floor written around one gates nothing.
    //
    // **Exact names beside a narrow wildcard, not `"PlayerViewModel*"`** -- the same ruling
    // `:feature:library` records for its own two view models. That wildcard cannot hold a BRANCH
    // floor here: it matches `PlayerViewModel$1`, the Hilt-only `PlaybackControls` adapter, which
    // no JVM test can reach. `*playPause*` is narrow enough to name the one nested class that
    // carries branches, and it also matches `PlayerViewModel$1$play$1`/`$pause$1` (zero counters of
    // either kind, JaCoCo's NaN pass) which is harmless.
    //
    // Falsified by withholding the covering test rather than by raising the minimum -- at a
    // measured 1.0000 JaCoCo rejects a minimum above 1.0 before it compares anything, which is the
    // same configuration error zero-coverage code produces and proves nothing. With
    // `PlayerViewModelTest` moved aside: "Rule violated for class io.github.helios57.nitrosonic.player.PlayerViewModel:
    // branches covered ratio is 0.00, but expected minimum is 0.90", BUILD FAILED.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.player.PlayerViewModel",
        "io.github.helios57.nitrosonic.player.PlayerViewModel*playPause*",
        // Where a skip back lands, in this part of a book or the one before: 6/6 on the JVM tier, 2026-12-22.
        "io.github.helios57.nitrosonic.player.PlayerViewModelKt",
      ),
    ),
    // The view model's coroutine and `Flow` codegen -- `$2` (the `init` block's connect launch),
    // `$next$1`, `$previous$1`, `$playPause$1`, `$commitScrub$1`. All 1.0000 LINE from JVM data
    // alone (1/1, 1/1, 1/1, 2/2, 3/3), floored at 0.90.
    //
    // LINE, for the reason `:core:database`'s and `:feature:library`'s equivalent rules are LINE:
    // what is worth knowing about compiler-generated continuation machinery is whether it ran, not
    // which state-machine arms the compiler emitted.
    //
    // Two exclusions, and both are load-bearing:
    //
    //  * `PlayerViewModel` itself, because a `"...*"` include matches the bare name too (JaCoCo's
    //    `*` matches the empty string) and it would arrive here at 23/26 = 0.8846, dragging a floor
    //    that every class it is meant to gate clears at 1.0000. Its three missing lines are the
    //    `@Inject` secondary constructor's own body, reachable only through Hilt -- exactly the
    //    shape, and the ratio, `:feature:library` records for `LibraryViewModel` at 36/39.
    //  * `PlayerViewModel$1` -- written `PlayerViewModel.1`, because a literal `$` in a pattern
    //    never matches (see this table's own doc, gotcha 3: JaCoCo presents the class as
    //    `PlayerViewModel.1`). It is the anonymous `PlaybackControls` adapter the `@Inject`
    //    constructor builds, 0/10 LINE, reachable **only** through Hilt's DI graph: this module's
    //    own instrumented suite composes the screens over a hand-built view model, which is what
    //    covers everything else here and is deliberately not a Hilt graph. Task 10's end-to-end
    //    journey is what reaches it, and until then it is named, at 0.0000, in
    //    `warnUngatedClasses`'s output on every run -- the same shape `:feature:library` used for
    //    `CoverArtKt` between its own Task 9 and Task 10.
    //
    // Falsified with `PlayerViewModelTest` withheld: BUILD FAILED naming each of the five at 0.00.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.player.PlayerViewModel*"),
      excludes = listOf(
        "io.github.helios57.nitrosonic.player.PlayerViewModel",
        "io.github.helios57.nitrosonic.player.PlayerViewModel.1",
        // `map`'s collector adapter, floored just below at its own ceiling. See there.
        "io.github.helios57.nitrosonic.player.PlayerViewModel.special..inlined.map.1",
      ),
    ),
    // `PlayerViewModel$special$$inlined$map$1` -- the collector adapter Kotlin generates for the
    // `.map { it.mediaId }` in front of the rating subscription. **2/3 LINE, and that is its
    // ceiling**: this table already records the identical class at the identical ratio for
    // `:core:database`'s `CastSettings`, where it stays 2/3 even with the connected `.ec` merged
    // in. The third line is `map`'s own `collect` return, which nothing this side of the flow
    // machinery executes.
    //
    // Its own floor at 0.60 rather than an exclusion, for the reason that entry gives: the
    // question a LINE floor over generated machinery answers is whether it *ran*, and 0.60 is
    // under the 0.6667 ceiling and over nothing. It arrived here when the thumbs added the flow;
    // before that this family had no `map` in it and the 0.90 rule covered every member.
    //
    // Falsified by withholding `PlayerViewModelTest`: `lines covered ratio is 0.00, but expected
    // minimum is 0.60`.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.60"),
      // Dots, not `$`: JaCoCo presents the class as `PlayerViewModel.special..inlined.map.1` and a
      // literal `$` in a pattern never matches. This table's own doc, gotcha 3.
      includes = listOf("io.github.helios57.nitrosonic.player.PlayerViewModel.special..inlined.map.1"),
    ),
    // `PlayerViewModel$1`, the anonymous `PlaybackControls` adapter the `@Inject` constructor
    // builds: **22/22 LINE = 1.0000**, measured 2026-12-22. It is excluded from the rule above and
    // gated here instead because it is the one class in this module that no JVM test can reach --
    // this module's own device suite composes over a hand-built `PlaybackControls` on purpose, so
    // the adapter that binds the real `PlaybackConnection` is reachable only through Hilt's graph,
    // i.e. only from `:app`'s `PlaybackJourneyTest`. Between Task 9 and Task 10 it stood at 0/10
    // and was named, with that ratio, in `warnUngatedClasses`'s output on every run.
    //
    // Every line is covered, and getting them is why two journeys exist in the shape they do:
    // `state`, `connect`, `isPlaying`, `play` and `pause` come free from any journey that plays
    // something, but `next`, `previous` and `seekTo` need the Next, Previous and seek-bar controls
    // driven against a live session (`theOnScreenControlsDriveTheRealSession`), and `retry` needs a
    // session that has actually failed (`tryAgainRestartsASessionMedia3HasMovedToIdle`). Without
    // the first this rule sits at 7/15; without the second, at 10/15.
    //
    // **It read 10/15 = 0.6667 and was red on master from 674120e (2026-09-03) until 2026-09-05,
    // and nothing noticed.** That commit added `retry` to this adapter -- five lines, no caller in
    // any test -- and the only thing that can see it is a full instrumented coverage run, which is
    // the emulator job. The number in this comment said 10/10 throughout. Two things follow, and
    // both are already rules elsewhere in this file: a recorded ratio is a measurement with a
    // timestamp rather than a property, and **a floor over a class only Hilt can build goes stale
    // the moment somebody adds a member to it** -- there is no cheaper tier that would have
    // complained.
    //
    // **26 lines since the skip back of 2026-12-22.** `positionMs` and `seekTo(index, ..)`, three
    // lines, run only when the mini player's "Back 30 seconds" is tapped over a book; without a
    // journey that does it this reads 23/26 = 0.8846 and is red.
    //
    // Falsified by withholding the covering data rather than by raising the minimum, since it
    // measures 1.0000: with the instrumented `.ec` files moved aside this reports
    // `io.github.helios57.nitrosonic.player.PlayerViewModel.1: lines covered ratio is 0.00, but expected minimum is
    // 0.90`, BUILD FAILED.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      // Written `PlayerViewModel.1`, not `PlayerViewModel$1`: a literal `$` in a JaCoCo pattern
      // never matches, because the report presents the class as `PlayerViewModel.1`.
      includes = listOf("io.github.helios57.nitrosonic.player.PlayerViewModel.1"),
      requiresInstrumentedData = true,
    ),
    // The three `@Composable` file-classes, LINE, instrumented. LINE and not BRANCH per this
    // table's standing ruling, and the numbers say why plainly: these same three measure 0.6364,
    // 0.5865 and 0.4706 BRANCH, and essentially every missing branch is Compose codegen --
    // `$changed`/`$dirty` skip bitmasks the compiler weaves into the author's own method bodies,
    // which no class-granular exclusion can separate and no user-reachable behaviour corresponds
    // to. Gating those would be gating the Compose compiler.
    //
    // MEASURED from a merged JVM + instrumented report, `:feature:player:connectedDebugAndroidTest`
    // 24/24 green:
    //
    //   PlayerScreenKt  58/61 = 0.9508     MiniPlayerKt  47/49 = 0.9592
    //   ArtworkKt       20/21 = 0.9524
    //
    // And 2026-12-22, 93/93 green, with the queue, its drag and the sleep timer's menu:
    //
    //   PlayerScreenKt 297/301   MiniPlayerKt 155/158   ArtworkKt  21/22
    //   QueueScreenKt  136/139   QueueDragKt   38/38    RowDragState 63/63   SleepTimerKt 72/72
    //
    // This module carries its own instrumented suite rather than waiting for Task 10's journey,
    // and that is what makes 0.90 an honest number here instead of the 0.7377/0.7551 these two
    // measured before it existed. Both stateless overloads are `internal` for exactly that reason,
    // and both Hilt-bound entry points are composed over a hand-built `PlayerViewModel`, which is
    // what covers the `collectAsStateWithLifecycle` hop the JVM tier cannot see.
    //
    // The lines still missing are the `hiltViewModel()` default-argument expressions and their
    // `$default` bridges -- the one thing in these files that genuinely needs a Hilt graph, i.e.
    // Task 10. A fourth missed line takes `MiniPlayerKt` to 46/49 = 0.9388 and a fifth to 0.9184,
    // so the headroom here is real but thin: somebody should look before lowering it.
    //
    // Watched failing at its real minimum with the instrumented `.ec` deleted, which is what
    // `requiresInstrumentedData = true` claims: all three drop to 0.00 and
    // `jacocoTestCoverageVerification` names each one.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.player.PlayerScreenKt",
        "io.github.helios57.nitrosonic.player.MiniPlayerKt",
        "io.github.helios57.nitrosonic.player.ArtworkKt",
        "io.github.helios57.nitrosonic.player.QueueScreenKt",
        "io.github.helios57.nitrosonic.player.QueueDragKt",
        "io.github.helios57.nitrosonic.player.RowDragState",
        "io.github.helios57.nitrosonic.player.SleepTimerKt",
      ),
      requiresInstrumentedData = true,
    ),
    // The play queue's one mapping, and the reason it is a top-level function in its own file:
    // `queueUiState` turns what the player reports about its own timeline into rows a screen can
    // draw -- which row is playing, and which of the two arrows each row may offer. `QueueScreen.kt`
    // could have held it and `QueueViewModel` could have been a method; `:feature:library`'s
    // `CoverArtCacheKey.kt` header records what happens then -- a pure function sharing a
    // file-class with a Composable measures its own branches drowned in the Composable's synthetic
    // ones, and no floor can reach it.
    //
    // MEASURED 2026-09-06: 4/4 = 1.0000 BRANCH, 14/14 LINE, from **JVM data alone**
    // (`QueueUiStateTest`'s eight tests and `QueueViewModelTest`'s seven). 20/20 since 2026-12-22,
    // with how long the queue still plays, and 10/10 in `QueueUiState.Content`.
    // `requiresInstrumentedData` is deliberately absent -- this decision never needs an emulator.
    //
    // `QueueUiState`, `QueueUiState*` and `QueueRow` ride along carrying **zero BRANCH counters**
    // of their own (a sealed interface, a `data object`, two `data class`es), so per-CLASS they
    // answer JaCoCo's NaN and cannot move this rule; they are named only so `warnUngatedClasses`
    // has nothing to say about them on every run. The rule is not thereby vacuous: all 4 branches
    // are `QueueUiStateKt`'s.
    //
    // **FALSIFIED, and the two attempts that did *not* move it are the more useful half.** All
    // four measured with `@Disabled` and `:feature:player:jacocoTestReport --rerun-tasks`:
    //
    //   `an empty queue has nothing to show` withheld, `QueueUiStateTest` only  -> still 4/4
    //   `the row the player is on is the one marked as playing` withheld, ditto -> still 4/4
    //   the empty arm withheld from **both** test classes at once               -> 3/4 = 0.7500
    //   every test that renders a queue of more than one row, both classes      -> 3/4 = 0.7500
    //
    // `QueueViewModelTest` is a second caller of `queueUiState` -- `uiState` is
    // `controls.queue.map(::queueUiState)`, so its assertions walk the same four branches. That is
    // CLAUDE.md's "a recorded floor falsification goes stale when a second caller appears", met on
    // the day the floor was written rather than months later. **This floor holds the mapping and
    // holds no individual test**: do not delete a test here because withholding it leaves this
    // green.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.player.QueueUiStateKt",
        "io.github.helios57.nitrosonic.player.QueueUiState",
        "io.github.helios57.nitrosonic.player.QueueUiState*",
        "io.github.helios57.nitrosonic.player.QueueRow",
      ),
    ),
    // `QueueViewModel` itself -- **18/21 = 0.8571 LINE**, JVM data alone (`QueueViewModelTest`,
    // seven tests, no emulator).
    //
    // LINE and not BRANCH because this class has **no BRANCH counters at all**: it holds no
    // decisions. Every `if` the play queue owns is either `QueueSnapshotKt`'s in `:core:media` (may
    // this index be removed, moved, played) or `queueUiState`'s above, which is exactly the split
    // the `QueueControls` seam exists to make -- the view model is five one-line launches and a
    // `map`. A BRANCH rule here would match a class with zero counters of its kind, answer NaN,
    // gate nothing, and `warnVacuousFloors` would say so.
    //
    // Floored at 0.85. The three missing lines are the `@Inject` secondary constructor's own body,
    // reachable only through Hilt -- the same shape and nearly the same ratio `PlayerViewModel`
    // records above at 23/26 and `:feature:library` records for `LibraryViewModel` at 36/39.
    // Losing one further line reads 17/21 = 0.8095 and fires.
    //
    // FALSIFIED 2026-09-06 by withholding the covering data rather than by raising the minimum:
    // `@Disabled` on the whole `QueueViewModelTest` -> **0/21 = 0.0000**, red.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.85"),
      includes = listOf("io.github.helios57.nitrosonic.player.QueueViewModel"),
    ),
    // The view model's coroutine and `Flow` codegen, LINE, for the reason the `PlayerViewModel*`
    // rule above is LINE: what is worth knowing about compiler-generated continuation machinery is
    // whether it ran, not which state-machine arms the compiler emitted.
    //
    // MEASURED 2026-12-22, JVM data alone: `$2` (the `init` block's connect launch), `$jumpTo$1`,
    // `$remove$1`, `$move$1`, `$shuffleNext$1` and `$clear$1`, 1/1 each. The 0.65 that stood here was
    // for the class `map` generates, and `uiState` is a `combine` since the time left is in it.
    //
    // Two exclusions, both load-bearing and both copied from the `PlayerViewModel*` rule above:
    //
    //  * `QueueViewModel` itself, because a `"...*"` include matches the empty string too and it
    //    would arrive here at 0.8571, dragging a rule every class it is meant to gate clears. It
    //    has its own floor immediately above.
    //  * `QueueViewModel$1` -- written `QueueViewModel.1`, because a literal `$` in a JaCoCo
    //    pattern never matches (this table's own doc, gotcha 3). It is the anonymous
    //    `QueueControls` adapter the `@Inject` constructor builds over `PlaybackConnection` and
    //    `QueueEditor`: **0/10 LINE** here, reachable only through Hilt's graph, which is
    //    `:app`'s `QueueJourneyTest`. Not measured with that data in, so it has no floor.
    //
    // FALSIFIED 2026-09-06 with `@Disabled` on the whole `QueueViewModelTest`: every class in this
    // set drops to 0.0000, and `jacocoJvmCoverageVerification` names each one.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.player.QueueViewModel*"),
      excludes = listOf(
        "io.github.helios57.nitrosonic.player.QueueViewModel",
        // `QueueViewModel.1`, not `QueueViewModel$1`: a literal `$` in a pattern never matches.
        "io.github.helios57.nitrosonic.player.QueueViewModel.1",
      ),
    ),
    // `QueueFeedbackKt` -- `queueEditMessage`, the sentence a queue edit is confirmed with.
    //
    // MEASURED 2026-09-06 from the JVM tier alone (`QueueFeedbackTest`, six tests):
    // **6/6 = 1.0000 BRANCH**, 6/6 LINE (22/22 and 18/18 since 2026-12-22, with what was removed and
    // the undo of it). Six branches: the `when` over the two `QueueEdit` arms,
    // and a singular/plural `if` inside each.
    //
    // FALSIFIED, and the result is the reason this is 1.00 rather than the house-usual 0.90 --
    // **no single withheld test moves it at all**:
    //
    //  * withhold `an appended album is reported with the number of tracks it added` -> 6/6, green.
    //  * withhold `several tracks inserted next are reported with their number`      -> 6/6, green.
    //  * withhold both                                                               -> 6/6, green.
    //
    // Because two other tests are second callers of the same plural arms: the distinctness test
    // compares `Appended(4)` with `InsertedNext(4)`, and the view-model test emits `Appended(2)`.
    // Withholding all three plural-reaching cases leaves **5/6 = 0.8333** (only `InsertedNext`'s
    // plural arm goes, the view model still covering `Appended`'s), and `@Disabled` on the whole
    // class gives **0/6 = 0.0000**. A 0.90 floor would therefore have been satisfied by exactly the
    // state this floor exists to refuse, and 0.8333 is the nearest a partial withholding gets to
    // it. Read that as this table's standing warning: a floor is not evidence about any one test.
    //
    // Note what the floor does *not* hold. The **words** are the behaviour here -- a mapping that
    // said "Added to the queue" for a "play next" is 6/6 covered -- and what refuses that is
    // `QueueFeedbackTest` asserting on the literal sentences. Measured against three mutations:
    // both arms made identical -> 4 failures; the count dropped from the appended arm -> 2;
    // the view model reporting a constant -> 1.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.player.QueueFeedbackKt"),
    ),
    // `QueueFeedbackViewModel` and the class kotlinx-coroutines generates behind its `map`.
    //
    // MEASURED 2026-09-06, JVM tier alone: the view model **3/4 = 0.7500 LINE** (the missing line
    // is the `@Inject` secondary constructor, which only Hilt's graph builds -- the same three
    // lines `QueueViewModel` is short for the same reason), `$special$$inlined$map$1` **2/3 =
    // 0.6667** and `$special$$inlined$map$1$2` 2/2. The 0.6667 is not a missing test: that class is
    // compiled from kotlinx-coroutines' own `SafeCollector.common.kt` and its missed line is
    // `collect`'s normal return, which a flow the test cancels never reaches. So 0.65 is the
    // ceiling this set can be held to, and one rule with no excludes holds all three -- `element =
    // "CLASS"` checks each individually, so the view model cannot be dragged along by the others.
    //
    // Re-measured 2026-12-22 with the undo in it: the view model **5/8 = 0.6250**, still short of
    // nothing but its `@Inject` constructor, so 0.60. `QueueFeedbackViewModel$1`, the adapter that
    // constructor builds, is 0/3 here and left out: only Hilt's graph reaches it.
    //
    // FALSIFIED 2026-09-06: `@Disabled` on `the view model reports one message per edit, in order`
    // alone sends every class in this set to **0.0000** and the rule names each one. The other five
    // tests in the file are pure-function tests and touch none of it.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.60"),
      includes = listOf("io.github.helios57.nitrosonic.player.QueueFeedbackViewModel*"),
      excludes = listOf("io.github.helios57.nitrosonic.player.QueueFeedbackViewModel.1"),
    ),
  ),
  // 78/81 = 0.9630 LINE across the whole module, re-measured at Plan 3 Task 10 with
  // `PlaybackJourneyTest` in the run (the module has grown since the 61/63 recorded here before
  // it; 20/21 = 0.9524 before Task 10's journeys existed at all). The three lines still missing are
  // `CleartextPolicyModule`'s single release-variant line, `NitrosonicAppKt`'s one uncovered line and
  // the inlined `entryProvider` bridge. The
  // one BUNDLE-element rule in this table -- see
  // coverageFloors's own doc above for why an aggregate is the right shape here specifically, and
  // why there is no BRANCH entry.
  // `requiresInstrumentedData`: every line here is Compose/DI wiring the emulator journey runs;
  // from the JVM alone this module measures 1/21 = 0.04.
  // Plan 6 Task 12. The settings **slot** -- a screen that renders whatever `SettingsSection`
  // implementations the Hilt graph contains and names none of them.
  ":feature:settings" to listOf(
    // Measured on the JVM tier, 2026-12-22: `SettingsViewModel` 3/3, `SettingsSectionKt` 1/1 and
    // `SectionCopyKt` 2/2. With `SectionCopyTest` withheld the last one reads 0/2.
    //
    // What it is intended to gate: `SettingsViewModel` is the slot's only logic (`orderedSections`,
    // in `SettingsSectionKt`) and it is pure JVM -- a `Set` has no order, so returning it untouched
    // makes the screen's layout a function of Dagger's codegen order. `SettingsViewModelTest`
    // drives it with four cases; `ci/mutation-probes.sh`'s `renderer-direct/section-order-ignored`
    // is the falsification.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.settings.SettingsViewModel",
        "io.github.helios57.nitrosonic.settings.SettingsSectionKt*",
        "io.github.helios57.nitrosonic.settings.SectionCopyKt",
      ),
    ),
    // `SectionPartsKt`, the switch row and the "More about this" button the sections share, is
    // 41/41 from this module's own device suite, 2026-12-22. `SettingsScreenKt` is 27/38 from that
    // suite alone: the rest is the overload with the view model, which only `:app`'s journeys
    // compose. Neither is falsified.
    //
    // LINE and not BRANCH because `SettingsScreenKt` is `@Composable` code: the Compose compiler
    // weaves `$changed`/`$dirty` recomposition-skip branches into every composable body, so a
    // BRANCH rule here measures the Compose compiler rather than this project's work -- the split
    // this table's own header describes. Covered by `:feature:settings`'s own
    // `SettingsScreenTest` (three cases: the empty state, a section the screen has never heard of,
    // and the rendered order read off the composition's geometry).
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.settings.SettingsScreenKt",
        "io.github.helios57.nitrosonic.settings.SectionPartsKt",
      ),
      requiresInstrumentedData = true,
    ),
  ),
  // Plan 6 Task 12 contributes the renderer-direct section into this module; Plan 6 Task 10 owns
  // the module itself (the device list, the cast button, the volume control).
  ":feature:castpicker" to listOf(
    // What the speaker list says, names included: 60/60 on the JVM tier, 2026-12-22.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.castpicker.CastUiStateKt",
      ),
    ),
    // 49/49 on the JVM tier, 2026-12-22.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.95"),
      includes = listOf(
        "io.github.helios57.nitrosonic.castpicker.CastViewModel",
      ),
    ),
    // 14/15 = 0.9333 from this module's own device suite, 2026-12-22. Not falsified.
    //
    // `RendererDirectSectionKt` is the file's top-level half: the copy constants and the stateless
    // `RendererDirectSwitch` composable. LINE, because it is Compose. Covered by
    // `RendererDirectSectionTest` on the device; the *content* of the copy is gated separately and
    // on the JVM tier by `RendererDirectCopyTest`, which is the assertion that actually matters
    // here -- a rendered string nobody reads is not an informed choice.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.castpicker.RendererDirectSectionKt"),
      requiresInstrumentedData = true,
    ),
    // 12/12 from the same run. Not falsified.
    //
    // The stateful section: the flow collection with `initialValue = DEFAULT_ALLOW_RENDERER_DIRECT`
    // (a screen that painted the switch on for one frame would be telling the user something false
    // about their own security posture) and the write onto an application-lifetime scope. Both are
    // driven by `RendererDirectSectionTest` against a real DataStore.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.castpicker.RendererDirectSection"),
      requiresInstrumentedData = true,
    ),
  ),
  // MEASURED at this commit, from `app/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml`
  // after a full `:app:connectedDebugAndroidTest` (61 tests, green) on `muplay37`:
  //
  //   bundle app  LINE  136/144 = 0.9444
  //
  // Plan 4 Task 9 left this entry saying the floor would hold "if `:app` was at about 0.895 before
  // Task 9, and if it fails, the fix is Plan 4 Task 10's audiobook journeys, not a lower number
  // here." It did fail -- **124/138 = 0.8986**, one line short -- and the journeys are what fixed
  // it. `BookshelfRoute` and `BookRoute` measured 0/2 each because nothing in `:app` had ever
  // navigated to a book.
  //
  // AND THE FALSIFICATION IS THE PART WORTH READING, because it does not say what it was expected
  // to. Withholding **both** audiobook journeys and re-running the other 56 tests measures
  // **130/144 = 0.9028** -- still green, by 0.0028. The bundle floor is therefore no longer what
  // gates "something navigates to a book": the same task that added those journeys also added six
  // covered lines to `NitrosonicApp` (the `LaunchedEffect` that corrects which player is on top), and
  // those six alone lift the ratio over the minimum. A floor that passes whether or not the thing
  // it exists for is tested is the assertion-that-cannot-fail this repository keeps deleting, so
  // the second floor below is what actually holds the line, and this one stays at the project
  // minimum measuring the module as a whole.
  //
  // Re-measure BOTH numbers when this module grows again, and re-run the withholding -- a recorded
  // falsification is a measurement with a timestamp, not a property.
  ":app" to listOf(
    // Three of this module's decisions that need no activity: 14/14, 10/10 and 6/6 on the JVM tier,
    // 2026-12-22.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.ImagesOnly",
        "io.github.helios57.nitrosonic.ui.navigation.BackStackKt",
        "io.github.helios57.nitrosonic.ui.navigation.PlayerOnStackKt",
      ),
    ),
    CoverageFloor(counter = "LINE", minimum = BigDecimal("0.90"), requiresInstrumentedData = true),
    // **The predicate that decides which screen the app opens on, and that once bricked it.**
    //
    // `StartDestinationViewModel$2` is the `init` block's `viewModelScope.launch` body -- the
    // three-condition test `hasCredentials() && roles.isNotEmpty() && roles.none { UNASSIGNED }`.
    // The middle condition is the fix: `none {}` is vacuously true over an empty list, so a first
    // run whose library fetch failed *after* the credentials were stored read as "configured,
    // nothing untagged", opened the library screen, and left no route back to setup. The app was
    // unusable until reinstalled, from losing the server for one minute. See the class's own note.
    //
    // **10/10 BRANCH from the JVM alone**, measured 2026-09-05 with every `.ec` withheld -- the
    // `SetupProgress` seam exists precisely so this decision does not need an emulator, and this
    // floor is what makes that design pay. No `requiresInstrumentedData`.
    //
    // **The `.2` is not a typo, and the `$` form is a trap.** JaCoCo matches a rule's `includes`
    // against the class's *qualified* name, in which both the package separator and the nested-
    // class separator are dots -- so this class is `io.github.helios57.nitrosonic.ui.StartDestinationViewModel.2` to
    // a floor, never `...ViewModel$2`. Proved here rather than read: a probe floor naming
    // `io.github.helios57.nitrosonic.database.CastSettings\$allowRendererDirect\$1` at minimum 1.00 matched nothing
    // and passed, while the identical floor written `...CastSettings.allowRendererDirect.1` failed
    // with `branches covered ratio is 0.14`. Every other floor in this table that reaches a nested
    // class does it with a `*`, which is why this has not bitten before.
    //
    // What makes it worth a paragraph is how the two ways of getting it wrong differ. `"...$1"`
    // in a Kotlin string is a **template**, so it does not compile and you find out at once.
    // `"...$2"` is a digit, which Kotlin leaves literal -- so it compiles, runs, gates nothing,
    // and reports success. This floor shipped that way for one run, and `warnVacuousFloors` is
    // what caught it: a floor that enforces nothing is indistinguishable from one that has lost
    // what it used to enforce, which is exactly why that warning exists.
    //
    // Exact name, not `StartDestinationViewModel*`: the sibling `.1` is the `@Inject`
    // constructor's anonymous `SetupProgress` -- the real `CredentialStore`/`LibraryRepository`
    // adapter -- which reads 0/2 BRANCH on the JVM because it needs Hilt and a Keystore. It is
    // gated on LINE by the rule below instead. Wildcarding here would have made this floor
    // device-dependent for no gain, which is the trap `:feature:library` records at its own
    // `LibraryViewModel` rule.
    //
    // Falsified 2026-09-05, measured rather than predicted: withhold `credentials stored but no
    // library ever synced opens setup rather than an empty library` -- the test for the brick --
    // and this reads **8/10 = 0.8000**, which fires.
    //
    // **And the other half, which is the more useful record.** Withholding `a library still
    // untagged opens setup` instead leaves this at **10/10 -- the floor does not move**, because
    // the two neighbouring cases already drive both sides of every branch it touches. So this
    // floor does not hold that test in place; only the behaviour it asserts does. Same shape as
    // `:feature:library`'s `LibraryNoticeKt` rule, and worth saying rather than leaving somebody
    // to withhold a test, see green, and conclude the floor is too low.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.ui.StartDestinationViewModel.2"),
    ),
    // The same view model's two device-only halves, on LINE: the outer class (**11/11**, of which
    // the JVM reaches 8 -- the three it cannot are the `@Inject` secondary constructor's own body)
    // and `$1`, the anonymous `SetupProgress` that adapter wraps (**4/4**, and **0/4** from the
    // JVM). Together they are the assertion that the *production* wiring of this seam is exercised
    // and not merely the fake one, which is the standing risk with any seam of this shape.
    //
    // `requiresInstrumentedData`, measured: with every module's `.ec` withheld these read
    // **8/11 = 0.7273** and **0/4 = 0.0000**, both below this floor. That is the direction that
    // matters for a rule of this kind -- it fires the moment the journeys stop constructing this
    // view model through Hilt -- and it is measured rather than predicted.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.ui.StartDestinationViewModel",
        "io.github.helios57.nitrosonic.ui.StartDestinationViewModel.1",
      ),
      requiresInstrumentedData = true,
    ),
    // **The gate on the audiobook half of the application being reachable at all.**
    //
    // Two `NavKey`s, four lines between them, and every one of them is executed by *constructing
    // the key* -- which only happens when something pushes it onto the back stack. So this floor
    // reads "a test navigates to the shelf, and from the shelf into a book", and it is the
    // narrowest true statement of that available to a coverage counter.
    //
    // MEASURED, both directions, on the same tree:
    //   with `AudiobookResumeJourneyTest` + `AudiobookChapterJourneyTest`:  BookshelfRoute 2/2,
    //     BookRoute 2/2 -- green.
    //   with both classes withheld from the run:                            0/2 and 0/2 -- red,
    //     naming both classes.
    //
    // `BookRoute.Companion` is deliberately NOT in this list. It holds the generated `serializer()`
    // and is reached only when `rememberNavBackStack` saves or restores the stack, which no journey
    // here does; including it would be a floor no test could clear. `BookPlayerRoute` is not here
    // either, and does not need to be -- the mini player's own visibility check names it on every
    // composition, so it measures 2/2 with or without any of this.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.ui.navigation.BookshelfRoute",
        "io.github.helios57.nitrosonic.ui.navigation.BookRoute",
      ),
      requiresInstrumentedData = true,
    ),
  ),
  // `:core:cast` (Plan 6 Task 1, raised by its security review). A pure-JVM module with no Compose
  // and no Android, so BOTH floors here are BRANCH and both are enforceable in Tier 1 --
  // `requiresInstrumentedData` appears nowhere in this entry, deliberately. The include list grows
  // one task at a time and is completed in Task 11.
  //
  // MEASURED, per class, from `core/cast/build/reports/jacoco/test/jacocoTestReport.xml` at this
  // commit -- per class and not as a module blend, because a BRANCH floor over a class with no
  // BRANCH counters enforces nothing at any minimum (JaCoCo's NaN path; see `warnVacuousFloors`
  // below) and a blended number hides which of these is which:
  //
  //   HttpHeaders       BRANCH  10/10  = 1.0000    HttpWire         BRANCH 138/138 = 1.0000
  //   CastHttpClient    BRANCH  28/28  = 1.0000    CastHttpResponse BRANCH   8/8   = 1.0000
  //   LocalNetworkOnly  BRANCH  31/32  = 0.9688    LocalAddress     BRANCH   4/4   = 1.0000
  //
  // LocalNetworkOnly's one missing branch is unreachable rather than untested: `isLocal`'s `when`
  // has an `else -> false` arm that no `InetAddress` can select, because `Inet4Address` and
  // `Inet6Address` are the only two subclasses the platform has.
  //
  // RIDE-ALONGS, carrying zero BRANCH counters and therefore unable to move any ratio (a
  // CLASS-element rule over a zero-counter class yields NaN, and JaCoCo reports no violation for
  // NaN): `HttpHeaders$Companion` and `CastHttpClient$Companion` via the `*` patterns, and the
  // four declaration-only types `HttpRequestHead`, `HttpResponseHead`, `MalformedHttpException`
  // and `NonLocalAddressException`. They are listed only so `warnUngatedClasses` has nothing to
  // say about them on every run. The floor is not thereby vacuous, and the arithmetic is worth
  // stating exactly because the previous version of this comment got it wrong in both halves: the
  // first floor carries 216 BRANCH counters, ALL 216 of them from the five real classes above (the
  // ride-alongs carry none at all, which is why they cannot move a ratio), and 215 of the 216 are
  // covered. The one that is not is `LocalNetworkOnly`'s unreachable `else`.
  // MEASURED 2026-10-11, `:core:binaural:jacocoTestReport`: LINE 460/469 = 0.981, BRANCH 185/225 =
  // 0.822. Pure JVM: everything that decides what a profile sounds like -- the timeline, the
  // synthesiser, the noise, validation and the profile file -- is held here, on the fast tier.
  // Falsified 2026-10-11: with `ProfileLibraryTest` withheld, LINE 0.80 and BRANCH 0.68 -- both red.
  ":core:binaural" to listOf(
    CoverageFloor(counter = "LINE", minimum = BigDecimal("0.95")),
    CoverageFloor(counter = "BRANCH", minimum = BigDecimal("0.78")),
  ),
  ":feature:binaural" to listOf(
    // MEASURED 2026-10-11 on the JVM tier: every one of these classes at LINE 1.00. The text the
    // screens and the notification show, the editor's draft (where a Swiss comma becomes a decimal
    // point) and both view models, over a real `ProfileLibrary` on a temporary file. Falsified
    // 2026-10-11: with `WavesViewModelsTest` withheld, both view models read 0.00 and go red.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.95"),
      includes = listOf(
        "io.github.helios57.nitrosonic.waves.WavesTextKt",
        "io.github.helios57.nitrosonic.waves.ProfileDraft",
        "io.github.helios57.nitrosonic.waves.SegmentDraft",
        "io.github.helios57.nitrosonic.waves.WavesViewModel",
        "io.github.helios57.nitrosonic.waves.WaveEditorViewModel",
      ),
    ),
    // MEASURED 2026-10-11 from `WavesJourneyTest` on `muplay37`: `BinauralPlayer` 18/20, its
    // `Session` thread 61/66, `BinauralService` 44/46. The real `AudioTrack` and foreground service;
    // only `:app` can drive them, because the service is a Hilt entry point.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.85"),
      includes = listOf(
        "io.github.helios57.nitrosonic.waves.BinauralPlayer",
        "io.github.helios57.nitrosonic.waves.BinauralPlayer.Session",
        "io.github.helios57.nitrosonic.waves.BinauralService",
      ),
      requiresInstrumentedData = true,
    ),
  ),
  ":core:cast" to listOf(
    // Four holders without a branch of their own, on the JVM tier, 2026-12-22.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.proxy.PublishedArtwork",
        "io.github.helios57.nitrosonic.cast.proxy.UpstreamBody",
        "io.github.helios57.nitrosonic.cast.route.ProxiedArtwork",
        "io.github.helios57.nitrosonic.cast.session.CastRepeat",
      ),
    ),
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.http.HttpHeaders",
        "io.github.helios57.nitrosonic.cast.http.HttpHeaders*",
        "io.github.helios57.nitrosonic.cast.http.HttpWire",
        "io.github.helios57.nitrosonic.cast.http.CastHttpClient",
        "io.github.helios57.nitrosonic.cast.http.CastHttpClient*",
        "io.github.helios57.nitrosonic.cast.http.CastHttpResponse",
        "io.github.helios57.nitrosonic.cast.http.HttpRequestHead",
        "io.github.helios57.nitrosonic.cast.http.HttpResponseHead",
        "io.github.helios57.nitrosonic.cast.http.MalformedHttpException",
        "io.github.helios57.nitrosonic.cast.net.LocalNetworkOnly",
        "io.github.helios57.nitrosonic.cast.net.NonLocalAddressException",
      ),
    ),
    // `LocalAddress` was gated on LINE rather than BRANCH, and the comment here said its two
    // remaining branches -- the kernel answering the route probe with the wildcard, and the kernel
    // refusing the probe outright -- could not be forced from a hermetic JVM test. That premise
    // was measured FALSE on JDK 21: `DatagramSocket.connect` and `getLocalAddress` are both
    // overridable, so a hand-written subclass (no mock framework; `verifyNoMockFrameworks` stays
    // green) forces every arm with no network at all. `towards` now takes the socket factory as a
    // defaulted parameter, `LocalAddressTest` drives all four branches, and the floor is BRANCH
    // 4/4 like every other class in this module.
    //
    // The seam closed a second hole, which is the one that made it worth doing rather than merely
    // possible: the only assertion that could tell `towards` from `{ getLoopbackAddress() }` sat
    // behind an `assumeTrue` on the host having a non-loopback interface, so on a loopback-only
    // container both of this class's guards degraded to nothing at once and this floor stayed
    // green on a LINE measurement that a constant would also have satisfied.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.cast.net.LocalAddress"),
    ),
    // `CredentialQuery` -- the other half of the local-network rule, and until 2026-09-05 the only
    // class in this module's `net` package that no floor reached. `LocalNetworkOnly` (above) answers
    // "may this host be spoken to in the clear"; this one answers "may this string be handed to a
    // peer at all", and what it is looking for is the Subsonic `u`/`t`/`s` triple -- a non-expiring
    // password equivalent. `CastSource` consults it on every URL and every artwork URI that goes to
    // a renderer, so a branch of it that stops being exercised is a leak nobody is measuring.
    //
    // Measured 1.0000 (BRANCH 10/10, LINE 15/15) from a plain `:core:cast:test` -- no emulator, no
    // container. Falsified twice on that tree, and the first number is the one that matters,
    // because five test files reach this class and only one of them is about it:
    //
    //   whole `CredentialQueryTest` withheld (8 tests)  -> BRANCH 7/10 = 0.70, LINE 12/15 = 0.80
    //   only its two ampersand-escaping tests withheld  -> BRANCH 8/10 = 0.80, LINE 12/15 = 0.80
    //
    // So the incidental coverage from `CastCredentialLeakTest`, `PublishedRedactionTest`,
    // `CastItemsTest` and `LiveNavidromeProxyTest` holds it at 0.70 by itself, and this floor is
    // what notices if the deliberate tests go. The second row is the sharper one: deleting the two
    // tests that drive `unescapeAmpersands` -- the pass that finds a credential inside a
    // twice-XML-escaped SOAP envelope, which is the artifact that actually reaches a speaker --
    // fires it on a two-line deletion.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.cast.net.CredentialQuery"),
    ),
    // Plan 6 Task 2, `io.github.helios57.nitrosonic.cast.discovery`. Every class below with an author-written branch
    // measures **1.0000** today, and each number is from
    // `core/cast/build/reports/jacoco/test/jacocoTestReport.xml` after a plain `:core:cast:test`
    // -- no emulator anywhere, which is the whole point of this module being pure JVM:
    //
    //   `SsdpSearch`            36/36 -- the M-SEARCH renderer's `MX` branch and every one of
    //                           `parseResponse`'s eight rejections. Two of those eight arrived in
    //                           this task's fix round (the review's HIGH 2): `LOCATION`'s host
    //                           must be an IP **literal**, so no resolver is ever on the read
    //                           loop's path, and must equal the address the datagram came from.
    //                           Was 28/28; the eight new counters are `isIpLiteral`'s two regex
    //                           alternatives and the two guards that consult it. The
    //                           `UnknownHostException` arm of `InetAddress.getByName` is still
    //                           reachable, and still by the same hermetic example -- a link-local
    //                           IPv6 literal with a scope id the host does not have, which is a
    //                           literal, so it passes the new guard and reaches `getByName` and
    //                           fails there in single-digit milliseconds with no query.
    //   `DeviceDescription`     58/58 -- `URLBase` present/absent/unparseable, every `orEmpty()`
    //                           arm on a device that names no type, no UDN and no serviceList,
    //                           both `URI.resolve` failures, the DOCTYPE refusal in both cases,
    //                           and (fix round, MEDIUM 2) the `deviceList` depth bound refusing
    //                           and permitting. Was 47/58 when first measured, then 56/56.
    //   `CastDevice*`           26/26 on the `Companion` (both `isSonos` signals independently,
    //                           the no-AVTransport refusal, the empty-friendlyName fallback, and
    //                           the fix round's refusal of a device with no `<UDN>` at all);
    //                           `CastDevice`, `CastDeviceKt` and the record types below carry no
    //                           branches and ride along. Was 22/22.
    //   `DescriptionFetcher`    10/10 -- 200 against 404, a non-local URL, an `https` URL and a
    //                           URL with no host, each of which must be `null` rather than an
    //                           exception escaping a whole discovery pass.
    //   `RendererDirectory`     34/36 -- deduplication, the three fallback layers, the UDN check
    //                           that stops a recycled DHCP lease being mistaken for a speaker,
    //                           and the local-network guard on the unicast search. Was 23/30.
    //                           The two missing are arms of its suspending bodies.
    //
    // `SsdpResponse`, `DiscoveryResult`, `UpnpDevice`, `UpnpService` and
    // `MalformedDescriptionException` ride along at zero branches each, the same way `:core:model`
    // and `:feature:setup` carry theirs -- included so `warnUngatedClasses` stays quiet, gating
    // nothing (a CLASS rule over a zero-counter class yields NaN, which JaCoCo reports as no
    // violation). The floor is not vacuous regardless: 160 of its BRANCH counters come from the
    // five classes above.
    //
    // Falsified by withholding tests, never by raising a minimum above a measured 1.0000 (JaCoCo
    // validates the minimum is inside 0.0..1.0 before it reads a ratio, so that can only ever
    // throw). One withheld test is not enough here, and the two intermediate measurements are
    // recorded because they are the interesting part: withholding `SsdpSearchTest`'s `a reply
    // whose location names a host rather than an address is discarded without resolving it` alone
    // leaves `SsdpSearch` at **34/36 = 0.9444** and this floor still passes; adding `a reply that
    // announces an address it did not come from is discarded` leaves it at **33/36 = 0.9167**,
    // still passing. What does fire it is those two together with `a reply whose location is not
    // a local address is discarded` -- **32/36 = 0.88** -- *"Rule violated for class
    // io.github.helios57.nitrosonic.cast.discovery.SsdpSearch: branches covered ratio is 0.88, but expected minimum
    // is 0.90"*.
    //
    // `DatagramSsdpTransport` is **not** here, and that is the brief's own ruling rather than a
    // convenience: its branches are socket timeouts and network-interface enumeration, so a floor
    // over it would be a number nothing in CI could move. It is gated on LINE below instead.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.discovery.SsdpSearch",
        "io.github.helios57.nitrosonic.cast.discovery.SsdpResponse",
        "io.github.helios57.nitrosonic.cast.discovery.DeviceDescription",
        "io.github.helios57.nitrosonic.cast.discovery.MalformedDescriptionException",
        "io.github.helios57.nitrosonic.cast.discovery.UpnpDevice",
        "io.github.helios57.nitrosonic.cast.discovery.UpnpService",
        "io.github.helios57.nitrosonic.cast.discovery.CastDevice*",
        "io.github.helios57.nitrosonic.cast.discovery.DescriptionFetcher",
        "io.github.helios57.nitrosonic.cast.discovery.RendererDirectory",
        "io.github.helios57.nitrosonic.cast.discovery.DiscoveryResult",
      ),
    ),
    // The transport, and the coroutine artefacts of the two suspend classes, on LINE.
    //
    // `DatagramSsdpTransport` measures 3/3, its `Companion` 4/4 and its `search$2` body 25/25
    // LINE -- every line runs, against a real `DatagramSocket` and a real responder on loopback.
    // Its BRANCH (6/8 on the companion, 11/14 in the read loop) is the interface filter
    // (`isUp && !isLoopback && supportsMulticast`, whose arms depend on the host's own hardware)
    // and the socket-timeout poll, and lowering a floor to fit those is what this table refuses to
    // do -- so LINE gates what can honestly be gated, exactly as it does for `LocalAddress` above.
    //
    // The read loop's third missing arm arrived in this task's fix round and is worth naming,
    // because it is a *deliberately* unreachable one rather than a hardware-dependent one: the
    // `LocalNetworkOnly.isLocal(packet.address)` guard added there is redundant by construction
    // (`SsdpSearch.parseResponse` already requires the announced `LOCATION` to be an IP literal
    // equal to that same address), so nothing can make it change an outcome and no probe exists
    // for it. Its *line* is covered, which is what this rule gates; see the guard's own comment in
    // `SsdpTransport.kt` for why a provably redundant check is kept at all.
    //
    // `RendererDirectory*` catches `describe$xml$1` (1/1 LINE; its BRANCH is 3/4, the missing one
    // being the coroutine `label` check whose other arm is unreachable by construction) and four
    // suspend continuations carrying no counters at all. `SsdpTransport`, the interface, has no
    // counters either and is here so nothing in this package is left unmatched.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.discovery.DatagramSsdpTransport*",
        "io.github.helios57.nitrosonic.cast.discovery.RendererDirectory*",
        "io.github.helios57.nitrosonic.cast.discovery.SsdpTransport",
      ),
    ),
    // Plan 6 Task 3, `io.github.helios57.nitrosonic.cast.soap`. Measured from
    // `core/cast/build/reports/jacoco/test/jacocoTestReport.xml` after a plain `:core:cast:test`,
    // no emulator anywhere. Every class named here carries BRANCH counters -- checked first,
    // because a CLASS rule over a class with none is a `0/0` COVEREDRATIO, which is `NaN`, which
    // JaCoCo reports as no violation at every minimum:
    //
    //   `SoapEnvelope`   34/34 -- `render`'s three validations, `parseResponse`'s "no Body", "no
    //                    response element" and "a response for a different action" arms (all
    //                    three now answering `null` rather than an empty map -- Task 3's fix
    //                    round, the review's MEDIUM: "the device answered nothing" and "the device
    //                    answered no out arguments" are different facts, and `SoapClient.invoke`
    //                    turns only the first into a `SoapTransportException`),
    //                    `parseFault`'s four (not a fault / no `UPnPError` detail / an
    //                    `errorCode` that is not a number / no `errorCode` at all), the DOCTYPE
    //                    refusal, the unparseable-XML arm, and (Task 2's fix round) `descendant`'s
    //                    depth bound refusing and permitting -- the same StackOverflowError this
    //                    module's `DeviceDescription.parseDevice` carried, in the walker
    //                    `SoapClient.invoke` reaches on **every** response, outside its
    //                    `try`/`catch`. Was 32/32. `render`'s escaping of argument values (the
    //                    same fix round, the review's HIGH 1) adds no branch: it is a call.
    //   `SoapNames`      20/20 -- each of the four `require`s refusing and accepting, the two
    //                    control-URL arms, and `quoteSafely`'s printable/non-printable split.
    //   `UpnpTime`       16/16 -- `parseClock`'s empty, `NOT_IMPLEMENTED` and no-match arms and
    //                    all four fraction lengths; `formatClock`/`formatDuration`'s clamps.
    //   `UpnpError`       2/2  -- `describe`'s known and unknown code.
    //   `UpnpErrorException` 2/2 -- the message's fallback to `UpnpError.describe` when the device
    //                    sent a code but no description.
    //
    // `UpnpFault`, `SoapArgument`, `SoapTransportException` and `MalformedSoapRequestException`
    // ride along at zero branches each, the same way this module's discovery record types do --
    // included so `warnUngatedClasses` stays quiet, gating nothing. The floor is not vacuous
    // regardless: 72 of its BRANCH counters come from the five classes above.
    //
    // Falsified rather than assumed, and RE-MEASURED in Task 3's fix round -- which is the part
    // worth reading, because the previously recorded falsification had gone stale and would have
    // been believed. It said that withholding `SoapEnvelopeTest`'s `a fault this client cannot
    // read a code out of is still a fault`, `a body that is not xml at all, or has no Body
    // element, ...` and `a fault carrying a DOCTYPE is refused rather than parsed` together drops
    // `SoapEnvelope` to 27/32 = 0.84 and fires this floor. Withholding exactly those three today
    // leaves it at **32/34 = 0.9412 and this floor GREEN**: the fix round gave three of those arms
    // second drivers (`SoapClientTest`'s `a 200 with no response element is a transport failure`
    // reaches the "no Body" arm, and `FakeRendererStrictnessTest`'s `a body carrying a DOCTYPE is
    // refused rather than parsed` reaches `declaresDoctype`, which the fake now shares rather than
    // copies). Withholding those three **plus** `a doctype hidden behind a five kilobyte comment
    // is still seen by the guard`, `a response for a different action is not accepted as this one`
    // and the fake's own DOCTYPE test drops it to **30/34 = 0.8824** and this floor fails --
    // *"Rule violated for class io.github.helios57.nitrosonic.cast.soap.SoapEnvelope: branches covered ratio is 0.88,
    // but expected minimum is 0.90"*.
    //
    // The other recorded near-miss still stands: withholding `UpnpTimeTest`'s `NOT_IMPLEMENTED and
    // the other unusable values are null, not zero` leaves `UpnpTime` at **15/16 = 0.9375** and
    // this floor still passes, the `NOT_IMPLEMENTED` arm being also driven by
    // `FakeRendererStrictnessTest`'s seek-target rejection.
    //
    // The measurement is 1.0000 and the floor is 0.90 on purpose -- raising a minimum above a
    // measured 1.0000 is not a way to watch a gate fire, because JaCoCo validates the minimum is
    // within 0.0..1.0 before it ever reads a ratio.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.soap.SoapEnvelope",
        "io.github.helios57.nitrosonic.cast.soap.SoapNames",
        "io.github.helios57.nitrosonic.cast.soap.SoapArgument",
        "io.github.helios57.nitrosonic.cast.soap.UpnpError",
        "io.github.helios57.nitrosonic.cast.soap.UpnpErrorException",
        "io.github.helios57.nitrosonic.cast.soap.UpnpFault",
        "io.github.helios57.nitrosonic.cast.soap.SoapTransportException",
        "io.github.helios57.nitrosonic.cast.soap.MalformedSoapRequestException",
        "io.github.helios57.nitrosonic.cast.soap.UpnpTime",
      ),
    ),
    // The two soap classes a BRANCH rule would measure nothing on, on LINE instead -- and which
    // one goes where is a measurement, not a preference:
    //
    //   `XmlText`         **no BRANCH counter at all**. `escape` and `unescape` are five chained
    //                     `replace` calls each, with no conditional anywhere in them, so a BRANCH
    //                     rule over this class would be the silent `NaN` pass described above --
    //                     over the one class in this package whose ordering defect this task
    //                     exists to prevent. LINE 12/12.
    //   `SoapClient*`     `SoapClient` itself is LINE 3/3 with no branches; the real body is the
    //                     `invoke$2` continuation, LINE 19/19 and BRANCH **7/8** -- the missing
    //                     arm being the coroutine `label` check whose other arm is unreachable by
    //                     construction, exactly as recorded for `RendererDirectory$describe$xml$1`
    //                     above. Lowering a BRANCH floor to fit that is what this table refuses to
    //                     do, so LINE gates what can honestly be gated. Was LINE 18/18 and BRANCH
    //                     5/6; Task 3's fix round added the elvis that turns an unreadable 200
    //                     into a `SoapTransportException`, which is one line and two branches.
    //
    // Falsified, and RE-MEASURED in that fix round because the note here had gone stale in the way
    // it predicted itself: it said withholding `XmlTextTest`'s two `unescape` tests drops `XmlText`
    // to LINE 6/12 = 0.50, and added *"Task 4's DIDL round trip will be the second caller"*. Task 4
    // landed. Withholding those two alone now leaves `XmlText` at **12/12 = 1.0000 and this floor
    // GREEN**. What fires it is those two together with `DidlLiteTest`'s two decoding tests --
    // `didl survives being embedded in a soap envelope and read back out` and `the metadata
    // argument carries the document escaped exactly once` -- which drops `XmlText` to
    // **6/12 = 0.50**: *"Rule violated for class io.github.helios57.nitrosonic.cast.soap.XmlText: lines covered ratio
    // is 0.50, but expected minimum is 0.90"*.
    //
    // The `SoapClient*` half of this floor is the honest weak one, and the measurement is recorded
    // rather than hidden: withholding all four of `SoapClientTest`'s failure-path tests (`a
    // renderer that has gone away`, `a refused action throws with the device's own error code`, `a
    // status this client cannot read`, `a 200 with no response element is a transport failure`)
    // leaves `invoke$2` at LINE **18/19 = 0.9474** -- still green -- while its BRANCH falls to
    // 5/8 = 0.6250. That is what a LINE floor over a class whose every line has several callers
    // buys, and it is why the four mutation probes on `SoapClient` in `ci/mutation-probes.sh`, not
    // this floor, are what actually holds that class.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.soap.XmlText",
        "io.github.helios57.nitrosonic.cast.soap.SoapClient*",
      ),
    ),
    // Plan 6 Task 4, `io.github.helios57.nitrosonic.cast.didl`. Measured from
    // `core/cast/build/reports/jacoco/test/jacocoTestReport.xml` after a plain `:core:cast:test`,
    // no emulator anywhere. Which class goes on which rule is a measurement and not a preference,
    // because a CLASS-element rule over a class carrying no counter of that kind is a `0/0`
    // COVEREDRATIO, which is `NaN`, which JaCoCo reports as no violation at every minimum:
    //
    //   `MimeAgreement`          BRANCH 48/48 -- the missing `<res>`, the DOCTYPE refusal and the
    //                            unparseable document; a `protocolInfo` with too few fields and
    //                            one with an empty MIME field; a URL with no extension, one whose
    //                            extension this client does not serve, one `URI` will not parse
    //                            and an opaque `mailto:`; an absent and a blank `Content-Type`;
    //                            and the disagreement check itself, at one distinct value and at
    //                            more than one.
    //   `DidlLite`               BRANCH 6/6 -- each of the three optional fields present and
    //                            absent. All six are author-written; there is no codegen here.
    //   `ServedMedia$Companion`  BRANCH 8/8 -- `of`'s `Mp3` and `Raw` arms, the `RAW_TYPES` hit
    //                            and miss, the null suffix, and `forExtension`'s hit and miss.
    //
    // `ServedMedia` itself is on the LINE rule below rather than here, for exactly the reason
    // `XmlText` is: it carries **no BRANCH counter at all**. `protocolInfo` and `fileName` are
    // string building with no conditional anywhere in them, so a BRANCH rule over this class would
    // be the silent `NaN` pass -- over the type this whole task exists to make single-valued.
    // LINE 16/16.
    //
    // Falsified per class, and the first attempt is recorded because it FAILED to fire, which is
    // the interesting half:
    //
    //   * withholding `DidlLiteTest`'s `an absent optional field is omitted rather than rendered
    //     empty` **alone leaves `DidlLite` at 6/6 = 1.0000 and this floor green**. The three
    //     optional fields' absent arms are also driven by `MimeAgreementTest`'s
    //     `every format this client serves agrees with itself on all three legs`, which renders an
    //     item with all three null. Withholding that sweep as well drops `DidlLite` to
    //     **3/6 = 0.50** and the rule fires -- *"Rule violated for class
    //     io.github.helios57.nitrosonic.cast.didl.DidlLite: branches covered ratio is 0.50, but expected minimum is
    //     0.90"*. One withheld test is not always enough, and a near-miss is worth recording
    //     rather than re-deriving.
    //   * `MimeAgreement`: withholding `a document with no res element, or an unreadable one, is
    //     reported` alone drops it to **43/48 = 0.8958** and the rule fires. Note how thin that
    //     is -- five branches of forty-eight is the whole margin -- which is the honest state of a
    //     class this size at a 0.90 floor, not a reason to raise the minimum.
    //   * `ServedMedia$Companion`: withholding `ServedMediaTest`'s `a transcode is served as mp3,
    //     whatever the source file was` together with `opus never reaches a renderer, by
    //     construction` leaves `of`'s `is StreamFormat.Mp3 ->` arm unexecuted, at
    //     **7/8 = 0.8750**, and the rule fires naming `ServedMedia.Companion`. That arm is the one
    //     the whole task turns on: it is what stops an Opus source being announced as `audio/ogg`
    //     while MP3 bytes are served.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.didl.DidlLite",
        "io.github.helios57.nitrosonic.cast.didl.MimeAgreement",
        "io.github.helios57.nitrosonic.cast.didl.ServedMedia*Companion",
      ),
    ),
    // The one class in this package with real code and no branches, and the two declaration-only
    // types beside it -- LINE, the same shape and the same argument as `XmlText` above.
    //
    //   `ServedMedia`                 LINE 16/16. `protocolInfo`, `fileName`, and the data class.
    //   `CastItem`                    LINE 10/10, declaration only (JaCoCo's Kotlin filters remove
    //                                 a data class's generated members, so what is left is the
    //                                 constructor and the `copy` the tests use).
    //   `MimeDisagreementException`   LINE 1/1, declaration only.
    //
    // `MimeDisagreementException` is NOT a ride-along here, unlike the zero-counter passengers on
    // the rules above: its one line is the exception's construction, reached only when a refusal
    // actually happens. Falsified as such -- withholding `MimeAgreementTest`'s `require refuses a
    // disagreement as an IOException naming every leg` **alone** takes it to **0/1 = 0.0000** and
    // this floor fires: *"Rule violated for class io.github.helios57.nitrosonic.cast.didl.MimeDisagreementException:
    // lines covered ratio is 0.00, but expected minimum is 0.90"*. So the one class in this
    // package that exists to say no is gated on whether anything ever makes it say no.
    //
    // `ServedMedia` itself takes considerably more to move, and the number is recorded so nobody
    // repeats the search: its two behavioural lines are `protocolInfo` and `fileName`, and both
    // have several callers, so withholding `ServedMediaTest`'s three `protocolInfo`/`opus` tests,
    // `MimeAgreementTest`'s three tests that mint a URL through `fileName`, and the seven
    // `DidlLiteTest` tests that render -- thirteen in all -- is what leaves it at
    // **14/16 = 0.8750** and fires the rule. That is the shape of a value with many readers: no
    // single test is load-bearing for it, which is the reason it is worth gating at all.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.didl.ServedMedia",
        "io.github.helios57.nitrosonic.cast.didl.CastItem",
        "io.github.helios57.nitrosonic.cast.didl.MimeDisagreementException",
      ),
    ),
    // Plan 6 Task 6, `io.github.helios57.nitrosonic.cast.proxy`. Measured from
    // `core/cast/build/reports/jacoco/test/jacocoTestReport.xml` after a plain `:core:cast:test`,
    // no emulator and no Navidrome container anywhere -- `LiveNavidromeProxyTest` is `@Tag("live")`
    // and contributes nothing to this measurement, which is deliberate: a floor that needed a
    // container would be a floor the Tier 1 job cannot enforce.
    //
    // Per class and not as a module blend, and which class goes on which rule is a MEASUREMENT:
    // a CLASS-element rule over a class carrying no counter of the rule's kind is a `0/0`
    // COVEREDRATIO, which is `NaN`, which JaCoCo reports as no violation at any minimum.
    //
    //   `RangeHeader`                BRANCH 48/48 -- absent/ignored/bounded/suffix on the way in,
    //                                each of the seven unparseable spellings, both overflow ends,
    //                                and on the way out the clamp, the suffix clamp, the `>=`
    //                                boundary from both sides, `bytes=-0`, and the empty entity.
    //   `MediaProxyServer`           BRANCH 46/46 -- the eleven-row range table, `HEAD` against
    //                                `GET`, 404/405/400/416/502/503, the truncated relay's
    //                                early exit, and the accept loop's refusal arm.
    //   `ProxyRetry`                 BRANCH  8/8  -- not-a-429, out of attempts, the header
    //                                honoured, the header absent, and both clamps.
    //   `OkHttpProxyUpstream`        BRANCH 27/28 -- a length present and absent, a 429 retried
    //                                and a 429 given up on, with and without `Retry-After`.
    //   `UpstreamThrottledException` BRANCH  2/2  -- the message with a delay and without one.
    //
    // 132 BRANCH counters across the five, 131 covered. The floor is 0.90 and not the measured
    // ratio for this table's usual reason: JaCoCo validates a minimum is inside 0.0..1.0 before it
    // reads a ratio, so a floor at the measurement can only ever be falsified by withholding tests
    // -- which is how these were falsified. Every number below was read off a run; the near-misses
    // are the interesting part, and the second one is the most interesting thing in this entry. They
    // were read when `MediaProxyServer` had 34 branches and `OkHttpProxyUpstream` 8; both have grown
    // since, so take the lesson and not the numbers:
    //
    //   * `RangeHeader`: withholding `everything unparseable is Ignored...` **alone leaves it at
    //     46/48 = 0.9583 and this floor green**. Adding `a number too large to hold is ignored...`
    //     and `a range against an empty entity is unsatisfiable` reaches **41/48 = 0.8542** and the
    //     rule fires -- *"Rule violated for class io.github.helios57.nitrosonic.cast.proxy.RangeHeader: branches
    //     covered ratio is 0.85, but expected minimum is 0.90"*.
    //   * `MediaProxyServer`: withholding `the eleven range cases...` -- the ENTIRE range table --
    //     leaves it at **34/34 = 1.0000**, unchanged. Not a surprise on reflection and worth
    //     stating anyway, because it is this plan's own thesis about this class of defect: the
    //     table's value is in what it asserts (the exact status, `Content-Range` and *bytes* of
    //     eleven requests), and a proxy that ignored `Range` entirely would execute every one of
    //     these branches. Coverage cannot see that; the mutation probes can, and do. It takes
    //     **thirteen** withheld tests -- the table plus every 4xx/5xx and both HEAD tests -- to
    //     reach **28/34 = 0.8235** and fire the rule.
    //   * `OkHttpProxyUpstream`: withholding `an origin that never stops refusing gives up...`
    //     together with `an origin that refuses without saying how long...` leaves it at
    //     **5/8 = 0.6250** and the rule fires.
    //
    // NOT here, and named so the omission is a decision rather than an oversight: `ProxyRegistry`
    // and `ByteRange` carry **no BRANCH counter at all** (`resolve`'s `firstOrNull` predicate and
    // `length`'s arithmetic compile to no conditional JaCoCo attributes to these classes), so a
    // BRANCH rule over either would be the silent `NaN` pass -- over the class that decides which
    // requests this server will answer. They are on the LINE rule below instead, exactly as
    // `XmlText` and `ServedMedia` are.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.proxy.RangeHeader",
        "io.github.helios57.nitrosonic.cast.proxy.MediaProxyServer",
        "io.github.helios57.nitrosonic.cast.proxy.ProxyRetry",
        "io.github.helios57.nitrosonic.cast.proxy.OkHttpProxyUpstream",
        "io.github.helios57.nitrosonic.cast.proxy.UpstreamThrottledException",
      ),
    ),
    // The classes in this package with real code and no branches, on LINE:
    //
    //   `ProxyRegistry`                LINE 14/14 -- publish, resolve, revoke, revokeAll.
    //   `PublishedMedia`               LINE  5/5, `ProxyRequest` LINE 1/1, `ByteRange` LINE 2/2,
    //                                  `RangeRequest$Bounded`/`$Suffix` and
    //                                  `RangeResolution$Partial` LINE 1/1 each -- the data classes
    //                                  JaCoCo's Kotlin filters have already stripped the generated
    //                                  members from, so what is left is the constructor and, for
    //                                  `ByteRange`, `length`.
    //   `OkHttpProxyUpstream$open$1`   LINE 4/4 -- the stream wrapper whose `close` closes the
    //                                  OkHttp response as well, which is what returns the
    //                                  connection to the pool. Its own class because it is an
    //                                  object expression, and gated because a `close` override
    //                                  nothing ever calls is a leaked connection per track.
    //
    // Falsified, and this one needed a third test as well: withholding `ProxyRegistryTest`'s `a
    // revoked token resolves to nothing...` and `revokeAll empties the registry` leaves
    // `ProxyRegistry` at **13/14 = 0.9286** and this rule green, because `MediaProxyServerTest`'s
    // `an unknown token is 404 and a revoked one stops working` still calls `revoke`. Withholding
    // that one too reaches **11/14 = 0.7857** -- *"Rule violated for class
    // io.github.helios57.nitrosonic.cast.proxy.ProxyRegistry: lines covered ratio is 0.78, but expected minimum is
    // 0.90"*.
    //
    // The remaining classes in this package carry **no counter of either kind** -- `RangeRequest`
    // and `RangeResolution` (interfaces), their four `data object` members, `ProxyUpstream`
    // (an interface) and both `Companion`s (`const val`s only). They are deliberately absent from
    // both rules rather than listed as ride-alongs: `warnUngatedClasses` skips a class with zero
    // BRANCH and zero LINE counters by construction, so listing them would add names that gate
    // nothing and silence nothing.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.proxy.ProxyRegistry",
        "io.github.helios57.nitrosonic.cast.proxy.PublishedMedia",
        "io.github.helios57.nitrosonic.cast.proxy.ProxyRequest",
        "io.github.helios57.nitrosonic.cast.proxy.ByteRange",
        "io.github.helios57.nitrosonic.cast.proxy.RangeRequest*Bounded",
        "io.github.helios57.nitrosonic.cast.proxy.RangeRequest*Suffix",
        "io.github.helios57.nitrosonic.cast.proxy.RangeResolution*Partial",
        "io.github.helios57.nitrosonic.cast.proxy.OkHttpProxyUpstream*open*1",
      ),
    ),
    // Plan 6 Task 5, `io.github.helios57.nitrosonic.cast.control`. Measured from
    // `core/cast/build/reports/jacoco/test/jacocoTestReport.xml` after a plain `:core:cast:test`,
    // no emulator and no Navidrome container anywhere.
    //
    // Per class, and which class goes on which of the two rules is a MEASUREMENT and not a
    // preference, for this table's usual reason: a CLASS-element rule over a class carrying no
    // counter of the rule's kind is a `0/0` COVEREDRATIO, which is `NaN`, which JaCoCo reports as
    // no violation at any minimum.
    //
    //   `TransportState$Companion`        BRANCH   9/9  -- every arm of `fromWire`, including the
    //                                     two that collapse onto `PAUSED` and the `else` that must
    //                                     stay `UNKNOWN` rather than becoming `STOPPED`.
    //   `TransportInfo$Companion`         BRANCH   2/2  -- `CurrentTransportStatus` absent and
    //                                     present. Absent is NOT an error, and that is the arm.
    //   `PositionInfo`                    BRANCH   6/6  -- `followedCoordinator` over a null URI, a
    //                                     non-`x-rincon:` one and an `x-rincon:` one, and
    //                                     `isFollowingAnotherSpeaker` both ways.
    //   `PositionInfo$Companion`          BRANCH   6/6  -- `fromWire`'s blank/absent/present
    //                                     `TrackURI`, and `UpnpTime.parseClock`'s two null sources.
    //   `RendererCapabilities`            BRANCH   4/4  -- `preferredSeekMode`'s three answers.
    //   `RendererCapabilities$Companion`  BRANCH   4/4  -- `fromScpd`'s no-match arm, its
    //                                     empty-`allowedValueList` arm, and both.
    //   `UpnpRenderer`                    BRANCH 29/30 = 0.9667 -- the whole control surface.
    //
    // `UpnpRenderer`'s ONE missing branch is named rather than rounded away: `volume()`'s
    // `["CurrentVolume"]?.toIntOrNull()` never sees a `GetVolume` response that omits
    // `CurrentVolume` altogether, because `FakeRenderer` always sends the value and carries no knob
    // to make it stop. The arm is real (a renderer may implement the action and not the variable)
    // and it is the honest state of this class at this floor, not a reason to lower the minimum.
    // What holds the field that *is* read is `control/volume-reads-the-mute-argument` in
    // `ci/mutation-probes.sh`, which a coverage number could never see.
    //
    // FALSIFIED per class by withholding tests and RUNNING the result -- never by raising a minimum
    // above a measured 1.0000, which JaCoCo cannot even evaluate (it validates the minimum is
    // inside 0.0..1.0 before it reads a ratio, so that can only ever throw). Every number below was
    // read off `jacocoJvmCoverageVerification`'s own output on a withheld run, and every one of
    // these seven fires with the tests named and nothing else withheld:
    //
    //   * `TransportState$Companion`: withhold `TransportStateTest`'s `an unrecognised or missing
    //     value is UNKNOWN and not STOPPED` -> **7/9 = 0.7778**, *"branches covered ratio is 0.77,
    //     but expected minimum is 0.90"*. So the arm that keeps a value this enum has not seen out
    //     of `STOPPED` -- the one that would silently skip a track per unrecognised state -- is
    //     load-bearing for this floor on its own.
    //   * `TransportInfo$Companion`: withhold `an absent transport status is not an error, and
    //     every spelling of the error one is` -> **1/2 = 0.5000**.
    //   * `PositionInfo`: withhold `a follower is recognised by its scheme and nothing else is`
    //     -> **5/6 = 0.8333**.
    //   * `PositionInfo$Companion`: withhold `position info reads three fields from three
    //     arguments, and a blank track uri is no uri` -> **5/6 = 0.8333**. The two are independent:
    //     each withheld alone fires its own class and leaves the other at 1.0000, which is what a
    //     floor split across a type and its companion is supposed to look like.
    //   * `RendererCapabilities$Companion`: withhold `an unreadable scpd falls back to the
    //     conservative default rather than throwing` -> **3/4 = 0.7500**.
    //   * `RendererCapabilities`: withhold the four seek-mode tests (`a device offering neither
    //     time mode reports that it cannot seek`, `abs time is used when rel time is not offered`,
    //     `a device that cannot seek by time reports so...`, `a device that only accepts ABS_TIME
    //     is seeked with ABS_TIME`) -> **1/4 = 0.2500**.
    //   * `UpnpRenderer`: withhold `a device with no RenderingControl reports no volume instead of
    //     throwing` -> **26/30 = 0.8667**. One test, four branches: it is the only thing that
    //     drives the `?: return` on `renderingControlUrl` in all three of `volume`, `setVolume` and
    //     `setMuted`, and the margin here is four branches of thirty. That is the honest state of a
    //     class this size at a 0.90 floor, not a reason to raise the minimum.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.control.TransportState*Companion",
        "io.github.helios57.nitrosonic.cast.control.TransportInfo*Companion",
        "io.github.helios57.nitrosonic.cast.control.PositionInfo",
        "io.github.helios57.nitrosonic.cast.control.PositionInfo*Companion",
        "io.github.helios57.nitrosonic.cast.control.RendererCapabilities",
        "io.github.helios57.nitrosonic.cast.control.RendererCapabilities*Companion",
        "io.github.helios57.nitrosonic.cast.control.UpnpRenderer",
      ),
    ),
    // The classes in this package with lines and no branches, on LINE -- the same shape and the
    // same argument as `XmlText`, `ServedMedia` and `MimeDisagreementException` above:
    //
    //   `RendererFollowsAnotherException`  LINE 2/2. **Not a ride-along**: its two lines are the
    //                                      exception's construction and its message, reached only
    //                                      when a refusal actually happens. So the one class in
    //                                      this package that exists to say no is gated on whether
    //                                      anything ever makes it say no.
    //   `UpnpRenderer$loadCapabilities$2`  LINE 4/4. The `withContext(Dispatchers.IO)` body, whose
    //                                      BRANCH is 5/6 -- the missing arm being the coroutine
    //                                      `label` check whose other arm is unreachable by
    //                                      construction, exactly as recorded for
    //                                      `SoapClient$invoke$2` and `RendererDirectory$describe$xml$1`
    //                                      above. Lowering a BRANCH floor to fit that is what this
    //                                      table refuses to do, so LINE gates what can honestly be
    //                                      gated. Both of its own arms -- a device with no SCPD URL
    //                                      at all, and one whose SCPD cannot be fetched -- have
    //                                      their own tests.
    //   `TransportState`, `TransportInfo`  LINE 1/1 each, declaration only (JaCoCo's Kotlin filters
    //                                      remove a data class's generated members and an enum's
    //                                      `values`/`valueOf`, so what is left is the constructor).
    //
    // The eleven other `UpnpRenderer$*$1` suspend continuations carry **no counter of either kind**
    // and are deliberately absent from both rules rather than listed as ride-alongs:
    // `warnUngatedClasses` skips a class with zero BRANCH and zero LINE counters by construction,
    // so listing them would add names that gate nothing and silence nothing.
    //
    // Falsified: withholding `UpnpRendererTest`'s `a sonos following another speaker is detected
    // and named` **alone** takes `RendererFollowsAnotherException` to **0/2 = 0.0000** and this
    // floor fires -- *"Rule violated for class
    // io.github.helios57.nitrosonic.cast.control.RendererFollowsAnotherException: lines covered ratio is 0.00, but
    // expected minimum is 0.90"*. So the one class in this package that exists to say no is gated
    // on whether anything ever makes it say no.
    //
    // `loadCapabilities$2`'s half of this rule was ALSO falsified, and the attempt FAILED -- which
    // is recorded rather than quietly re-tried, because a floor whose falsification nobody ran is
    // a floor nobody knows the strength of. Withholding `a device that declares no scpd url at all
    // is castable on the conservative default` -- the only test that drives that body's
    // `?: return@withContext DEFAULT` -- leaves it at **LINE 4/4 = 1.0000 and this rule GREEN**,
    // while its BRANCH moves 5/6 -> 4/6. The `return@withContext` shares its line with the
    // assignment above it, so no LINE counter can move for it. Read this entry for what it is: a
    // ride-along that keeps `warnUngatedClasses` quiet and asserts only that *something* still
    // calls `capabilities()`. What actually holds that body is the BRANCH rule over `UpnpRenderer`
    // and the `control/*` mutation probes.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.control.RendererFollowsAnotherException",
        "io.github.helios57.nitrosonic.cast.control.TransportState",
        "io.github.helios57.nitrosonic.cast.control.TransportInfo",
        "io.github.helios57.nitrosonic.cast.control.UpnpRenderer*loadCapabilities*2",
      ),
    ),
    // Plan 6 Task 7, `io.github.helios57.nitrosonic.cast.route`. Measured from
    // `core/cast/build/reports/jacoco/test/jacocoTestReport.xml` after a plain `:core:cast:test`,
    // no emulator and no Navidrome container anywhere.
    //
    // Per class, and which class goes on which of the two rules is a MEASUREMENT: a CLASS-element
    // rule over a class carrying no counter of the rule's kind is a `0/0` COVEREDRATIO, which is
    // `NaN`, which JaCoCo reports as no violation at any minimum.
    //
    //   `SubnetMatch`          BRANCH 14/14 -- the family-size mismatch, a prefix of zero, a
    //                          prefix longer than the address (exact equality, and the one arm
    //                          `/32` does not reach because 32 is not GREATER than 32), the
    //                          whole-byte loop failing and completing, and the partial-byte mask
    //                          agreeing and disagreeing.
    //   `CastRouter`           BRANCH 18/18 -- `candidate`'s three refusals and its success;
    //                          `confirm`'s not-a-`Proxied` arm, its fast-path arm, the proof
    //                          succeeding and failing, and `allowRendererDirect` both ways.
    //   `CastRouter$Companion` BRANCH  2/2  -- `urlHost`'s IPv6 and IPv4 arms. Small, and it is
    //                          the difference between a URL a renderer can fetch and
    //                          `http://fd00:0:0:0:0:0:0:1:PORT/...`, whose `URI.getHost()` is
    //                          measurably **null**.
    //
    // FALSIFIED per class by withholding tests and RUNNING the result -- never by raising a
    // minimum above a measured 1.0000, which JaCoCo cannot even evaluate (it validates the minimum
    // is inside 0.0..1.0 before it reads a ratio, so that can only ever throw). Every number below
    // was read off `jacocoJvmCoverageVerification`'s own output on a withheld run, and the
    // near-misses are recorded because two of them are the interesting part:
    //
    //   * `SubnetMatch`: withholding `SubnetMatchTest`'s `a prefix that is not a whole number of
    //     bytes is handled` **alone leaves it at 13/14 = 0.9286 and this floor GREEN** -- the
    //     partial-byte mask's disagreeing arm has a second driver in `the prefix length is used,
    //     and changing only it changes the answer`, whose `/23` case is a partial byte too.
    //     Withholding both reaches **11/14 = 0.7857** and the rule fires: *"Rule violated for
    //     class io.github.helios57.nitrosonic.cast.route.SubnetMatch: branches covered ratio is 0.78, but expected
    //     minimum is 0.90"*.
    //   * `CastRouter`: the search for a firing set took three attempts and both failures are
    //     recorded rather than re-derived. Withholding `a renderer that cannot reach the phone
    //     falls back to renderer-direct when that is allowed` **alone leaves it at 18/18 =
    //     1.0000** -- the `allowRendererDirect = true` arm has three other drivers. Withholding
    //     that plus `confirming a route revokes the proxy token when it falls back` and `a
    //     renderer-direct url states no format on its path, and a strict renderer refuses it`
    //     reaches **17/18 = 0.9444 and is STILL GREEN**. Adding the fourth, `confirm returns a
    //     route it did not mint unchanged, and does not wait for one`, reaches **16/18 = 0.8889**
    //     and the rule fires at 0.88. (Withholding the six tests that produce an `Unroutable`
    //     instead takes it to 12/18 = 0.6667, which also fires.)
    //   * `CastRouter$Companion`: withholding `an ipv6 phone address is bracketed and unscoped, so
    //     the url a renderer is handed parses` -- the only test that reaches `urlHost`'s IPv6 arm
    //     -- gives **1/2 = 0.5000** and the rule fires naming `CastRouter.Companion`. One test,
    //     one branch, and it is the difference between a URL a renderer can fetch and one whose
    //     `URI.getHost()` is null.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.route.SubnetMatch",
        "io.github.helios57.nitrosonic.cast.route.CastRouter",
        "io.github.helios57.nitrosonic.cast.route.CastRouter*Companion",
      ),
    ),
    // The three route members and the reason enum, on LINE -- the same shape and the same argument
    // as `XmlText`, `ServedMedia` and `RendererFollowsAnotherException` above: a `data class` body
    // JaCoCo's Kotlin filters have already stripped the generated members from carries no BRANCH
    // counter at all, so a BRANCH rule over one is the silent `NaN` pass.
    //
    //   `CastRoute$Proxied`         LINE 5/5. Four properties and the constructor.
    //   `CastRoute$RendererDirect`  LINE 1/1 -- **not a ride-along**. Its one line is the
    //                               construction of the fallback, reached only when a renderer
    //                               really failed to fetch AND the user has turned the setting on.
    //   `CastRoute$Unroutable`      LINE 1/1 -- likewise, and this is the outcome the spec does
    //                               not have. Gating it means gating the fact that something in
    //                               this repository still makes a cast fail out loud.
    //   `UnroutableReason`          LINE 2/2 -- and NOT a ride-along either, which was measured
    //                               rather than assumed. JaCoCo's Kotlin filters remove an enum's
    //                               `values`/`valueOf`, so what is left is the two constants'
    //                               initialiser, and nothing loads this class until something
    //                               actually decides a cast cannot happen. Withholding the six
    //                               tests that produce an `Unroutable` takes it to 0/2.
    //
    // `CastRoute` itself -- the sealed interface -- carries **no counter of either kind** and is
    // deliberately absent from both rules rather than listed as a ride-along, exactly as the proxy
    // package's `RangeRequest`/`ProxyUpstream` are: `warnUngatedClasses` skips a zero-counter
    // class by construction, so listing it would add a name that gates nothing and silences
    // nothing.
    //
    // FALSIFIED per class, and the one that could NOT be falsified is named rather than left
    // looking like the others:
    //
    //   * `CastRoute$RendererDirect`: withholding the FOUR tests that produce one -- `a renderer
    //     that cannot reach the phone falls back to renderer-direct when that is allowed`,
    //     `confirming a route revokes the proxy token when it falls back`, `a renderer-direct url
    //     states no format on its path, and a strict renderer refuses it`, and `confirm returns a
    //     route it did not mint unchanged, and does not wait for one` (which constructs one
    //     directly) -- gives **0/1 = 0.0000**: *"Rule violated for class
    //     io.github.helios57.nitrosonic.cast.route.CastRoute.RendererDirect: lines covered ratio is 0.00, but
    //     expected minimum is 0.90"*. Three of the four is not enough; the fourth was found by
    //     running it, not by reading the file.
    //   * `CastRoute$Unroutable` **and** `UnroutableReason`: withholding the six tests that
    //     produce an `Unroutable` (`a renderer that cannot reach the phone is Unroutable when
    //     direct is not allowed`, `a renderer with no route from this phone is Unroutable before
    //     anything is published`, `a control url with no host and one that cannot be resolved are
    //     both unroutable, and say which`, `the proof waits for this renderer's own token and not
    //     for any request at all`, `the fast path is not taken when the renderer is on another
    //     subnet`, `confirm returns a route it did not mint unchanged, and does not wait for one`)
    //     takes **both** to 0.0000 and the rule fires twice. So `UnroutableReason` is NOT the
    //     inert ride-along it looks like: its lines are the enum's initialiser, and nothing loads
    //     the class until something actually decides a cast cannot happen.
    //   * `CastRoute$Proxied` is the honest ride-along, and the measurement is recorded rather
    //     than hidden: every scenario above left it at **5/5**, because every candidate this suite
    //     mints is one. It asserts only that something still produces a proxied route. What holds
    //     the *contents* of that route is the BRANCH rule above and the `route/*` mutation probes.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.route.CastRoute*Proxied",
        "io.github.helios57.nitrosonic.cast.route.CastRoute*RendererDirect",
        "io.github.helios57.nitrosonic.cast.route.CastRoute*Unroutable",
        "io.github.helios57.nitrosonic.cast.route.UnroutableReason",
      ),
    ),
    // ---- Plan 6 Task 8: the session over the renderer, and the renderer that disappears --------
    //
    // MEASURED, per class, from `core/cast/build/reports/jacoco/test/jacocoTestReport.xml` after a
    // plain `--no-build-cache :core:cast:test :core:cast:jacocoTestReport`, at this commit:
    //
    //   CastSession            BRANCH 264/281 = 0.9395   LINE 445/447 = 0.9955
    //   CastPlayback           BRANCH   4/4   = 1.0000   LINE  31/31  = 1.0000
    //   CastItems              BRANCH   6/6   = 1.0000   LINE  11/11  = 1.0000
    //   CastSession$seekTo$2$1             BRANCH 8/8    CastSession$setPlayWhenReady$2$1 BRANCH 9/10
    //
    // What `CastSession` misses falls into three kinds, and only the last one is about a test:
    //
    //   * Arms no source reaches. `load`'s `is CastRoute.RendererDirect`: `CastRouter.candidate`
    //     never mints a direct route, but a `when` over a sealed type owes the arm. `proveRoute`'s
    //     last `is`, whose false side is the compiler's. `reportFailure`'s `else`: `SoapClient.invoke`
    //     wraps even a `NonLocalAddressException`, so every `IOException` that arrives is a named
    //     one. It is kept because deleting it would move the branch and not remove it: the exception
    //     would escape into the poll's coroutine and stop it with nothing reported.
    //   * The state machines of its suspending calls -- an arm for "did not suspend", one for a label
    //     that cannot occur. Most of them.
    //   * `if (leaving) return` between two requests, which is a session being left in the
    //     milliseconds between them. One such place is driven on purpose (`a session that is left
    //     while its route is unproved ...`); the others are the same line.
    //
    // FALSIFIED by withholding tests rather than by raising the minimum, and the margins are the
    // point -- see the comment on the LINE floor below for the numbers, which were measured for
    // both floors in one pass.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.session.CastSession",
        "io.github.helios57.nitrosonic.cast.session.CastPlayback",
        "io.github.helios57.nitrosonic.cast.session.CastItems",
        // The two command lambdas that carry author-written branches. Named through `*` because a
        // literal `$` in a pattern never matches (this table's own doc, gotcha 3).
        "io.github.helios57.nitrosonic.cast.session.CastSession*seekTo*",
        "io.github.helios57.nitrosonic.cast.session.CastSession*setPlayWhenReady*",
      ),
    ),
    // The rest of `io.github.helios57.nitrosonic.cast.session`, on LINE -- and the two exclusions from the BRANCH floor
    // above are the reason this rule exists rather than one wider include list.
    //
    // `CastSession$startPolling$1` measures BRANCH **9/13 = 0.6923** and `CastSession$proveRoute$-
    // confirmed$1` measures **1/2**, and neither number is about a test. They are the `switch(label)`
    // state machines Kotlin compiles a suspending lambda into: `startPolling`'s body has three
    // suspension points (`delay`, `Mutex.lock`, `poll`) and a resume path that takes only some of
    // them leaves arms JaCoCo counts and no source can select. Putting them under the BRANCH floor
    // would have meant lowering it to accommodate the compiler, which is the thing this table is
    // not for. Their LINE coverage is 5/5 and 1/1, and the *decisions* inside them -- the poll
    // interval, the released check, the three arms of `confirm`'s answer -- are gated on
    // `CastSession` itself, where they are written.
    //
    // MEASURED: CastSession LINE 445/447 = 0.9955, CastSource 13/13, CastSession$startPolling$1
    // 5/5, and eleven declaration-only ride-alongs at 1/1 or 4/4 (`CastFailure`, `CastFailureKind`,
    // `CastPlaybackState`, `CastPlayback$Companion`, `CastSession$LoadedItem`, the four
    // `CastSessionState` members that carry a line, and the four command lambdas that are one line
    // each). `CastSession$Companion`, `CastSessionState`, `CastSessionState$Idle`,
    // `CastSource$Companion` and the seven zero-line continuation classes carry no counters at all
    // and ride along only so `warnUngatedClasses` has nothing to say.
    //
    // `CastSource`'s 13 lines are not plumbing: 12 of them are the field mapping and the thirteenth
    // is the `toString` override that keeps a Navidrome stream URL -- which carries the user's
    // Subsonic credentials -- out of anything that prints a queue. `a source does not print its
    // credential-bearing upstream url` is what holds it.
    //
    // FALSIFICATION, measured by withholding whole test classes and re-running (the numbers, not the
    // conclusions -- and re-run them if you touch this floor rather than copying them forward). Read
    // when `CastSession` had 105 branches and `CastItems` 2:
    //
    //   * withhold `CastPlaybackTest` -> CastPlayback BRANCH **3/4 = 0.7500**, the BRANCH floor
    //     fires. Predicted 0/4 before running it, and that was wrong in the way this project keeps
    //     paying for: `CastSessionTest` is a second caller of `positionAtMs` (three of its cases
    //     ask what the clock reads at a given instant), so the class is NOT solely covered by its
    //     own test. The floor still fires, by one branch -- the duration clamp, which only the pure
    //     test reaches.
    //   * withhold `CastItemsTest` -> CastItems BRANCH **1/2 = 0.5000** (every source the session
    //     suite queues is music, so the audiobook arm has exactly one caller) AND CastSource LINE
    //     **10/13 = 0.7692**. Both floors fire. Predicted 12/13 for `CastSource`; measured 10/13,
    //     because withholding that class takes the `Companion` initialiser and two more of the
    //     `toString` lines with it, not only the one.
    //   * withhold `CastSessionTest` -> CastSession BRANCH 0/105 and LINE 0/229, and **17 further
    //     rules** violated in the same run (every lambda and every `CastSessionState` member). It is
    //     the only execution data those classes have.
    //   * withhold all three -> every class above at 0.0000.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.cast.session.CastSession",
        "io.github.helios57.nitrosonic.cast.session.CastSession*",
        "io.github.helios57.nitrosonic.cast.session.CastSource",
        "io.github.helios57.nitrosonic.cast.session.CastSource*",
        "io.github.helios57.nitrosonic.cast.session.CastItems",
        "io.github.helios57.nitrosonic.cast.session.CastPlayback",
        "io.github.helios57.nitrosonic.cast.session.CastPlayback*",
        "io.github.helios57.nitrosonic.cast.session.CastFailure",
        "io.github.helios57.nitrosonic.cast.session.CastFailureKind",
      ),
    ),
  ),
  // `:integrations:core`. `IntegrationBaseUrl`'s parse cascade is pure Kotlin over OkHttp's URL
  // parser with no Android dependency at all -- which is why it is a Tier-1-enforceable BRANCH
  // floor and why it lives in this module rather than inside either client. Measured in Plan 7
  // Task 1 Step 8; re-measured in Task 10 once the credential store and the request store are in.
  //
  // Two rules because the module carries two kinds of class, and one measured fact decides which
  // rule each gets: **only three classes here carry a BRANCH counter at all**. JaCoCo's Kotlin
  // filters remove the generated `equals`/`hashCode`/`toString`/`copy` of a `data class` and the
  // whole of a `data object` from the report, and they remove an enum's `values`/`valueOf` -- so
  // `BaseUrlResult`'s five members and `CleartextPolicy`'s two contribute no branches for any rule
  // to gate, and `IntegrationService` contributes none either. Measured:
  //
  //   IntegrationBaseUrl$Companion   BRANCH 16/16   LINE 20/20
  //   IntegrationBaseUrlKt           BRANCH  8/8    LINE 11/11
  //   IntegrationBaseUrl             BRANCH 12/12   LINE  7/7
  //   IntegrationService             BRANCH  n/a    LINE  3/3
  //   BaseUrlResult$Valid            BRANCH  n/a    LINE  1/1
  //   BaseUrlResult$CleartextForbidden BRANCH n/a   LINE  1/1
  //   BaseUrlResult, BaseUrlResult$Blank/$MissingScheme/$Malformed, CleartextPolicy and both of
  //   its members: no BRANCH and no LINE counter at all, so no rule can gate them and
  //   `warnUngatedClasses` skips them.
  //
  // 30/30 BRANCH against the 0.90 target, not written as 1.00: this table's floors are set at the
  // project target and rounded down from the measurement, and a floor at the measured 1.00 would
  // go red on a refactor that changed nothing. Falsified rather than assumed, twice, both recorded
  // in task-1-report.md: withholding `a url equals only itself and another url with the same
  // value` alone drops `IntegrationBaseUrl` to 10/12 = 0.8333 and this floor fails at its real
  // minimum -- **re-measured 2026-09-02, not carried forward**: `isSameOrigin` added six branches
  // when the cross-origin redirect leak was fixed, so the class went 6/6 to 12/12 and the recorded
  // 4/6 = 0.6667 became a number describing a tree that no longer exists. The withholding still
  // fires, which is the only reason this sentence survives rather than being deleted; withholding the three tests that name an `IntegrationService` drops
  // `IntegrationBaseUrlKt` to 0/8 and `IntegrationService` to LINE 0/3, failing one rule each.
  //
  // The LINE rule names `IntegrationService` and `BaseUrlResult*` explicitly rather than widening
  // the BRANCH rule's pattern to `io.github.helios57.nitrosonic.integrations.*`: those two are the classes this task
  // measured and decided about, and a wildcard would also swallow every class Tasks 2-11 add to
  // this module into a rule that cannot fail on them, which is the silent hole
  // `warnUngatedClasses` exists to report. A genuinely new class here should show up as ungated.
  ":integrations:core" to listOf(
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.IntegrationBaseUrl*"),
    ),
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.IntegrationService",
        "io.github.helios57.nitrosonic.integrations.BaseUrlResult*",
      ),
    ),
    // Task 2, and this one is a **security control's** floor, which is why it is a LINE rule in
    // the *fast* tier rather than an instrumented one. `IntegrationCredentials$Lidarr` measures
    // **5/5 LINE and no BRANCH counter at all** -- exactly `SubsonicCredentials`' shape in
    // `:core:model`, and gated for exactly the same reason: its one piece of author-written
    // behaviour is a hand-written `toString()` whose only job is keeping an API key out of logs
    // and crash reports, and a `data class`'s generated `toString()` would print it. A BRANCH rule
    // cannot gate a class with no branches (JaCoCo's NaN pass), so LINE is the only counter that
    // can hold this at all.
    //
    // JVM-measurable, and that is a measurement rather than a hope: `IntegrationCredentialsTest`
    // is a plain JUnit 5 test -- `toString` is string interpolation and `IntegrationBaseUrl.parse`
    // names no Android type -- so this floor is enforced by `jacocoJvmCoverageVerification` on
    // every pull request, not only by the 45-minute tier. `:core:model`'s own note records what
    // happens otherwise: a redaction asserted only from another module's (or another tier's) tests
    // leaves the gate green while the control is silently untested.
    //
    // Falsified by withholding, since the measurement is 1.0000 and JaCoCo rejects a minimum above
    // 1.0 outright: see task-2-report.md for the ratios each withheld test produces.
    // `IntegrationCredentials` (the sealed interface) carries no counters of either kind and rides
    // along so `warnUngatedClasses` has nothing to say about it.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.IntegrationCredentials",
        "io.github.helios57.nitrosonic.integrations.IntegrationCredentials*",
      ),
    ),
    // Task 2. The companion's own `when` over `IntegrationService` -- **2/2 BRANCH, 7/7 LINE** --
    // and, like the rule above it, in the *fast* tier by measurement: `keyAlias` is a `when` over
    // an enum with no Android type anywhere near it, so `IntegrationCredentialsTest` reaches it
    // from a plain JVM run.
    //
    // Its own rule rather than a ride-along, because the per-service alias is the independence
    // property the whole plan rests on: a shared alias makes `clear(LIDARR)` either leave a key
    // that still opens Bindery's blob or destroy it, and neither failure is visible to a test that
    // configures one service. Note what a ratio still cannot see -- a `keyAlias` that returned one
    // constant for both services has the same 2/2 branch coverage -- which is why
    // `ci/mutation-probes.sh` carries `integrations/keyAlias-service` as well.
    //
    // `*Companion`, not `*`: the plain wildcard also matches `save$2`/`clear$2` (1/2 each, the
    // coroutine state machine's own `label` check whose other arm is unreachable by construction),
    // which would make a 0.90 minimum fail on the Kotlin compiler's output.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.IntegrationCredentialStore*Companion"),
    ),
    // Task 2, **RE-MEASURED AT TASK 8**: `IntegrationCredentialStore`'s own author-written
    // branches are now **19/20 = 0.9500**, instrumented only -- DataStore and AndroidKeyStore are
    // both device-only, so there is no JVM tier for this class. (Task 2 recorded 17/18. Task 8's
    // Bindery credential member turned `read`'s `BINDERY -> null` into a real construction and
    // gave `secretOf` a second arm, which is two more branches, both covered.)
    //
    // Eighteen of the twenty are `read`'s five `?: return null` guards (absent base URL, absent
    // sealed secret, absent Keystore key, a blob that will not open, a stored URL the cleartext
    // policy now refuses), the `when` over `service`, and `secretOf`'s `when` over the member.
    // Each was closed by a test that plants the state on disk by hand rather than by one that
    // hopes to reach it: `aPartiallyWrittenServiceReadsAsNotConfigured`,
    // `aCredentialWhoseKeyWasDestroyedOutFromUnderItReadsAsNotConfigured`,
    // `aTamperedCiphertextReadsAsNotConfiguredRatherThanThrowing`,
    // `aStoredCleartextUrlIsDroppedRatherThanUsed`,
    // `aStoredBinderyEntryReadsAsBinderysNotAsLidarrs` and, added at Task 8,
    // `aStoredLidarrEntryStillReadsAsLidarrsNotAsBinderys`.
    //
    // Those last two are the pair worth understanding. Both members have the identical
    // `(IntegrationBaseUrl, String)` shape, so the `when` over `service` compiles fine with its
    // arms SWAPPED -- it would hand a Bindery blob back as a Lidarr credential carrying an
    // admin-equivalent key, and the sealed type and the compiler between them cannot see it. Two
    // tests, one per direction, are what can. This is the two-observations rule applied to a value
    // that happens to be a *type*.
    //
    // The remaining two are Kotlin's unreachable non-null path of
    // `(parse(...) as? Valid)?.url ?: return null`: when the `as?` succeeds, `url` cannot be null.
    // Same shape and same reason as `:feature:library`'s `CoverArtCacheKeyKt` at 0.75 and
    // `:feature:setup`'s `SetupFailureReasonKt` at 0.85 -- an artifact of how the null-safe chain
    // compiles, not an uncovered case -- so **0.90 against a measured 0.9500 is the honest
    // ceiling here**, and raising it to 1.00 would fail the build on the Kotlin compiler.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.IntegrationCredentialStore"),
      requiresInstrumentedData = true,
    ),
    // Task 2, **RE-MEASURED AT TASK 8**: the same class's LINE is **28/28** (was 27/27 -- the
    // Bindery arm of `secretOf` is the twenty-eighth), the companion's 7/7, and the Hilt provider
    // that decides *where* a user's API key is written (`IntegrationsDataModule`, **3/3**).
    //
    // The provider is here rather than left ungated for the reason `:core:database`'s
    // `di.DataModule` is: it is the code that opens the shipped file, `IntegrationCredentialStoreTest`
    // builds its DataStore over a file of its own and never runs a line of it, and "obviously fine,
    // exercised by nothing" is a shape this project has found repeatedly.
    // `IntegrationsDataModuleTest` is what covers it, and its
    // `signingOutOfNavidromeDoesNotForgetAConfiguredIntegration` is the assertion that would fail
    // if this provider ever named `credentials.preferences_pb` -- which `CredentialStore.clear()`
    // empties whole.
    //
    // `IntegrationPreferences`, the `@Qualifier` annotation class, rides along carrying no counters
    // of either kind, exactly as `CastPreferences` does in `:core:database`'s own rule.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.IntegrationCredentialStore",
        "io.github.helios57.nitrosonic.integrations.IntegrationCredentialStore*Companion",
        "io.github.helios57.nitrosonic.integrations.IntegrationPreferences",
        "io.github.helios57.nitrosonic.integrations.di.IntegrationsDataModule",
      ),
      requiresInstrumentedData = true,
    ),
    // Task 2. The Kotlin compiler's own output for this module's first `suspend` bodies and its
    // first `Flow.map`, gated low rather than not at all -- the identical trade `:core:database`
    // already makes for `CredentialStore*`'s family, and made here for the identical reason:
    // excluding them would need a pattern broad enough to also catch author-written nested classes,
    // and leaving them ungated would print `warnUngatedClasses` lines on every run forever, which
    // is how a warning mechanism dies.
    //
    // Measured: `save$2` and `clear$2` 4/4 LINE each (the `dataStore.edit` lambda bodies),
    // `special$$inlined$map$1` 2/3 = 0.6667 and `special$$inlined$map$1$2` 1/2 = 0.5000 (the
    // `configured` Flow's `map`), and `load$1`/`save$1`/`clear$1`/`map$1$1`/`map$1$2$1` with no
    // LINE counter at all (0/0, JaCoCo's isNaN pass, which is not the same thing as excluded).
    // 0.50 is a real number this run produced, not a round one.
    //
    // Their BRANCH is deliberately not gated: `save$2` and `clear$2` measure 1/2, and in both cases
    // the missing branch is the coroutine state machine's own `label` check, whose other arm throws
    // `IllegalStateException("call to 'resume' before 'invoke' with coroutine")` and is unreachable
    // by construction. The two classes with real branches -- the store and its companion -- have
    // their own BRANCH rules above, which is what the `excludes` here keeps true.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.50"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.IntegrationCredentialStore*"),
      excludes = listOf(
        "io.github.helios57.nitrosonic.integrations.IntegrationCredentialStore",
        "io.github.helios57.nitrosonic.integrations.IntegrationCredentialStore*Companion",
      ),
      requiresInstrumentedData = true,
    ),
    // Task 3, the request store. Four rules, and which tier each lands in is a measurement rather
    // than a preference: the status type is pure Kotlin and reachable from the JVM, and everything
    // that touches Room is not reachable without a device at all.
    //
    // The **fast tier**, enforced by `jacocoJvmCoverageVerification` on every pull request:
    // `RequestStatusKt` (the two `when` cascades that decide what goes in the `status` and
    // `status_detail` columns) at **18/18 BRANCH, 14/14 LINE**, and `RequestStatus$Companion`
    // (`fromStored`, the read side of the same two columns) at **16/16 BRANCH, 8/8 LINE**.
    // `RequestStatusTest` is a plain JUnit 5 test -- a `when` over a sealed interface and a
    // `toIntOrNull` name no Android type -- so this is genuinely a Tier 1 floor and not one that
    // only the 45-minute tier can see.
    //
    // `storedName`/`storedDetail` are **extension properties in `RequestStatus.kt`, not members of
    // the interface**, and that is what makes `RequestStatusKt` exist to be gated. As interface
    // members with default getters they compiled to a JVM default method plus a
    // `RequestStatus$DefaultImpls` Java-compat bridge that no Kotlin call site reaches: measured
    // at **LINE 0/4** here, in a class 0.90 fails outright and a 0.00 minimum could never fail --
    // the unfireable floor this project has shipped once and does not intend to ship again. See
    // the KDoc on those two properties.
    //
    // Falsified, not assumed, and the withholding is recorded because a record like this goes
    // stale the moment a second caller appears (see CLAUDE.md's note on exactly that): withholding
    // `every member round-trips to an equal value` **and** `the detail column carries the member's
    // data and nothing else` from `RequestStatusTest` drops `RequestStatusKt` to **8/18 = 0.4444**
    // BRANCH and `RequestStatus$Companion` to **10/16 = 0.6250**, and
    // `jacocoJvmCoverageVerification` fails on both. One of the two alone is not enough --
    // `roundTrip` in the first reads `storedDetail` for every member, which is what the second
    // asserts about.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.RequestStatusKt",
        "io.github.helios57.nitrosonic.integrations.RequestStatus*Companion",
      ),
    ),
    // The same two classes' LINE, plus the three data-carrying members' 1/1 constructors
    // (`RequestStatus$Downloading`, `$Arrived`, `$Failed`) and `MediaRequest$Companion`'s `idFor`
    // (1/1) -- every one of them measured 1.0000 and every one of them reachable from the JVM
    // tier, since `RequestStatusTest` constructs each member at two values and calls `idFor` at
    // three. `RequestStatus` itself and its two `data object` members carry no counter of either
    // kind and ride along, exactly as `IntegrationCredentials` does in the rule above.
    //
    // Falsified by withholding `the request id is derived from the service and the external id`
    // alone: `MediaRequest$Companion` drops to **LINE 0/1 = 0.0000** and this rule fails. (The two
    // withheld tests recorded against the BRANCH rule above also take `RequestStatusKt` to LINE
    // 7/14 = 0.5000 and the companion to 6/8 = 0.7500, so this rule has two independent
    // falsifications rather than one.)
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.RequestStatusKt",
        "io.github.helios57.nitrosonic.integrations.RequestStatus",
        "io.github.helios57.nitrosonic.integrations.RequestStatus*",
        "io.github.helios57.nitrosonic.integrations.MediaRequest*Companion",
      ),
      excludes = listOf("io.github.helios57.nitrosonic.integrations.MediaRequestRepository*"),
    ),
    // `MediaRequestRepository`'s own author-written branches: **11/12**, instrumented only. Real
    // Room and real SQL need a device, and a fake DAO would not prove the two properties this
    // class exists to have -- that the newest-first order comes out of the query rather than out
    // of insertion luck, and that `requests(service)` passes its argument through.
    //
    // The twelfth branch is Kotlin's unreachable null path of `existing?.status ?: ...`: JaCoCo
    // counts four branches on that line and the `existing.status == null` arm cannot happen,
    // because the column is a non-null `String`. Same artifact, same reason, as
    // `IntegrationCredentialStore`'s eighteenth branch four rules up and `CoverArtCacheKeyKt`'s
    // fourth in `:feature:library` -- so **0.90 against a measured 0.9167 is the honest ceiling**
    // and a 1.00 here would fail the build on the Kotlin compiler rather than on this project's
    // code.
    //
    // LINE for the row's storage shapes in the same rule set below rather than here: this class
    // measures 43/43 LINE, and the entity, the database and the model have no branches at all.
    //
    // Falsified by withholding `reRequestingTheSameThingUpdatesTheRowRatherThanDuplicatingIt` and
    // `reRecordingKeepsTheStatusTheRowAlreadyReached` from `MediaRequestRepositoryTest`: those two
    // are the only tests that re-record an existing row, so all three `existing?.x ?: y` arms go
    // uncovered and this class drops to **5/12 = 0.4167**, failing at its real minimum.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.MediaRequestRepository"),
      requiresInstrumentedData = true,
    ),
    // The instrumented LINE side: `MediaRequestRepository` 43/43, `MediaRequest` 10/10 (its
    // constructor and nine property getters, which only a row read back out of SQLite reaches),
    // `db.MediaRequestEntity` 12/12 and `db.IntegrationRequestsDatabase` 1/1. All four measured
    // 1.0000, gated at the project target rather than at the measurement for the reason the
    // `IntegrationBaseUrl` entry above gives: a floor pinned to 1.00 goes red on a refactor that
    // changed nothing.
    //
    // `db.MediaRequestDao` and `IntegrationRequestsDatabase$Companion` carry no counters and ride
    // along. Room's generated `MediaRequestDao_Impl`/`IntegrationRequestsDatabase_Impl` are not in
    // the report at all -- generated code is excluded before it gets here -- which is what keeps
    // this rule's `db.*` wildcard from gating a code generator's output.
    //
    // Falsified, and the **first attempt failed to falsify it**, which is worth recording rather
    // than quietly fixing: withholding the four `setStatus*` tests and `forgetRemovesOnlyTheRowIt
    // Names` left this class at **42/43 = 0.9767 and green**, because
    // `reRecordingKeepsTheStatusTheRowAlreadyReached` is a *second caller* of `setStatus` and kept
    // its body covered -- exactly the stale-falsification-record shape CLAUDE.md describes.
    // Withholding that sixth test as well drops it to **36/43 = 0.8372** and the rule fires. If a
    // seventh caller of `setStatus` ever arrives, this record needs re-measuring.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.MediaRequestRepository",
        "io.github.helios57.nitrosonic.integrations.MediaRequest",
        "io.github.helios57.nitrosonic.integrations.db.*",
      ),
      requiresInstrumentedData = true,
    ),
    // The Kotlin compiler's own output for `requests()`'s two `Flow.map`s, gated low rather than
    // not at all -- the identical trade the `IntegrationCredentialStore*` rule above makes, for
    // the identical reason. Measured: `requests$$inlined$map$1` and `$2` at 2/3 = 0.6667 each, and
    // `$1$2`/`$2$2` at 1/2 = 0.5000 each; `$1$1`, `$2$1`, `$1$2$1`, `$2$2$1` and `record$1` carry
    // no LINE counter at all (JaCoCo's isNaN pass, which is not the same thing as excluded). 0.50
    // is a number this run produced.
    //
    // `excludes` keeps `MediaRequestRepository` itself out, so its real 0.90 rules above stay the
    // ones that gate it.
    //
    // Falsified by withholding the four tests that collect `requests(service)` --
    // `nothingIsStoredBeforeAnythingIsRecorded`, `requestsForOneServiceComeBackNewestFirstToo`,
    // `requestsFilteredByServiceReturnsThatServicesRowsAndOnlyThose` and
    // `aServiceWithNoRowsOfItsOwnReadsAsEmptyEvenWhenTheTableIsNot`: `requests$$inlined$map$2`
    // goes to **0/3** and `$2$2` to **0/2**, and the rule fails on both.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.50"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.MediaRequestRepository*"),
      excludes = listOf("io.github.helios57.nitrosonic.integrations.MediaRequestRepository"),
      requiresInstrumentedData = true,
    ),
  ),
  // `:integrations:lidarr`, Tasks 4 and 5.
  //
  // **`"CLASS"` rules, not the one `"BUNDLE"` rule the plan proposed, and that is a
  // measurement rather than a preference.** (Five at Task 4; a sixth at Task 5, for
  // `LidarrAddTargets`; a seventh at Task 6, for `LidarrAddPayload`. The count is left out of this
  // sentence on purpose -- a written-down total beside a list that grows is the drift this
  // repository has paid for three times.) The plan's
  // placeholder was
  // `CoverageFloor(counter = "BRANCH", minimum = 0.90)` on the argument that this module is plain
  // Kotlin over Retrofit and therefore Tier-1 enforceable like `:core:network`. Measured, the
  // module's BUNDLE BRANCH is **50/52 = 0.9615 with instrumented data and 46/52 = 0.8846
  // without** -- so that entry would have failed `jacocoJvmCoverageVerification` outright, and the
  // only way to make it pass would have been `requiresInstrumentedData = true`, which moves every
  // branch in the client into the 45-minute tier to accommodate one class that needs a device.
  // The `"CLASS"` form puts each class in the tier that can actually see it.
  ":integrations:lidarr" to listOf(
    // 1. The **fast tier's** BRANCH rule: the two classes with author-written branches.
    //
    // **RE-MEASURED AT TASK 6.** Task 4 recorded `LidarrClient` at 42/44 = 0.9545; Task 5's lookup,
    // profile endpoints and root-folder mapper took it to 109/112 = 0.9732; Task 6's add, its
    // `findAddedAlbumId` and the `proven`/`call` split take it to:
    //
    //   `LidarrClient`               118/122 = 0.9672
    //   `LidarrValidationException`    8/8   = 1.0000
    //
    // The four missing `LidarrClient` branches are all Kotlin's unreachable null arms: two on
    // `response.errorBody()?.string().orEmpty()` (Retrofit supplies an error body for every
    // unsuccessful response, and `ResponseBody.string()` is non-null) and two on
    // `(this[name] as? JsonPrimitive)?.content?.toIntOrNull()` in the private `int` helper
    // (`JsonPrimitive.content` is a non-null `String`, so the `?.` after it can never take its null
    // arm -- once per call site, and Task 6 added the second). Same artifact, same reason, as
    // `IntegrationCredentialStore`'s eighteenth branch and `MediaRequestRepository`'s twelfth in
    // `:integrations:core` -- so **0.9672 is the honest ceiling** and a 1.00 here would fail the
    // build on the Kotlin compiler rather than on this project's code.
    //
    // The floor stays at 0.90 rather than rising to meet the new ratio, and that is a decision
    // rather than an oversight: Task 7 adds a queue reader to this same class, so a floor two
    // branches under a ceiling would fire on the first Kotlin-unreachable arm it introduces. 0.90
    // over 122 branches still refuses twelve uncovered ones.
    //
    // `LidarrValidationException`'s own 8/8 doubled at Task 6 with `isAlreadyAdded`'s second arm --
    // the structural `errorCode == "AlbumExistsValidator"` beside the message match.
    //
    // FALSIFIED, and it took two tests to move: withholding `LidarrSubmitTest`'s
    // `either the validator code or the message alone identifies an already-added album` alone
    // leaves this class at **8/8 and green**, because Task 4's
    // `an already-added validation failure is recognised by its message` in `LidarrHandshakeTest`
    // is a second caller through the same arms. Withholding **both** gives **6/8 = 0.7500** and the
    // gate fails with "branches covered ratio is 0.75, but expected minimum is 0.90". The
    // second-caller effect this table has already been bitten by twice, met a third time.
    //
    // And note what even 8/8 does not say: that *both* arms of `isAlreadyAdded` are load-bearing.
    // Only `ci/mutation-probes.sh`'s `integrations/lidarr-alreadyAdded-errorCode` and
    // `-alreadyAdded-message` say that, by removing each alone.
    //
    // Three branches in this rule were closed at Task 4 by tests written *because* the measurement
    // was taken: `ping`'s null-body arm, `isStartingUp`'s absent-`errorMessage` arm and
    // `isAlreadyAdded`'s null-message arm. **Eight more were closed the same way at Task 5** --
    // a nameless root folder, a pathless one, a nameless *metadata* profile (the quality one was
    // already covered and they are separate call sites), a candidate with no title and none with
    // an artist name, a non-string `albumType`/`disambiguation`/`remoteCover`/`releaseDate` (legal:
    // `JsonStringEnumConverter(..., allowIntegerValues = true)`), and a quoted or nested `id`.
    // Every one is a shape a real Lidarr can produce and none had an observation.
    //
    // FALSIFIED AT TASK 5, and **RE-RUN AT TASK 6 rather than copied forward** -- which is the
    // whole point of re-running one: the class grew by ten branches in between, so the recorded
    // number was guaranteed to be stale even though the conclusion survived. Withholding the two
    // `LidarrLookupTest` tests that assert the whole candidate field set -- `every candidate field
    // is read from its own element` and `the real lookup body from a pinned lidarr maps as this
    // client claims` -- dropped this class to 99/112 = 0.8839 at Task 5 and to **108/122 = 0.8852**
    // now; `jacocoJvmCoverageVerification` still fails, with "branches covered ratio is 0.88, but
    // expected minimum is 0.90". Task 5 also measured that withholding only the first of the two
    // leaves it green, so the floor gates the pair rather than either one; that half was not
    // re-run at Task 6 and is Task 5's measurement, not this one's. Transcripts in
    // task-5-report.md and task-6-report.md.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrClient",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrValidationException",
        // RIDE-ALONGS, gating nothing, and here for a measured reason rather than tidiness.
        //
        // `QueueRecordBody` and `AlbumStatisticsBody` are the module's only **nested** @Serializable
        // DTOs, and a nested one's `Companion` measures **0/1 LINE** where a top-level one measures
        // 1/1. That is not a coverage gap: Retrofit resolves the *top-level* type's serializer
        // reflectively, through `Companion.serializer()`, while a nested type is reached from its
        // parent's generated `$$serializer.childSerializers()` as `Child$$serializer.INSTANCE` --
        // which never touches the companion. Measured both ways on the same run:
        // `QueuePageBody.Companion` and `AlbumWithStatisticsBody.Companion` (both top-level) are
        // 1/1; `QueueRecordBody.Companion` and `AlbumStatisticsBody.Companion` (both nested) are
        // 0/1.
        //
        // So no positive LINE floor can hold them -- 0.0 fails every minimum -- and leaving them
        // out of the table entirely would print two `warnUngatedClasses` lines on every run,
        // forever, which is how a warning mechanism dies. They carry **no BRANCH counter at all**,
        // so on this BRANCH rule they take JaCoCo's NaN path (`Limit.check` returns "no violation"
        // when COVEREDRATIO is NaN) and gate nothing at any minimum. Same trade, same mechanism, as
        // the `SetupUiState`/`SetupFailureReason` riders and as `LidarrException` on rule 2.
        //
        // `warnVacuousFloors` stays quiet because this rule's other two classes carry 140 real
        // branches between them, which is the condition that check actually tests.
        "io.github.helios57.nitrosonic.integrations.lidarr.QueueRecordBody*Companion",
        "io.github.helios57.nitrosonic.integrations.lidarr.AlbumStatisticsBody*Companion",
      ),
    ),
    // 2. The **fast tier's** LINE rule, over every author-written class the JVM tier reaches.
    // Measured, all at 1.0000: `LidarrClient` 35/35, its companion 10/10 (the `Json` config and
    // `buildApi`), `LidarrAuthInterceptor` 7/7 -- the class that decides where the API key goes,
    // and the reason this rule is in the *fast* tier rather than an instrumented one -- and
    // `LidarrServer` 7/7, the four `Lidarr*Exception` members at 2/2 or 3/3,
    // `LidarrValidationFailure` 4/4 (1/1 until Task 6 added `errorCode` and spread the declaration
    // over four lines -- and note it read **4/5 = 0.80 and FAILED this floor** while that parameter
    // carried a `= null` no caller omitted; see the class's own comment),
    // `DefaultLidarrSourceFactory` 1/1 and `di.LidarrModule` 1/1.
    //
    // Those last two are here because they were measured at **0/1 each** on the first run: the
    // production factory and its Hilt binding were exercised by nothing at all while every test in
    // the module passed. `LidarrWiringTest` is what covers them now, and this rule is what stops
    // that quietly going away again -- the same argument `:integrations:core` makes for
    // `IntegrationsDataModule`.
    //
    // `LidarrClient*` also matches the coroutine state machines `call$1`/`ping$1`/`status$1`,
    // which carry no LINE counter at all (JaCoCo's isNaN pass, which is not the same thing as
    // excluded), and `status$body$1` at 1/1. `Lidarr*Exception` also matches the sealed interface
    // `LidarrException`, which carries no counters and rides along so `warnUngatedClasses` has
    // nothing to say about it.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrClient*",
        // `LidarrAuthInterceptor` is here so it is *gated*, and this rule is measured at 7/7 --
        // but read the next sentence before trusting it, because it was falsified and the
        // falsification FAILED. Withholding **all seven** of `LidarrAuthTest`'s tests -- every
        // assertion in the repository about where the API key goes -- leaves this class at 7/7
        // and both coverage gates GREEN, because `LidarrHandshakeTest` and `LidarrWiringTest`
        // also send real requests through the same interceptor and its lines run on any request
        // at all. The class has no branches, so no BRANCH rule can gate it either.
        //
        // So this floor cannot see a wrong header name, a constant key, or a key moved onto the
        // query string. `ci/mutation-probes.sh`'s `integrations/lidarr-*` family is what does --
        // three of those four probes leave every ratio in this table exactly where it is. Do not
        // read a green coverage gate as evidence about the key's placement.
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrAuthInterceptor",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrServer",
        "io.github.helios57.nitrosonic.integrations.lidarr.Lidarr*Exception",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrValidationFailure",
        "io.github.helios57.nitrosonic.integrations.lidarr.DefaultLidarrSourceFactory",
        "io.github.helios57.nitrosonic.integrations.lidarr.di.LidarrModule",
        // Task 5's three value types, measured at 1.0000 each: `LidarrAlbumCandidate` 11/11,
        // `LidarrRootFolder` 10/10, `LidarrProfile` 1/1. Kotlin puts a data class's generated
        // `equals`/`hashCode`/`toString` on the declaration line and gives each property its own.
        //
        // **READ THE FALSIFICATION BEFORE TRUSTING WHAT THAT RATIO LOOKS LIKE IT SAYS.** It is
        // tempting to read 11/11 as "every field is read back by some test"; it is not. Measured
        // at Task 5: withholding `every candidate field is read from its own element` leaves
        // `LidarrAlbumCandidate` at **11/11**, and withholding *that and* the real-fixture test
        // still leaves it at **11/11**, because the four remaining candidate tests between them
        // touch every getter. The only withholding that fires it is all twenty of
        // `LidarrLookupTest`'s tests, which gives **0/11**. So this floor says "some test builds
        // one of these and reads it", not "every field is observed" -- the field rule is enforced
        // by `LidarrLookupTest`'s two-values-per-field assertions and by
        // `ci/mutation-probes.sh`'s `integrations/lidarr-*` family, and by nothing here.
        //
        // Worse for `LidarrRootFolder` and `LidarrProfile`, and worth writing down rather than
        // leaving for the next person: withholding **every** lookup test leaves them at 10/10 and
        // 1/1, because `LidarrAddTargetsTest` constructs both by hand. Their only falsification is
        // withholding both test classes at once (0/10 and 0/1, and the gate does then fire). That
        // is the second-caller effect this repository has already been bitten by once.
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrAlbumCandidate",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrRootFolder",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrProfile",
        // Task 5's decision class. 6/6 on the type, 10/10 on the companion that holds `resolve`.
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrAddTargets*",
        // Task 6's payload builder, measured **28/28**, and its outcome type: `Added` 1/1,
        // `Rejected` 1/1. `LidarrAddOutcome` itself and its `AlreadyAdded` object carry no counters
        // at all and ride along so `warnUngatedClasses` has nothing to say about them -- the same
        // NaN pass `LidarrException` uses two entries up.
        //
        // FALSIFIED at Task 6, and the result is worth the sentence: withholding all nineteen of
        // `LidarrAddPayloadTest`'s tests leaves this LINE ratio at **28/28**, because
        // `LidarrSubmitTest` posts a built payload over a real socket and every line of the builder
        // runs on any add at all. Only withholding **both** classes empties it (**0/28**). So this
        // entry says "some test builds a payload", never "the payload is right": that is
        // `LidarrAddPayloadTest`'s two-values-per-field assertions and `ci/mutation-probes.sh`'s
        // `integrations/lidarr-add-*` family, and nothing here.
        //
        // Note what *did* fire on that first withholding, because reading "28/28" as "the gate is
        // green" would be the mistake: rule 7's BRANCH floor went to 0.50 and failed the build.
        // The LINE rule is the one that cannot see it.
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrAddPayload",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrAddOutcome*",
        // Task 7's three, measured 1.0000 each: `LidarrStatusMapper` 16/16, `LidarrQueueItem` 8/8,
        // `LidarrAlbumProgress` 2/2.
        //
        // Read the same warning this rule already carries for `LidarrAlbumCandidate` before
        // reading `LidarrQueueItem`'s 8/8 as "every field is observed": it is not. That claim is
        // enforced by `LidarrQueueTest`'s two-values-per-field `containsExactly` assertions and by
        // `ci/mutation-probes.sh`'s `integrations/lidarr-queue-*` probes, and by nothing here.
        //
        // FALSIFIED, and the interesting half is which withholding does NOT move this rule:
        // withholding all fourteen `LidarrStatusMapperTest` tests leaves `LidarrStatusMapper`'s
        // LINE ratio at **16/16 = 1.0000**, because `LidarrQueueTest` maps real queue records
        // through the same object and every *line* of it runs on any map at all. Only withholding
        // **both** classes empties it: **0/16**, and this rule then fails with "lines covered ratio
        // is 0.00, but expected minimum is 0.90".
        //
        // Note what DID fire on that first withholding, because reading "16/16" as "the gate is
        // green" is the mistake this table has already made once for `LidarrAddPayload`: rule 8's
        // BRANCH floor went to **17/30 = 0.5667** and failed the build. This LINE rule is the one
        // that sees a mapper stop being exercised at all; rule 8 is the one that sees an arm stop
        // being reached.
        //
        // That same withholding also drops `LidarrQueueItem` to 0/8 and `LidarrClient` to 0.80
        // LINE / 0.89 BRANCH only when BOTH test classes go -- with `LidarrQueueTest` alone in
        // place, both stay at 1.0000.
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrStatusMapper",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrQueueItem",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrAlbumProgress",
      ),
    ),
    // **`LidarrSourceProvider`'s two rules were here, and the class is gone.** Plan 8's
    // reachability audit found it injected by nothing in any `src/main`: the shipped path is
    // `RequestsRepository` taking `LidarrSourceFactory` directly, which that class's own header
    // explains it chose so that "configured" and "the client we poll with" come from one read of
    // the store. The provider was the plan's design and the factory is the built one; keeping both
    // meant a class, an eight-test instrumented suite and two coverage floors measuring a path no
    // user could reach. Deleting it took this module's only `src/androidTest` source set with it,
    // which is why `:integrations:lidarr` no longer appears in `e2e.yml`'s emulator script or in
    // `pr.yml`'s androidTest compile list -- and why this module now has no
    // `requiresInstrumentedData` rule at all.
    // 5. The four wire DTOs, gated **low rather than not at all** -- the identical trade
    // `:integrations:core` makes for `IntegrationCredentialStore*`'s coroutine machinery, and made
    // here for the identical reason: leaving them ungated would print `warnUngatedClasses` lines
    // on every run forever, which is how a warning mechanism dies.
    //
    // Measured at Task 4: `ValidationFailureBody` **2/5 = 0.4000**, `SystemStatusBody` 5/8 = 0.6250,
    // `PingBody` and `StartingUpBody` 1/2 = 0.5000 each, and each one's `$$serializer` companion
    // at 1/1. The uncovered lines are a `data class`'s generated `equals`/`hashCode`/`copy`/
    // `componentN`, which nothing calls because these types exist only to be deserialised into.
    // 0.40 was a number that run produced, not a round one chosen to fit.
    //
    // **RE-MEASURED AT TASK 6, and 0.40 is no longer any class's own ratio.** Adding `errorCode`
    // moved `ValidationFailureBody` to **3/6 = 0.5000** -- the third read line is covered, the three
    // generated ones are still not -- so the lowest measured class here is now 0.5000, shared by
    // four of the six. The floor stays at 0.40 rather than rising to meet that, and this sentence
    // is the record of the decision rather than of an oversight: Task 7 adds queue DTOs to this
    // same list, a wider `data class` has proportionally more generated lines nothing calls, and a
    // floor sitting exactly on the current minimum would fire on the first one. What 0.40 still
    // refuses is a DTO that nothing deserialises at all, which measures 0.
    //
    // These carry no BRANCH counter at all, so a BRANCH rule could never gate them (JaCoCo's NaN
    // pass); LINE is the only counter that can hold them to anything.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.40"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.lidarr.PingBody*",
        "io.github.helios57.nitrosonic.integrations.lidarr.SystemStatusBody*",
        "io.github.helios57.nitrosonic.integrations.lidarr.ValidationFailureBody*",
        "io.github.helios57.nitrosonic.integrations.lidarr.StartingUpBody*",
        // Task 5's two, measured on the same run and for the same reason: `RootFolderBody`
        // **9/12 = 0.7500** and `ProfileBody` **1/2 = 0.5000**, each `$$serializer` companion at
        // 1/1. The uncovered lines are the generated `equals`/`hashCode`/`copy`/`componentN`
        // nothing calls, because these types exist only to be deserialised into. Both clear 0.40
        // without it being raised for them -- 0.40 is still the number `ValidationFailureBody`
        // produced, not a number chosen to fit the newcomers.
        "io.github.helios57.nitrosonic.integrations.lidarr.RootFolderBody*",
        "io.github.helios57.nitrosonic.integrations.lidarr.ProfileBody*",
        // Task 7's four, and the reason they clear 0.40 is worth writing down because the first
        // draft did not. Measured with every field the endpoints send declared, `QueuePageBody`
        // read **2/7 = 0.2857** and `AlbumWithStatisticsBody` **1/5 = 0.2000** -- both under this
        // floor -- because a `data class`'s generated `equals`/`hashCode`/`copy`/`componentN` land
        // on lines nothing calls, and a wider class has proportionally more of them.
        //
        // The fix was **not** to lower the floor. It was to declare only the fields this client
        // actually reads, which is this module's own stated rule ("a field this client parses is a
        // field it then owns") arriving at the same answer the measurement did: `QueuePageBody`
        // dropped `page`/`pageSize`/`totalRecords`, `AlbumWithStatisticsBody` dropped `id`, and
        // `QueueRecordBody` dropped the queue `id` this app never correlates on. Re-measured:
        // `QueuePageBody` **2/2 = 1.0000**, `QueueRecordBody` **7/10 = 0.7000**,
        // `AlbumWithStatisticsBody` **1/2 = 0.5000**, `AlbumStatisticsBody` **1/2 = 0.5000**.
        //
        // The two nested types are matched WITHOUT a trailing `*` on purpose: their `Companion`s
        // measure 0/1 and are ride-alongs on rule 1 instead -- see the long note there.
        "io.github.helios57.nitrosonic.integrations.lidarr.QueuePageBody*",
        "io.github.helios57.nitrosonic.integrations.lidarr.QueueRecordBody",
        "io.github.helios57.nitrosonic.integrations.lidarr.AlbumWithStatisticsBody*",
        "io.github.helios57.nitrosonic.integrations.lidarr.AlbumStatisticsBody",
      ),
    ),
    // 6. Task 5's `LidarrAddTargets`, at **1.00 BRANCH** -- the only floor in this module that
    // demands every branch, and the only class that can honestly carry one.
    //
    // Measured `LidarrAddTargets$Companion` **16/16 = 1.0000** with no emulator, no server and no
    // fixture: `resolve` is a pure function over three arguments, so every arm of the cascade --
    // inaccessible, blank path, each profile's greater-than-zero test, each profile's fallback,
    // each fallback's empty-list give-up, each monitor default's blank substitution -- is reachable
    // from a JVM test. This is the argument `StreamRetryPolicy` and `StreamFormat.forSuffix` make
    // in Plan 3, and the reason `LidarrAddTargetsTest` has no HTTP in it at all.
    //
    // 1.00 rather than 0.90 because 0.90 over sixteen branches permits one uncovered arm, and the
    // arms here are *the* thing this class is: the fallback that turns a 400 nobody can act on
    // into a working add, and the give-up that refuses to fabricate a profile id. There is no
    // Kotlin-unreachable arm in the class to make 1.00 dishonest -- `LidarrRootFolder`'s fields are
    // all non-null, so no `?.` appears in `resolve` at all.
    //
    // FALSIFIED, not assumed: withholding
    // `there is no answer when a needed profile is zero and no profile exists to fall back to`
    // drops it to **13/16 = 0.8125** and `jacocoJvmCoverageVerification` fails with
    // "Rule violated for class io.github.helios57.nitrosonic.integrations.lidarr.LidarrAddTargets.Companion:
    // branches covered ratio is 0.81, but expected minimum is 1.00".
    // The `LidarrAddTargets` type itself rides along on rule 2's LINE list at 6/6.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.lidarr.LidarrAddTargets*"),
    ),
    // 7. Task 6's `LidarrAddPayload`, at **1.00 BRANCH** for the same argument as rule 6 and with
    // the same honesty about what 1.00 is worth: `build` is a pure function over three arguments
    // with no I/O, so every arm is reachable from a JVM test and nothing Kotlin generates is
    // unreachable inside it.
    //
    // Measured **4/4 = 1.0000**. All four are the one `(candidate.raw["artist"] as? JsonObject)?.`:
    // the `as?` cast's two arms and the safe call's two. Both null arms are live rather than
    // defensive padding -- `LidarrAddPayload` is public, a caller can hand it a candidate built by
    // hand, and a body with no `artist` object is a 400 (`NotNullValidator` on `Artist`, measured
    // against the live instance).
    //
    // FALSIFIED, not assumed: withholding the two tests that reach those arms --
    // `a candidate whose raw element has no artist object still produces a valid nested artist` and
    // `a raw element whose artist is not an object still produces a valid nested artist` -- drops
    // this to **2/4 = 0.50** and `jacocoJvmCoverageVerification` fails with
    // "Rule violated for class io.github.helios57.nitrosonic.integrations.lidarr.LidarrAddPayload:
    // branches covered ratio is 0.50, but expected minimum is 1.00".
    //
    // Withholding either one **alone** leaves it at 4/4 and green, and the reason is worth writing
    // down rather than leaving as "the floor gates the pair": the two tests are coverage-redundant
    // with each other. An absent `artist` key and an `artist` that is a string both take the same
    // two arms -- the `as?` cast failing, and the safe call then seeing null. They are not
    // redundant as *assertions* (an implementation using `raw["artist"]!!.jsonObject` throws a
    // different exception for each), but no ratio can tell you that, which is this table's
    // recurring lesson.
    //
    // Withholding **every** `LidarrAddPayloadTest` test gives the same 2/4, for the same reason
    // read from the other side: `LidarrSubmitTest` reaches the other two arms on any add at all.
    // Withholding both classes gives 0/4.
    //
    // The LINE side rides on rule 2 at 28/28, where its own comment records that the LINE ratio is
    // NOT falsifiable by withholding this class's tests at all.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.lidarr.LidarrAddPayload"),
    ),
    // 8. Task 7's decision code, at **1.00 BRANCH** -- the third floor in this module that demands
    // every branch, and, like the other two, only because the classes can honestly carry one.
    //
    // Measured with no emulator, no server and no fixture: `LidarrStatusMapper` **30/30** and
    // `LidarrAlbumProgress` **4/4**. Both are pure functions over their arguments -- the
    // statistics-outrank-the-queue short circuit, the no-queue-item short circuit, the blank-message
    // guard, each `?:` fallback, each arm of the state cascade, the zero-size guard, and both halves
    // of `totalTrackCount > 0 && trackFileCount >= totalTrackCount` -- so every arm is reachable
    // from a JVM test. This is the argument `LidarrAddTargets` and Plan 3's `StreamRetryPolicy`
    // make, and it is why `LidarrStatusMapperTest` has no HTTP in it at all.
    //
    // 1.00 rather than 0.90 because 0.90 over 34 branches permits three uncovered arms, and the
    // arms here are *the* thing these classes are: whether a user is told their download failed
    // while it is running, and whether an album with no tracks reads as fully downloaded. There is
    // no Kotlin-unreachable arm in either class to make 1.00 dishonest -- unlike `LidarrClient`,
    // whose four permanently-missing branches are the reason **its** floor is 0.90 and must stay
    // there.
    //
    // FALSIFIED, in four withholdings, and **every ratio below is measured -- the four this author
    // predicted before running them were all wrong, three of them badly.** That is the whole reason
    // this project re-runs falsifications instead of reasoning them out.
    //
    //   * Withhold the single test `an album with no tracks yet is not complete, however many files
    //     it has` -- the one written for the `totalTrackCount > 0` arm. `LidarrAlbumProgress` goes
    //     to **3/4 = 0.7500** and the gate FAILS: "branches covered ratio is 0.75, but expected
    //     minimum is 1.00". Predicted 4/4 and green, on a second-caller argument that turned out
    //     not to hold -- no other test reaches that arm. One test, one arm, and the floor sees it.
    //   * Withhold that AND `complete statistics report Imported even while a queue item still
    //     exists`: **2/4 = 0.5000**, and `LidarrStatusMapper` goes to **28/30 = 0.9333** -- which
    //     is itself a floor violation at 1.00 and would have been green at 0.90. That pair is the
    //     concrete argument for 1.00 over 0.90 on this rule.
    //   * Withhold all fourteen `LidarrStatusMapperTest` tests: `LidarrStatusMapper` **17/30 =
    //     0.5667** (predicted 10/30) and `LidarrAlbumProgress` **2/4 = 0.5000**; both fail.
    //     `LidarrQueueTest`'s three end-to-end mappings cover the other seventeen branches, which
    //     is why rule 2's LINE floor stays at 16/16 through the same withholding.
    //   * Withhold `LidarrStatusMapperTest` AND `LidarrQueueTest`: **0/30** and **0/4**.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("1.00"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrStatusMapper",
        "io.github.helios57.nitrosonic.integrations.lidarr.LidarrAlbumProgress",
      ),
    ),
  ),
  // `:integrations:bindery`, Task 8 -- the second service, and the first evidence that this
  // plan's abstraction is severable rather than merely claimed to be.
  //
  // **`"CLASS"` rules, not the one `"BUNDLE"` BRANCH rule the plan proposed at 0.90, and that is a
  // measurement rather than a preference.** The plan's placeholder rested on the same argument
  // Task 4's did -- plain Kotlin over Retrofit, so Tier-1 enforceable like `:core:network` -- and
  // it failed for the same reason: `BinderySourceProvider`'s only collaborator was
  // `IntegrationCredentialStore`, DataStore over the Android Keystore, which has no JVM tier at
  // all. Measured, that class was **0/4 BRANCH and 0/6 LINE without instrumented data**, so a
  // BUNDLE rule would have had to be marked `requiresInstrumentedData` and would have dragged
  // every branch in the client into the 45-minute tier to accommodate one class that needed a
  // device. The `"CLASS"` form puts each class in the tier that can actually see it.
  //
  // Past tense, because Plan 8 deleted that provider as unreachable (see rule 3's note below) --
  // and the `"CLASS"` shape is what made the deletion cheap: two rules came out and every other
  // number in this block is unchanged, where a BUNDLE rule would have had to be re-measured.
  ":integrations:bindery" to listOf(
    // 1. The **fast tier's** BRANCH rule: the three classes with author-written branches.
    //
    // MEASURED from `integrations/bindery/build/reports/jacoco/jacocoTestReport/jacocoTestReport
    // .xml` after a plain `:integrations:bindery:testDebugUnitTest`, no emulator involved:
    //
    //   `BinderyClient`        106/108 = 0.9815
    //   `BinderyStatusMapper`    5/5   = 1.0000
    //   `BinderyServer`          6/6   = 1.0000
    //
    // **The two missing `BinderyClient` branches are Kotlin-unreachable**, both on the single
    // expression `response.errorBody()?.string().orEmpty()`: Retrofit supplies an error body for
    // every unsuccessful response and `ResponseBody.string()` is non-null, so neither null arm can
    // be taken. Same artifact, same reason, as `LidarrClient`'s four and
    // `IntegrationCredentialStore`'s eighteenth. So **0.9815 is the honest ceiling** and a 1.00
    // here would fail the build on the Kotlin compiler rather than on this project's code.
    //
    // The floor is 0.90 rather than 0.98: Task 9 adds callers to this same class, and a floor two
    // branches under a ceiling fires on the first Kotlin-unreachable arm one of them introduces.
    // 0.90 over 108 branches still refuses ten uncovered ones.
    //
    // Eleven branches in this rule were closed by tests written *because* the measurement was
    // taken: a `204` on the add (the one success Retrofit hands back with a null body), a book row
    // with a blank `foreignBookId`, a row with `title`/`status`/`mediaType` omitted, a search
    // element whose nested `author` carries blank strings, a non-blank `asin` (**no** element of
    // the real 40-result fixture carries one, so without a synthetic row a client that always
    // returned null for it would have been indistinguishable from one that read it), and a JSON
    // failure body with no `error` key at all. Every one is a shape a real Bindery or a real proxy
    // can produce and none had an observation.
    //
    // FALSIFIED, AND THE FIRST TWO ATTEMPTS FAILED -- which is the whole reason to run one rather
    // than assert it. Measured, in order:
    //
    //   * Withholding `BinderySearchTest`'s `every candidate field is read from its own element`
    //     ALONE leaves this class at **106/108 and green**: `a blank optional field is read as
    //     nothing and a present one as itself` walks the same arms from the other side.
    //   * Withholding **both** of those gives **100/108 = 0.9259 -- still GREEN.** This author
    //     predicted 0.8796 and a red gate, and was wrong by six branches.
    //   * Withholding both of those **plus the whole of `BinderyBooksTest`** gives **93/108 =
    //     0.8611** and `jacocoJvmCoverageVerification` fails with "Rule violated for class
    //     io.github.helios57.nitrosonic.integrations.bindery.BinderyClient: branches covered ratio is 0.86, but
    //     expected minimum is 0.90".
    //
    // So this floor gates a *trio* of test classes rather than any one of them, and a reader who
    // withheld the obvious single test and saw green would learn the wrong thing. Two other
    // withholdings do fire it, both measured: `BinderySubmitTest` + `BinderySearchTest` +
    // `BinderyBooksTest` together gives **67/108 = 0.6204**, and withholding every test that
    // deserialises a health body (`BinderyHandshakeTest`, `BinderyAuthTest`, `BinderyWiringTest`)
    // takes **`BinderyServer` to 0/6 = 0.0000**, which fires this same rule on its other class.
    // Transcripts in task-8-report.md.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyClient",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyStatusMapper",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyServer",
      ),
    ),
    // 2. The **fast tier's** LINE rule, over every author-written class the JVM tier reaches.
    // Measured, all at 1.0000: `BinderyClient` 61/61, its companion 10/10 (the `Json` config and
    // `buildApi`), `BinderyAuthInterceptor` 7/7 -- the class that decides where the API key goes --
    // `BinderyStatusMapper` 7/7, `BinderyServer` 2/2, `BinderyBook` 6/6, `BinderyBookCandidate`
    // 8/8, `BinderyBookPage` 5/5, `BinderyMediaType` 4/4, the three `Bindery*Exception` members at
    // 2/2 each, `DefaultBinderySourceFactory` 1/1 and `di.BinderyModule` 1/1.
    //
    // Those last two are here for the reason `:integrations:lidarr`'s pair is: its equivalents were
    // measured at **0/1 each** on their first run -- the production factory and its Hilt binding
    // exercised by nothing at all while every test in the module passed. `BinderyWiringTest` is
    // what covers them here, and this rule is what stops that quietly going away.
    //
    // **READ THIS BEFORE TRUSTING WHAT `BinderyAuthInterceptor` 7/7 LOOKS LIKE IT SAYS.** It is
    // measured, and it is not evidence about the API key. Falsified here: withholding **all six**
    // of `BinderyAuthTest`'s tests -- every assertion in this repository about where a Bindery key
    // goes -- leaves that class at **7/7 and both coverage gates GREEN**, because every other wire
    // test in the module sends real requests through the same interceptor and its lines run on any
    // request at all. The class has no branches, so no BRANCH rule can gate it either.
    // `ci/mutation-probes.sh`'s `integrations/bindery-*` family is what says anything about the
    // key's placement, and nothing here does.
    //
    // `BinderyClient*` also matches the coroutine state machines `health$1`/`call$1`/`proven$1`
    // and so on, which carry no LINE counter at all (JaCoCo's isNaN pass, which is not the same
    // thing as excluded), and the three `$body$1`/`$response$1` lambdas at 1/1 or 8/8.
    // `Bindery*Exception` also matches the sealed interface `BinderyException`, which carries no
    // counters and rides along so `warnUngatedClasses` has nothing to say about it.
    //
    // FALSIFIED, AND THE FIRST ATTEMPT FAILED. The prediction was that withholding the whole of
    // `BinderyBooksTest` would drop `BinderyBookPage` to 0/5. Measured: it stays at **5/5 and the
    // gate stays GREEN**, because `BinderyAuthTest`'s four-endpoint scan calls `books(...)` and
    // builds a page on the way past. The second-caller effect again, one class over.
    //
    // What does fire it, measured: withholding `BinderyHandshakeTest`, `BinderyAuthTest` and
    // `BinderyWiringTest` together -- every test that deserialises a health body -- reddens FOUR
    // classes in this rule at once, "lines covered ratio is 0.00, but expected minimum is 0.90"
    // for `BinderyServer`, `DefaultBinderySourceFactory`, `di.BinderyModule` and
    // `BinderyClient.health.body.1`. Note what that says: this rule fires when a class stops being
    // exercised at all, and says nothing about whether anything it does is right.
    // Transcript in task-8-report.md.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyClient*",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyAuthInterceptor",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyStatusMapper",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyServer",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyBook",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyBookCandidate",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyBookPage",
        "io.github.helios57.nitrosonic.integrations.bindery.BinderyMediaType",
        "io.github.helios57.nitrosonic.integrations.bindery.Bindery*Exception",
        "io.github.helios57.nitrosonic.integrations.bindery.DefaultBinderySourceFactory",
        "io.github.helios57.nitrosonic.integrations.bindery.di.BinderyModule",
      ),
    ),
    // **`BinderySourceProvider`'s two rules were here, and the class is gone** -- deleted for the
    // reason its Lidarr mirror was, and recorded there: injected by nothing in any `src/main`,
    // because `RequestsRepository` takes `BinderySourceFactory` directly. It was this module's
    // only instrumented test, so `:integrations:bindery` has left `e2e.yml`'s emulator script and
    // `pr.yml`'s androidTest compile list too.
    //
    // The paragraph that stood here about a module missing from the emulator job losing its
    // `requiresInstrumentedData` floors *and* its tests by the same omission is still true and
    // still worth knowing; it now lives where it can still fire, in `ConventionTest`'s
    // `every module with instrumented tests is run by the emulator job`.
    // 5. The five wire DTOs, gated **low rather than not at all** -- the identical trade
    // `:integrations:core` makes for `IntegrationCredentialStore*`'s coroutine machinery and
    // `:integrations:lidarr` makes for its own six, and made here for the identical reason:
    // leaving them ungated would print `warnUngatedClasses` lines on every run forever, which is
    // how a warning mechanism dies.
    //
    // MEASURED: `HealthBody` and `ErrorBody` **1/2 = 0.5000** each, `BookBody` 5/8 = 0.6250,
    // `BookPageBody` 5/7 = 0.7143, `AddBookBody` 7/8 = 0.8750, and each one's `$$serializer`
    // companion at 1/1. The uncovered lines are a `data class`'s generated
    // `equals`/`hashCode`/`copy`/`componentN`, which nothing calls because these types exist only
    // to be serialised through.
    //
    // **So the measured minimum here is 0.5000, and this floor is 0.40 -- deliberately below it.**
    // That is a decision, recorded rather than an oversight, and it is the same number
    // `:integrations:lidarr`'s equivalent rule carries: Task 9 adds DTOs to this module, a wider
    // `data class` has proportionally more generated lines nothing calls, and a floor sitting
    // exactly on the current minimum fires on the first one. What 0.40 still refuses is a DTO that
    // nothing deserialises at all, which measures 0.
    //
    // FALSIFIED, AND THE FIRST ATTEMPT FAILED, which is worth recording because the obvious
    // withholding is the wrong one. Withholding `BinderyHandshakeTest`'s five tests -- the class
    // whose whole subject is the health endpoint -- leaves `HealthBody` at **1/2 = 0.5000 and this
    // rule green**, because `BinderyAuthTest` and `BinderyWiringTest` both deserialise a health
    // body too.
    //
    // Withholding **all three** gives `HealthBody` **0/2 = 0.0000** and
    // `jacocoJvmCoverageVerification` fails with "Rule violated for class
    // io.github.helios57.nitrosonic.integrations.bindery.HealthBody: lines covered ratio is 0.00, but expected
    // minimum is 0.40" (and the same for `HealthBody.Companion`). Note what that says and does
    // not: the floor fires when a DTO stops being deserialised at all, and says nothing about
    // whether any of its fields is read correctly. Transcript in task-8-report.md.
    //
    // These carry no BRANCH counter at all, so a BRANCH rule could never gate them (JaCoCo's NaN
    // pass); LINE is the only counter that can hold them to anything.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.40"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.bindery.HealthBody*",
        "io.github.helios57.nitrosonic.integrations.bindery.ErrorBody*",
        "io.github.helios57.nitrosonic.integrations.bindery.BookBody*",
        "io.github.helios57.nitrosonic.integrations.bindery.BookPageBody*",
        "io.github.helios57.nitrosonic.integrations.bindery.AddBookBody*",
      ),
    ),
  ),
  // `:integrations:requests`, Task 9. Pure Kotlin composition over hand-written fakes on the JVM
  // tier, plus one instrumented class for the wiring, which has no JVM seam at all.
  ":integrations:requests" to listOf(
    // 1. The **fast tier's** BRANCH rule, over the two classes with author-written branches.
    //
    // RE-MEASURED IN PLAN 7 TASK 10, which added `search` and `submit` to `RequestsRepository` and
    // doubled its branch count. From `integrations/requests/build/reports/jacoco/jacocoTestReport/
    // jacocoTestReport.xml` after a plain `--no-build-cache :integrations:requests:test`, no
    // emulator involved:
    //
    //   `RequestArrivalDetector`  22/22 = 1.0000  (unchanged by Task 10)
    //   `RequestsRepository`      95/96 = 0.9896  (was 47/48 = 0.9792 before Task 10)
    //
    // **The one missing `RequestsRepository` branch is Kotlin-unreachable**, on
    // `request.remoteId?.toIntOrNull() ?: return@mapNotNull null`: `isPollable` has already
    // refused every row whose `remoteId` is null, so the `?.`'s null arm cannot be taken while
    // the elvis's can (a `remoteId` that will not parse as an `Int` — which
    // `a lidarr remote id that is not a number is left alone rather than rewritten` does drive).
    // Kotlin cannot smart-cast across the `filter` predicate's own function boundary, so there is
    // no way to write this without the redundant check. Same artifact, same reason, as
    // `LidarrClient`'s four and `BinderyClient`'s two. So **0.9896 is the honest ceiling here** and
    // a 1.00 would fail the build on the Kotlin compiler rather than on this project's code.
    //
    // The one missing branch is still that one and only that one, which is why the number moved UP
    // rather than down while the denominator doubled: Task 10's 48 new branches are all covered.
    //
    // **The floor stays 0.90 rather than moving to 0.98**, for the reason it was 0.90 before: the
    // next task adds a caller, and a floor one branch under a ceiling fires on the first
    // Kotlin-unreachable arm that caller introduces. 0.90 over 96 branches still refuses nine
    // uncovered ones.
    //
    // FALSIFIED AGAIN IN TASK 10, and the previous falsification is now stale in a way worth
    // recording rather than deleting: it said "withholding the whole of `RequestsRepositoryTest`
    // takes `RequestsRepository` to **0/48**". That is no longer true, because
    // `RequestsRepositorySearchTest` is a **second caller** of the same class — exactly the effect
    // the entry below this one warns a reader about, met by the entry above it. Re-measured, with
    // `@Disabled` on the named classes and the report regenerated:
    //
    //   * Withholding `RequestsRepositorySearchTest` alone leaves `RequestsRepository` at
    //     **47/96 = 0.4896** and `jacocoJvmCoverageVerification` FAILS with
    //
    //         Rule violated for class io.github.helios57.nitrosonic.integrations.requests.RequestsRepository:
    //         branches covered ratio is 0.48, but expected minimum is 0.90
    //
    //   * Withholding `RequestsRepositoryTest` alone leaves it at **51/96 = 0.5312** and fails the
    //     same way. Each of the two test classes therefore fires this rule on its own, which is
    //     what "0/48" used to mean and no longer says. Note that the two numbers do not add up to
    //     96 and are not meant to: the two classes share the credential read, the entries loop and
    //     the misfiled-credential arm, so each covers branches the other also covers.
    //   * Withholding `RequestsRepositoryTest` leaves `RequestArrivalDetector` at a full
    //     **22/22** — the reverse of the run below — so each half of this rule still fires
    //     separately rather than by one withholding that reddens everything.
    //   * Withholding the whole of `RequestArrivalDetectorTest` still takes that class to
    //     **13/22 = 0.5909**, not 0/22, and fails with
    //
    //         Rule violated for class io.github.helios57.nitrosonic.integrations.requests.RequestArrivalDetector:
    //         branches covered ratio is 0.59, but expected minimum is 0.90
    //
    //     Thirteen of its twenty-two branches survive because `RequestsRepositoryTest` builds a
    //     **real** `RequestArrivalDetector` and drives it through `refresh()`. That is this table's
    //     recurring second-caller effect, in the one place nobody expected it: the class's own test
    //     file is not the only thing that exercises it.
    //
    // Note what that says and does not: this rule fires when a class stops being exercised, and
    // says nothing about whether the answer it gives is right. `ci/mutation-probes.sh`'s
    // `integrations/requests-*` family is what holds the answers.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.requests.RequestArrivalDetector",
        "io.github.helios57.nitrosonic.integrations.requests.RequestsRepository",
      ),
    ),
    // 2. The **fast tier's** LINE rule, over every author-written class the JVM tier reaches.
    // MEASURED, all on the same run, and all re-measured in Task 10: `RequestArrivalDetector`
    // 26/26, `RequestsRepository` **158/158** (was 84/84 before `search` and `submit`),
    // `TitleMatching` 7/7 — the last of which carries **no BRANCH counter at all** (it is four
    // chained calls with no branch in them), so LINE is the only counter that can hold it to
    // anything.
    //
    // Task 10's own four types join this rule, measured on the same run:
    //   `RequestCandidate$Album`  LINE 8/8, no BRANCH counter
    //   `RequestCandidate$Book`   LINE 8/8, BRANCH 2/2 (`authorName.orEmpty()`)
    //   `SearchReport`            LINE 3/3
    //   `SubmitResult$Recorded`   LINE 1/1
    //   `SubmitResult$Refused`    LINE 1/1
    // The two `RequestCandidate` members reached 8/8 rather than 7/8 only once a test read
    // `coverUrl` — two wire keys (`remoteCover` and `imageUrl`) behind one property, and a getter
    // no test reads is a mapping no test checks. That line is what earned the entry.
    //
    // `RequestCandidate` and `SubmitResult` themselves — the two sealed interfaces — carry **no
    // counters of any kind**, so they can move no ratio; they are matched by the `*` patterns below
    // purely so `warnUngatedClasses` has nothing to say about them.
    //
    // `RefreshReport` is deliberately NOT here. It measures **5/6 = 0.8333**, the missing line
    // being the `data class`'s generated `equals`/`hashCode`/`copy` that nothing calls, and it is
    // gated by rule 3 below at a floor that admits that. `SearchReport` — the same shape, added by
    // Task 10 — IS here, because it measures 3/3 rather than 2/3: `RequestsRepositorySearchTest`
    // destructures it, and a destructuring declaration calls the generated `componentN`.
    //
    // FALSIFIED, AND TWICE THE PREDICTION WAS WRONG. **Read this before withholding a test here
    // and concluding anything from the green you get.** Measured, in order (the first two runs
    // predate Task 10 and were re-confirmed against it):
    //
    //   * Withholding the whole of `TitleMatchingTest` — every assertion in this repository about
    //     how a title is normalised — leaves `TitleMatching` at **7/7 and this rule GREEN**.
    //     `RequestArrivalDetector` normalises on every call, and eleven detector tests walk the
    //     same four lines.
    //   * Withholding `RequestArrivalDetectorTest` **and** `TitleMatchingTest` together, which was
    //     predicted to take it to 0/7, **still leaves `TitleMatching` at 7/7 and green** — because
    //     `RequestsRepositoryTest` constructs a real detector, which normalises. That run is red,
    //     but on `RequestArrivalDetector`'s BRANCH rule above (13/22) and on nothing here.
    //
    // So **no withholding of one or two test classes can fire this rule through `TitleMatching`**;
    // it would take all three at once.
    //
    // What does fire it, RE-MEASURED IN TASK 10 — and the old sentence here is now wrong for the
    // same second-caller reason as rule 1's: it said withholding `RequestsRepositoryTest` takes
    // `RequestsRepository` to **0/84**, and there is now a second test class driving the same
    // methods. Measured with `@Disabled` on the named class and the report regenerated:
    //
    //   * Withholding `RequestsRepositorySearchTest` alone -> `RequestsRepository` **84/158 =
    //     0.5316**, and every one of Task 10's own types to **zero** — `RequestCandidate$Album`
    //     0/8, `$Book` 0/8, `SearchReport` 0/3, `SubmitResult$Recorded` and `$Refused` 0/1 each —
    //     and the gate fails naming all six in one run:
    //
    //         Rule violated for class io.github.helios57.nitrosonic.integrations.requests.RequestsRepository:
    //         lines covered ratio is 0.53, but expected minimum is 0.90
    //         Rule violated for class io.github.helios57.nitrosonic.integrations.requests.RequestCandidate.Album:
    //         lines covered ratio is 0.00, but expected minimum is 0.90
    //         ...and the same for RequestCandidate.Book, SearchReport, SubmitResult.Recorded and
    //         SubmitResult.Refused.
    //
    //     That zero is worth noting rather than assuming: nothing else in this module constructs a
    //     `RequestCandidate`, so unlike `TitleMatching` above these five have exactly one caller and
    //     the obvious withholding really does fire them.
    //   * Withholding `RequestsRepositoryTest` alone -> `RequestsRepository` **97/158 = 0.6139**,
    //     and fails the same way, while leaving all five of Task 10's types at their full ratios.
    //
    // A reader who withholds the obvious single test class and sees green must not read that as
    // "the floor is vacuous" — it is enforcing, through a different class than they were aiming at.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.requests.RequestArrivalDetector",
        "io.github.helios57.nitrosonic.integrations.requests.RequestArrivalDetector*Companion",
        "io.github.helios57.nitrosonic.integrations.requests.RequestsRepository",
        "io.github.helios57.nitrosonic.integrations.requests.TitleMatching",
        // Task 10's search and submit vocabulary. `$` is replaced by `.` before a pattern ever sees
        // a class name (see [CoverageFloor]'s gotcha 3), so the members are matched with a `*`.
        "io.github.helios57.nitrosonic.integrations.requests.RequestCandidate",
        "io.github.helios57.nitrosonic.integrations.requests.RequestCandidate*",
        "io.github.helios57.nitrosonic.integrations.requests.SearchReport",
        "io.github.helios57.nitrosonic.integrations.requests.SubmitResult",
        "io.github.helios57.nitrosonic.integrations.requests.SubmitResult*",
      ),
    ),
    // 3. `RefreshReport` and the `Flow.map` machinery behind `configuredServices`, gated **low
    // rather than not at all** — the identical trade `:integrations:bindery` makes for its five
    // wire DTOs and `:integrations:core` for `IntegrationCredentialStore*`'s coroutine classes,
    // and made here for the identical reason: leaving them ungated would print
    // `warnUngatedClasses` lines on every run forever, which is how a warning mechanism dies.
    //
    // MEASURED: `RefreshReport` **5/6 = 0.8333** (the generated `equals`/`hashCode`/`copy` nothing
    // calls), `RequestsRepository$special$$inlined$map$1` **2/3 = 0.6667** and its `$2` **1/2 =
    // 0.5000` — Kotlin's own `Flow.map` inlining, whose uncovered lines are the collector's
    // exception path.
    //
    // **So the measured minimum here is 0.5000 and this floor is 0.40, deliberately below it.**
    // That is a decision rather than an oversight: Task 10 adds flows to this class, and a floor
    // sitting exactly on the current minimum fires on the first one. What 0.40 still refuses is a
    // class nothing constructs at all, which measures 0.
    //
    // FALSIFIED, and RE-CONFIRMED in Task 10 — which matters here because `search` and `submit` do
    // not construct a `RefreshReport` and `RequestsRepositorySearchTest` therefore does not cover
    // one, so this rule's falsification is the one the new test class did NOT make stale.
    // Withholding the whole of `RequestsRepositoryTest` takes `RefreshReport` to **0/6 = 0.0000**,
    // `…inlined.map.1` to **1/3 = 0.3333** and `…map.1.2` to **0/2 = 0.0000**, and the gate fails
    // with three of this rule's own violations in one run —
    //
    //     Rule violated for class io.github.helios57.nitrosonic.integrations.requests.RefreshReport:
    //     lines covered ratio is 0.00, but expected minimum is 0.40
    //     Rule violated for class
    //     io.github.helios57.nitrosonic.integrations.requests.RequestsRepository.special..inlined.map.1:
    //     lines covered ratio is 0.00, but expected minimum is 0.40
    //     ...and the same for `.map.1.2`.
    //
    // Note the class names JaCoCo prints: `$` is replaced by `.` before a pattern ever sees the
    // name (see [CoverageFloor]'s gotcha 3), which is why this rule's include is written with a
    // `*` across each `$` position and why a literal `$` in it would match nothing.
    //
    // These carry no BRANCH counter at all, so a BRANCH rule could never gate them (JaCoCo's NaN
    // pass); LINE is the only counter that can.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.40"),
      includes = listOf(
        "io.github.helios57.nitrosonic.integrations.requests.RefreshReport",
        "io.github.helios57.nitrosonic.integrations.requests.RequestsRepository*inlined*",
      ),
    ),
    // 4. `di.RequestsModule`, **instrumented only** — LINE 4/4 for the object and 1/1 for each of
    // the three SAM lambdas with the emulator's execution data, and **0/4 and 0/1 without it**.
    // That is a measurement taken by reading the JVM tier's own report, not a judgement: every one
    // of the four providers takes a concrete class that transitively reaches the Android Keystore
    // (`SyncEngine`, `BrowseRepository` and `LibraryRepository` each hold a
    // `SubsonicSourceProvider` -> `CredentialStore`; `IntegrationCredentialStore` is the Keystore
    // directly), and this build ships no mock framework to stand in for one.
    //
    // Its own rule rather than a ride-along, because this is the layer at which `AlbumSearch` could
    // be bound to a search of the wrong library or `MirrorSync` to something that is not the sync
    // engine, with every assertion in `RequestArrivalDetectorTest` and `RequestsRepositoryTest`
    // still green. Both sibling modules found exactly that in their own wiring at 0/1.
    //
    // **This floor is only enforced by the emulator job, so `:integrations:requests` has to be on
    // that job's command line** in `.forgejo/workflows/e2e.yml`. `ConventionTest`'s `every module
    // with instrumented tests is run by the emulator job` is what checks that, and it was falsified
    // first: without the entry it fails with `Expecting empty but was: [":integrations:requests"]`.
    // Note the failure mode it exists for -- a module missing from that line has its instrumented
    // tests skipped *and* its `requiresInstrumentedData` floors skipped, by the same omission, so
    // the gate and the thing it gates fail together and silently.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf("io.github.helios57.nitrosonic.integrations.requests.di.RequestsModule*"),
      requiresInstrumentedData = true,
    ),
  ),
  // Plan 7 Task 10. The surface. **Three rules, all Tier 1, and a deliberately large ungated
  // remainder** -- read the note at the bottom of this entry before adding a fourth.
  ":feature:requests" to listOf(
    // 1. BRANCH, over every decision this feature makes that is not Compose.
    //
    // MEASURED from `feature/requests/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml`
    // after `--no-build-cache :feature:requests:test`, no emulator involved:
    //
    //   `ConnectionCheck$Companion`  26/26 = 1.0000  (`of`, the five-way branch)
    //   `ConnectionCheckKt`          15/16 = 0.9375  (`message`, and the two probes)
    //   `IntegrationSetupUiState`    16/16 = 1.0000  (`canTest` and `canSave`)
    //   `IntegrationsUiStateKt`       9/10 = 0.9000  (`credentialFrom`)
    //   `IntegrationsViewModel`      18/18 = 1.0000
    //   `IntegrationsViewModel*forget*` 6/6 = 1.0000
    //   `RequestsUiStateKt`            8/8 = 1.0000  (`requestsUiState`, `hasRequested`, the copy)
    //   `RequestsViewModel`            4/4 = 1.0000
    //   `RequestsViewModel*request*`   2/2 = 1.0000
    //
    // **Two of those ceilings are below 1.00 and neither is a missing test.**
    // `ConnectionCheckKt`'s sixteenth branch is the try/catch dispatch inside `observeLidarr`, whose
    // three paths -- normal, `CancellationException`, everything else -- are all driven (LINE is
    // 36/36) and which JaCoCo still counts as one arm short. `IntegrationsUiStateKt`'s tenth is
    // `(… as? BaseUrlResult.Valid)?.url`: the `?.` can only be null when the `as?` already was, so
    // Kotlin emits a check nothing can take. Same artifact, same reason, as
    // `RequestsRepository`'s one missing branch above.
    //
    // **0.90, and it was 0.85 first -- changed because the falsification said so.** At 0.85,
    // withholding the whole of `IntegrationSetupUiStateTest` left `IntegrationSetupUiState` at
    // 14/16 = 0.8750 and the gate GREEN: `IntegrationsViewModelTest` is a second caller of
    // `canTest`/`canSave` and covers all but two of their branches on its way past. A floor that
    // cannot fire when a class's own test file is deleted is the class of gate this table exists to
    // keep out, so the number moved rather than the comment. At 0.90 that same withholding fails.
    //
    // The cost, stated rather than discovered later: **two classes then sit exactly on their
    // ceilings.** 0.90 x 16 requires 15 of `ConnectionCheckKt`'s branches and it has 15; 0.90 x 10
    // requires 9 of `IntegrationsUiStateKt`'s and it has 9. That is the same trade `:feature:book`'s
    // `BookPlayerUiStateKt` records at 0.95 -- as strict as 1.00 over the reachable set -- and it
    // has the same consequence: a later task that adds a Kotlin-unreachable arm to either function
    // must re-measure this floor rather than assume it still clears.
    //
    // `IntegrationsViewModel*uiState*` is EXCLUDED: it is the `combine` lambda's own suspend state
    // machine, measured 1/2 = 0.5000, and it is author code in no useful sense. It is gated on LINE
    // by rule 2 instead, where it reads 2/2.
    //
    // FALSIFIED, by `@Disabled` on each named test class in turn, the report regenerated and the
    // number read back off the XML. All four runs failed `jacocoJvmCoverageVerification`:
    //
    //   * `ConnectionCheckTest` withheld -> `ConnectionCheck$Companion` **16/26 = 0.6154** and
    //     `ConnectionCheckKt` **7/16 = 0.4375** BRANCH, plus **26/36 = 0.7222** LINE.
    //     Note the shape rather than the numbers: **not 0/26**, because `ConnectionProbeTest` and
    //     `IntegrationsViewModelTest` are both second callers of `of` and of `message`. Ten of the
    //     twenty-six branches survive the deletion of the file that exists to drive them.
    //   * `IntegrationsViewModelTest` withheld -> `IntegrationsViewModel` **0/18** BRANCH and
    //     **0/39** LINE, its `forget`/`save`/`test` bodies to 0, and `IntegrationsUiState` to 0/5.
    //   * `RequestsViewModelTest` withheld -> `RequestsViewModel` **0/4** BRANCH and **0/23** LINE,
    //     and its four coroutine bodies to 0.
    //   * `IntegrationSetupUiStateTest` withheld -> `IntegrationSetupUiState` **14/16 = 0.8750**.
    //     This is the run that set the minimum; see the paragraph above.
    //
    // What no withholding fires: `IntegrationsUiStateKt` stayed at 9/10 in all four, because
    // `credentialFrom` is reached from the view model as well as from its own test. Firing it would
    // take both classes at once -- the same second-caller effect `:integrations:requests`'s rule 2
    // documents for `TitleMatching`, and worth reading before concluding this floor is vacuous.
    CoverageFloor(
      counter = "BRANCH",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        // `$` never matches; JaCoCo presents `A$B` as `A.B` before a pattern sees it (see
        // [CoverageFloor]'s gotcha 3), so every nested class is matched with a `*`.
        "io.github.helios57.nitrosonic.requests.ConnectionCheck",
        "io.github.helios57.nitrosonic.requests.ConnectionCheck*",
        "io.github.helios57.nitrosonic.requests.ConnectionCheckKt",
        "io.github.helios57.nitrosonic.requests.ConnectionCheckKt*",
        "io.github.helios57.nitrosonic.requests.IntegrationSetupUiState",
        "io.github.helios57.nitrosonic.requests.IntegrationsUiState",
        "io.github.helios57.nitrosonic.requests.IntegrationsUiStateKt",
        "io.github.helios57.nitrosonic.requests.IntegrationsViewModel",
        "io.github.helios57.nitrosonic.requests.IntegrationsViewModel*",
        "io.github.helios57.nitrosonic.requests.RequestSearchState",
        "io.github.helios57.nitrosonic.requests.RequestsUiState",
        "io.github.helios57.nitrosonic.requests.RequestsUiState*",
        "io.github.helios57.nitrosonic.requests.RequestsUiStateKt",
        "io.github.helios57.nitrosonic.requests.RequestsViewModel",
        "io.github.helios57.nitrosonic.requests.RequestsViewModel*",
      ),
      excludes = listOf("io.github.helios57.nitrosonic.requests.IntegrationsViewModel*uiState*"),
    ),
    // 2. LINE, over every author-written class the JVM tier reaches. **Every one of them measured
    // 1.0000** on the run above:
    //
    //   ConnectionCheck$Companion 13/13, $Ok/$Failed/$WrongApplication 1/1 each,
    //   ConnectionCheckKt 36/36, ConnectionObservation 4/4,
    //   IntegrationSetupUiState 10/10, IntegrationsUiState 5/5, IntegrationsUiStateKt 5/5,
    //   IntegrationsViewModel 39/39 and its four coroutine bodies 3/3, 4/4, 13/13, 2/2,
    //   IntegrationsPresenceViewModel 6/6,
    //   IntegrationsRoute 2/2, RequestsRoute 2/2,
    //   RequestSearchState 6/6, RequestsUiState$Ready 7/7, RequestsUiStateKt 15/15,
    //   RequestsViewModel 23/23 and its four coroutine bodies 1/1, 4/4, 6/6, 11/11.
    //
    // The two routes are here for a reason worth stating, because 2/2 on a `@Serializable data
    // object` looks like nothing: a key that is not serializable compiles, runs, and fails on
    // process death when `rememberNavBackStack` tries to save it. `RequestsRoutesTest` round-trips
    // both, and this floor is what stops that test being deleted quietly.
    //
    // `ConnectionProbe`, `IntegrationCredentialWriter` and `IntegrationCredentialEraser` -- the
    // three `fun interface`s -- carry no counters at all and ride along only so
    // `warnUngatedClasses` has nothing to say about them.
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.90"),
      includes = listOf(
        "io.github.helios57.nitrosonic.requests.ConnectionCheck",
        "io.github.helios57.nitrosonic.requests.ConnectionCheck*",
        "io.github.helios57.nitrosonic.requests.ConnectionCheckKt",
        "io.github.helios57.nitrosonic.requests.ConnectionCheckKt*",
        "io.github.helios57.nitrosonic.requests.ConnectionObservation",
        "io.github.helios57.nitrosonic.requests.ConnectionProbe",
        "io.github.helios57.nitrosonic.requests.IntegrationCredentialWriter",
        "io.github.helios57.nitrosonic.requests.IntegrationCredentialEraser",
        "io.github.helios57.nitrosonic.requests.IntegrationSetupUiState",
        "io.github.helios57.nitrosonic.requests.IntegrationsUiState",
        "io.github.helios57.nitrosonic.requests.IntegrationsUiStateKt",
        "io.github.helios57.nitrosonic.requests.IntegrationsViewModel",
        "io.github.helios57.nitrosonic.requests.IntegrationsViewModel*",
        "io.github.helios57.nitrosonic.requests.IntegrationsPresenceViewModel",
        "io.github.helios57.nitrosonic.requests.IntegrationsPresenceViewModel*",
        "io.github.helios57.nitrosonic.requests.IntegrationsRoute",
        "io.github.helios57.nitrosonic.requests.RequestsRoute",
        "io.github.helios57.nitrosonic.requests.RequestSearchState",
        "io.github.helios57.nitrosonic.requests.RequestsUiState",
        "io.github.helios57.nitrosonic.requests.RequestsUiState*",
        "io.github.helios57.nitrosonic.requests.RequestsUiStateKt",
        "io.github.helios57.nitrosonic.requests.RequestsViewModel",
        "io.github.helios57.nitrosonic.requests.RequestsViewModel*",
      ),
      // Kotlin's own `Flow.map` inlining, gated low by rule 3 rather than at 0.90 here.
      excludes = listOf(
        "io.github.helios57.nitrosonic.requests.IntegrationsViewModel*inlined*",
        "io.github.helios57.nitrosonic.requests.IntegrationsPresenceViewModel*inlined*",
      ),
    ),
    // 3. The `Flow.map` machinery behind the two view models' state flows, gated **low rather than
    // not at all** -- the identical trade `:integrations:requests`'s rule 3 makes, for the identical
    // reason: leaving them ungated would print `warnUngatedClasses` lines on every run forever,
    // which is how a warning mechanism dies.
    //
    // MEASURED: `IntegrationsViewModel*inlined*map*1` **2/3 = 0.6667** and its `*2` **2/2 =
    // 1.0000**; `IntegrationsPresenceViewModel*inlined*map*1` **2/3 = 0.6667** and its `*2` 2/2.
    // The uncovered line is the collector's exception path. 0.40 is deliberately below the measured
    // minimum, so a later flow added to either class does not fire this on its first run; what it
    // still refuses is a class nothing constructs at all, which measures 0.
    //
    // These carry no BRANCH counter, so a BRANCH rule could never gate them (JaCoCo's NaN pass).
    CoverageFloor(
      counter = "LINE",
      element = "CLASS",
      minimum = BigDecimal("0.40"),
      includes = listOf(
        "io.github.helios57.nitrosonic.requests.IntegrationsViewModel*inlined*",
        "io.github.helios57.nitrosonic.requests.IntegrationsPresenceViewModel*inlined*",
      ),
    ),
    // **WHAT IS DELIBERATELY NOT GATED HERE, AND WHY THERE IS NO FOURTH RULE.**
    //
    // `IntegrationsScreenKt` (LINE 0/109), `RequestsScreenKt` (9/96), `IntegrationsSection`
    // (5/12 -- its constructor, its `order` and its flow are driven by `IntegrationsSectionTest`;
    // its `Content` is Compose), `IntegrationsSectionKt` (0/36), that section's own `Flow.map`
    // classes (2/3 and 1/2), and `di.RequestsFeatureModule` with its three SAM lambdas (0/4 between
    // them) are all reported by `warnUngatedClasses` on every run. That is the honest state of
    // affairs and not an oversight.
    //
    // **STATUS: THE SUITE HAS NOW RUN GREEN, ITS COVERAGE WAS NOT CAPTURED, AND THERE IS STILL NO
    // FOURTH RULE. READ THIS BEFORE ADDING ONE.**
    //
    //   - Three instrumented suites exist -- `RequestsScreenTest`, `IntegrationsScreenTest` and
    //     `IntegrationsSectionContentTest` -- over the stateless halves of the three surfaces, and
    //     this module is on `.forgejo/workflows/e2e.yml`'s emulator line and `pr.yml`'s
    //     androidTest-compile line (both re-checked at this commit).
    //   - **They have now been executed, and they are 42/42 green.** Twice, on 2026-08-31, on the
    //     shared `muplay37` emulator. The first of those runs found and fixed a real product
    //     crash -- two `LazyColumn` sections sharing one key -- which is the return on running a
    //     suite that had only ever been compiled, and is the answer to the paragraph that used to
    //     stand here saying nothing had ever been executed.
    //   - The prediction that paragraph carried was wrong in the good direction: `RequestsScreen`
    //     is a `LazyColumn` and every fixture was sized on the unchecked assumption that it fits
    //     one screenful. It does. Nothing in the suite failed for that reason.
    //   - **No coverage number was captured, so there is still no fourth rule.** The three rules
    //     above remain measured from a real JVM report; nothing below them is, and nothing below
    //     them is invented to fill the gap.
    //
    // WHY THE NUMBER IS MISSING, since "the suite ran green" and "the suite's coverage was
    // measured" are two different claims and only the first is true here. The first run's `.ec`
    // was destroyed by a mistake of this task's own making, and it is worth writing down because
    // it is cheap to repeat: `outputs/code_coverage` is `connectedDebugAndroidTest`'s declared
    // `@OutputDirectory`, and this task moved that directory aside **while the run was in
    // progress** -- to check, for `:feature:book`, whether other modules' `.ec` files were paying
    // for that module's ratios. The run still reported BUILD SUCCESSFUL and `Finished 42 tests`;
    // it simply had nowhere to put the coverage file, and said so only in a Google-test-platform
    // stack trace that names `NonInteractiveServerStrategy` and no directory at all. A green
    // connected run with no `.ec` behind it is the shape to recognise. Do not move a build
    // directory out from under a running task; stash `.ec` files between runs or not at all.
    //
    // The re-run that would have fixed that never got a device: the emulator died between it and
    // the preceding `:feature:book` run -- `adb devices` empty, adb server still alive, no
    // `qemu-system-x86_64` for `muplay37` on the host, no host reboot (`last reboot` still reads
    // 2026-08-27) and no OOM in the kernel log. Note that this is *not* the failure CLAUDE.md
    // records under "Neither the emulator nor the container survives a session restart", where
    // qemu survives and only the adb server dies; `adb start-server` does not reach a device that
    // is not running.
    //
    // The obvious fourth rule is still a LINE floor with `requiresInstrumentedData = true` over
    // the Compose files, as `:feature:setup` and `:feature:castpicker` carry, and it would still
    // be **worse than no floor at all** until somebody measures it. A `requiresInstrumentedData`
    // minimum is enforced only by `jacocoTestCoverageVerification` in the emulator job, so a number
    // typed in here without a run behind it reads exactly like a measurement and is backed by
    // nothing. `:feature:settings` already carries one such entry as a recorded offence.
    //
    // WHAT HAS TO HAPPEN, AND WHO DOES IT. Whoever next has a working emulator, in this order:
    //   1. `./gradlew :feature:requests:assembleDebugAndroidTest :feature:requests:assembleDebug`
    //      (no device needed), then
    //      `ci/device-lock.sh ./gradlew :feature:requests:connectedDebugAndroidTest`, then
    //      `./gradlew :feature:requests:jacocoTestReport` -- as separate invocations, and with
    //      nothing touching `feature/requests/build/outputs/` in between. Confirm
    //      `feature/requests/build/outputs/code_coverage/.../coverage.ec` exists before reading
    //      any ratio; that check is the whole lesson above.
    //   2. Read the per-class LINE ratios for `RequestsScreenKt`, `IntegrationsScreenKt` and
    //      `IntegrationsSectionKt` out of the merged XML. Expect them well below this project's
    //      usual 0.90: these suites compose the stateless `*Content` halves only, and the stateful
    //      halves are not reachable from them at all. `:feature:book`'s block, measured in the same
    //      session, came out between 0.6707 and 0.9565 for exactly that reason.
    //   3. Falsify each floor by withholding the covering test with JUnit 4's **`@Ignore`** (this
    //      module's `src/androidTest` imports `org.junit.Test`; `@Disabled` is JUnit 5 and belongs
    //      to the JVM-tier falsifications elsewhere in this table) and **re-running
    //      `connectedDebugAndroidTest`** -- not merely re-reading the report. JaCoCo matches
    //      execution data to classes by class id, and an `@Disabled` changes only the *test* class,
    //      so the previous run's `.ec` goes on crediting every line the withheld test used to
    //      cover and the re-read reproduces the baseline exactly. `Jacoco.kt`'s own header records
    //      this footgun. Confirm BUILD FAILED, then add the rule with the number the run produced.
    //
    // `di.RequestsFeatureModule` and its three SAM lambdas are NOT covered by the new suites and
    // are not on the list above: they exist to be constructed by Hilt, and these suites
    // deliberately build no Hilt graph. They go on being reported by `warnUngatedClasses`.
  ),
)

/**
 * Every function below is deliberately self-contained (no reference to any other top-level
 * `val`/`fun` in this script) inside a genuine Kotlin `object`, not left as plain script-level
 * `private fun`s: a `.gradle.kts` script's own top-level declarations are actually *members* of
 * an implicit script class (confirmed earlier by `const val` being rejected outside "top level,
 * named objects, companion objects" -- a real top-level Kotlin file allows it, a script body
 * does not), so calling one script-level `private fun` from inside a task's `doLast { }` closure
 * implicitly captures a reference to *the whole script object* to make that call. The
 * configuration cache refuses to serialize that ("cannot serialize Gradle script object
 * references") -- confirmed empirically: this was still failing under `--configuration-cache`
 * even after every `Task`/`Provider` reference elsewhere in this function had already been
 * replaced with a plain `File` (see the comment on `reportXmlFile` below, and task-7-report.md
 * for the full sequence). A genuine Kotlin `object` is its own independent, stateless class --
 * calling `UngatedClassChecker.warnUngatedCoverage(...)` from `doLast { }` references only that
 * object's own singleton, never this script, which the configuration cache serializes fine.
 */
/**
 * Every `COVERAGE:` warning this build raises, emitted so it is visible in the one place that
 * decides merges.
 *
 * `logger.warn` alone puts these in a thousand-line CI log where nobody reads them — which is
 * exactly how a module could land with no coverage floor and a green build. GitHub Actions'
 * workflow-command form (`::warning::…`) surfaces the same text as an annotation on the run and
 * the pull request. Both are emitted: the plain line for a local build and for any other CI, the
 * annotation only when `GITHUB_ACTIONS` is set, so a developer's terminal does not fill with
 * `::warning::` noise.
 *
 * Annotations must be one line — `%0A` is the only way to encode a newline in one — and every
 * message this build produces already is, being built by string concatenation.
 */
object CoverageWarning {
  /**
   * [annotate] is `true` for a condition someone should act on and `false` for one this build
   * expects on every run. Both still get a `logger.warn`; only the first becomes an annotation.
   * The distinction matters because an annotation that appears on every pull request stops being
   * read, which is the same failure as the log line it was meant to escape.
   */
  fun emit(logger: Logger, annotate: Boolean, message: String) {
    logger.warn(message)
    if (annotate) logger.warn("::warning::$message")
  }
}

object UngatedClassChecker {
  /**
   * How many matched class names a vacuous-floor warning spells out before it summarises the rest.
   * A `"BUNDLE"`-element floor matches every class in its module, so an uncapped list would bury
   * the sentence that matters under a wall of names whenever such a floor goes vacuous.
   */
  private const val MAX_NAMED_CLASSES_PER_WARNING = 6

  /**
   * A JaCoCo `includes`/`excludes` glob pattern (`*` = any sequence, everything else literal) as a
   * [Regex]. Reimplements enough of `org.jacoco.core.analysis.WildcardMatcher` to answer "would this
   * pattern match that class" from plain Kotlin, for [matchesFloor]'s own use — not to
   * duplicate JaCoCo's actual rule evaluation (that stays entirely inside the real `violationRules`
   * block below; this is a read-only, best-effort check to decide whether to print a warning, never
   * something a build's pass/fail depends on).
   */
  private fun wildcardToRegex(pattern: String): Regex =
    Regex(pattern.split("*").joinToString(".*") { Regex.escape(it) })

  /**
   * Whether [floor] covers [qualifiedClassName] — mirroring JaCoCo's own two rules, both learned the
   * hard way while making [coverageFloors] itself work (see that map's own doc and
   * task-7-report.md): an `"BUNDLE"`-element rule covers every class in the module regardless of
   * `includes`/`excludes` (those properties have no effect at that element), and a `"CLASS"`-element
   * rule covers a class only if it matches at least one `includes` pattern (or `includes` is empty)
   * and no `excludes` pattern. [qualifiedClassName] must already be in JaCoCo's own "qualified" form
   * (binary name with both `/` and `$` replaced by `.` — see [parseClassCoverage]), the same form
   * `includes`/`excludes` patterns are matched against.
   */
  private fun matchesFloor(qualifiedClassName: String, floor: CoverageFloor): Boolean {
    if (floor.element == "BUNDLE") return true
    val included = floor.includes.isEmpty() || floor.includes.any { wildcardToRegex(it).matches(qualifiedClassName) }
    val excluded = floor.excludes.any { wildcardToRegex(it).matches(qualifiedClassName) }
    return included && !excluded
  }

  /**
   * One `<class>` element of a `jacocoTestReport` XML report, reduced to what the two checks below
   * need from it: its name in both forms JaCoCo uses, and its own `missed`/`covered` figures keyed
   * by counter type (`"BRANCH"`, `"LINE"`, `"INSTRUCTION"`, ...). A counter type the class carries
   * no `<counter>` element for reads back as `0` — which is the honest answer, and the exact case
   * [warnVacuousFloors] exists to notice.
   */
  private class ClassCoverage(
    /** JaCoCo's `name` attribute verbatim, e.g. `io/github/helios57/nitrosonic/setup/SetupViewModel$1`. */
    val binaryName: String,
    /** [binaryName] in JaCoCo's "qualified" form — both `/` and `$` replaced by `.`. */
    val qualifiedName: String,
    private val missedByCounter: Map<String, Int>,
    private val coveredByCounter: Map<String, Int>,
  ) {
    /** This class's own covered count for [counter]. */
    fun covered(counter: String): Int = coveredByCounter[counter] ?: 0

    /** This class's own `missed + covered` total for [counter] — the denominator of COVEREDRATIO. */
    fun total(counter: String): Int = (missedByCounter[counter] ?: 0) + covered(counter)
  }

  /**
   * Every `<class>` element in [xmlFile] (a module's own `jacocoTestReport` XML output), parsed
   * once so both checks below read the same figures instead of walking the document twice.
   *
   * Assigns per counter type rather than accumulating, deliberately: `getElementsByTagName` returns
   * every *descendant* of a `<class>`, which includes each of its `<method>` elements' own
   * counters, so accumulating would double-count. JaCoCo's report DTD declares
   * `<!ELEMENT class (method*, counter*)>` (read out of `org/jacoco/report/xml/report.dtd` in
   * `org.jacoco.report-0.8.12.jar`), so a class's own totals are always the *last* counters in its
   * own subtree and last-assignment-wins leaves exactly them in place — confirmed against this
   * project's real reports (`:feature:setup`'s `SetupViewModel` element: four `<method>` children,
   * then six `<counter>` children). Nor can a method-level counter leak in for a type the class
   * itself does not report, since a class node's counters are the aggregate of its own methods' —
   * also checked across every report this project produces: no `<method>` carries a counter type
   * absent from its enclosing `<class>`.
   */
  private fun parseClassCoverage(xmlFile: File): List<ClassCoverage> {
    val factory = DocumentBuilderFactory.newInstance()
    // JaCoCo's own XML report declares a DOCTYPE pointing at its DTD on jacoco.org; parsing must
    // never depend on fetching that over the network (offline dev machines, and CI runners with no
    // reason to trust this parse with network access at all) -- the class/counter data below does
    // not depend on DTD validation succeeding.
    factory.isValidating = false
    factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    val document = factory.newDocumentBuilder().parse(xmlFile)

    val classNodes = document.getElementsByTagName("class")
    val classes = mutableListOf<ClassCoverage>()
    for (i in 0 until classNodes.length) {
      val classElement = classNodes.item(i) as Element
      val binaryName = classElement.getAttribute("name") // e.g. io/github/helios57/nitrosonic/setup/SetupScreenKt
      val missedByCounter = mutableMapOf<String, Int>()
      val coveredByCounter = mutableMapOf<String, Int>()
      val counterNodes = classElement.getElementsByTagName("counter")
      for (j in 0 until counterNodes.length) {
        val counterElement = counterNodes.item(j) as Element
        val counterType = counterElement.getAttribute("type")
        missedByCounter[counterType] = counterElement.getAttribute("missed").toInt()
        coveredByCounter[counterType] = counterElement.getAttribute("covered").toInt()
      }
      classes += ClassCoverage(
        binaryName = binaryName,
        qualifiedName = binaryName.replace('/', '.').replace('$', '.'),
        missedByCounter = missedByCounter,
        coveredByCounter = coveredByCounter,
      )
    }
    return classes
  }

  /**
   * Finding 2 recurring one level down: `coverageFloors` gates modules, and a module simply absent
   * from it now warns loudly (see the `logger.warn` below) — but a module *present* in the table can
   * still contain a class none of its own rules actually cover (`:feature:setup` is in the table,
   * `SetupScreenKt` — 94 branches, 54 lines, 0% on both — is covered by none of its three `"CLASS"`
   * -element rules, and the only signal that fact carried before this function existed was prose in
   * `coverageFloors`'s own doc comment). Warns, by name and measured coverage, for every class
   * [floors] does not cover. Never *fails* the build: a genuinely-uncovered class can be the right
   * call today (`.00%` is unfireable for the same reason a `0.00` floor is — see `coverageFloors`'s
   * own doc), the same way an absent module is; the point is that none of this is ever silent.
   *
   * Classes with zero measured branches *and* zero measured lines (`SetupUiState.Idle` and similar
   * plain `data object`s) are skipped: there is nothing in them for any rule to gate, so flagging
   * them would only be noise on every run.
   */
  private fun warnUngatedClasses(
    modulePath: String,
    classes: List<ClassCoverage>,
    floors: List<CoverageFloor>,
    onGitHubActions: Boolean,
    logger: Logger,
  ) {
    for (classCoverage in classes) {
      if (floors.any { matchesFloor(classCoverage.qualifiedName, it) }) continue

      val branchTotal = classCoverage.total("BRANCH")
      val lineTotal = classCoverage.total("LINE")
      if (branchTotal == 0 && lineTotal == 0) continue

      val branchSummary =
        if (branchTotal > 0) "branch ${classCoverage.covered("BRANCH")}/$branchTotal" else "branch n/a"
      val lineSummary =
        if (lineTotal > 0) "line ${classCoverage.covered("LINE")}/$lineTotal" else "line n/a"
      CoverageWarning.emit(
        logger,
        onGitHubActions,
        "COVERAGE: $modulePath's ${classCoverage.binaryName} is not covered by any rule in " +
          "`coverageFloors` (root build.gradle.kts) -- measured $branchSummary, $lineSummary. If " +
          "that is deliberate (a genuinely 0%-covered Composable file, say), no action needed; if " +
          "a rule should cover this class and does not, its includes/excludes pattern is probably " +
          "wrong.",
      )
    }
  }

  /**
   * [floor] rendered for a warning message — every field that identifies which entry of
   * `coverageFloors` is being talked about. `excludes` is printed only when it is non-empty, since
   * an empty one is both the overwhelmingly common case and a no-op.
   */
  private fun describeFloor(floor: CoverageFloor): String = buildString {
    append("(counter=${floor.counter}, minimum=${floor.minimum}, element=${floor.element}")
    append(", includes=${floor.includes}")
    if (floor.excludes.isNotEmpty()) append(", excludes=${floor.excludes}")
    append(")")
  }

  /**
   * The same finding one level *inside* a gated class set: a floor whose matched classes have no
   * counters of the floor's own kind gates nothing at all, and JaCoCo will never say so.
   *
   * `org.jacoco.report.check.Limit.check` reads its rule's `COVEREDRATIO` and, when that value is
   * `NaN`, returns `null` — JaCoCo's own encoding of "no violation" — *before* it ever compares
   * against `minimum`. `CounterImpl.getCoveredRatio` computes that ratio as
   * `covered / (missed + covered)`, so a matched set carrying zero counters of the rule's kind
   * yields `0.0 / 0.0` = `NaN`. Such a rule therefore passes at *every* minimum, silently, under
   * every invocation mode — categorically unlike untested code, whose ratio is a real `0.0` and
   * fails loudly. Both facts were read straight out of the bytecode (`javap -c` on
   * `org.jacoco.report`/`org.jacoco.core`, byte-identical in 0.8.12 — the version
   * `libs.versions.toml` pins and `configureJacoco` sets as `toolVersion` — and in 0.8.14), not
   * inferred from JaCoCo's documentation.
   *
   * That NaN path is *deliberately* load-bearing in `coverageFloors` today: the `SetupUiState` /
   * `SetupFailureReason` riders carry no branches of their own and pass through it on every single
   * run. Which is exactly why this checks per **floor** and never per zero-total class — a
   * per-class warning would fire on those riders on every run and be trained away as noise, and a
   * warning nobody reads is a warning that is not there. A floor is doing its job as long as *at
   * least one* class it matches has a nonzero total for **that floor's own `counter`**: not the
   * other counter (a BRANCH floor over branchless-but-line-rich classes still gates nothing), and
   * not "either of them".
   *
   * Warns, never fails, for the same reason nothing else in this object fails: a floor with nothing
   * to gate can be the right call today. What must never happen is that a floor which *used* to
   * gate something stops, and reads exactly like a passing one while it does.
   */
  private fun warnVacuousFloors(
    modulePath: String,
    classes: List<ClassCoverage>,
    floors: List<CoverageFloor>,
    onGitHubActions: Boolean,
    logger: Logger,
  ) {
    for (floor in floors) {
      // A "BUNDLE"-element floor matches every class in the module unconditionally (see
      // `matchesFloor`), so this aggregates over the whole module for those, which is exactly what
      // JaCoCo's own BUNDLE rule measures.
      val matched = classes.filter { matchesFloor(it.qualifiedName, floor) }
      if (matched.sumOf { it.total(floor.counter) } > 0) continue

      val matchedNames = matched.map { it.binaryName }.sorted()
      val shownNames = matchedNames.take(MAX_NAMED_CLASSES_PER_WARNING)
      val elided = matchedNames.size - shownNames.size
      val shownSummary = shownNames.joinToString(", ") + (if (elided > 0) ", +$elided more" else "")
      val matchedSummary = when (matchedNames.size) {
        0 -> "it matches no class in this module at all"
        1 -> "the one class it matches ($shownSummary) has zero ${floor.counter} counters"
        else -> "all ${matchedNames.size} classes it matches ($shownSummary) have zero " +
          "${floor.counter} counters"
      }
      CoverageWarning.emit(
        logger,
        onGitHubActions,
        "COVERAGE: $modulePath's floor ${describeFloor(floor)} in `coverageFloors` (root " +
          "build.gradle.kts) currently enforces nothing: $matchedSummary, so the floor's own " +
          "${floor.counter} total across everything it matches is 0. JaCoCo reports no violation " +
          "for it and never will, at this or any other minimum -- its COVEREDRATIO is " +
          "covered/(missed+covered), which is NaN when the total is 0, and `Limit.check` returns " +
          "\"no violation\" outright for NaN (see `warnVacuousFloors` in this file for the " +
          "decompiled evidence). Not a build failure -- a floor with nothing to gate can be " +
          "deliberate -- but a floor that has *lost* what it used to gate is indistinguishable " +
          "from one that never had any, so: if this is meant to gate real ${floor.counter} " +
          "coverage, that coverage is gone; if it is not, say so where the floor is declared.",
      )
    }
  }

  /**
   * Warns about both shapes of silently-ungated coverage a module in `coverageFloors` can carry: a
   * class no floor covers ([warnUngatedClasses]) and a floor that covers only classes with nothing
   * of its own counter to measure ([warnVacuousFloors]). Reads [xmlFile] — the `jacocoTestReport`
   * task's own XML output for this module; `dependsOn("jacocoTestReport")` below means it is
   * present for any ordinary invocation, but `./gradlew ... -x jacocoTestReport` against a module
   * that has never built one can still hand this a path that does not exist.
   *
   * Neither check ever fails the build, and the missing-report case is not treated as "nothing to
   * warn about" either — see each function's own doc.
   */
  fun warnUngatedCoverage(
    modulePath: String,
    reportTaskName: String,
    xmlFile: File,
    allFloors: List<CoverageFloor>,
    evaluatedFloors: List<CoverageFloor>,
    onGitHubActions: Boolean,
    logger: Logger,
  ) {
    if (!xmlFile.isFile) {
      // Loud, not a quiet `return`: an absent report reads exactly like "nothing to warn about" to
      // anyone who has not read this function's own source, which is the same silent-gate shape
      // this entire mechanism was built to close. `-x`-style invocations that skip the report task
      // are the one way the caller's own `dependsOn` cannot guarantee this file exists.
      CoverageWarning.emit(
        logger,
        onGitHubActions,
        "COVERAGE: $modulePath's $reportTaskName XML ($xmlFile) does not exist -- neither the " +
          "ungated-class check nor the vacuous-floor check could run at all. If $reportTaskName " +
          "was deliberately skipped (e.g. -x $reportTaskName), this module's per-class coverage " +
          "is unverified this run; run $reportTaskName first to restore it.",
      )
      return
    }

    val classes = parseClassCoverage(xmlFile)
    // Two different floor lists, because the two checks answer two different questions and each
    // tier may legitimately evaluate only part of the table.
    //
    // "Is this class gated by anything at all?" is a question about the *whole* table -- a class
    // covered only by a LINE floor is properly gated even in the tier that evaluates BRANCH floors
    // alone, and flagging it there would be false. So [warnUngatedClasses] gets [allFloors].
    //
    // "Did the floor I just evaluated actually gate something?" is a question about *this* tier's
    // own work, and it is the one that keeps a tier from claiming more than it checked: a floor
    // matching no class passes at every minimum (see [warnVacuousFloors]'s own doc), so a gate
    // reporting "enforced all N of its floors" without this check is asserting something it never
    // verified. So [warnVacuousFloors] gets [evaluatedFloors].
    warnUngatedClasses(modulePath, classes, allFloors, onGitHubActions, logger)
    warnVacuousFloors(modulePath, classes, evaluatedFloors, onGitHubActions, logger)
  }
}


/**
 * Everything either coverage gate *reports* — the tier split, the un-floored module warning, and
 * the two [UngatedClassChecker] checks. All of it, deliberately, in one place that is not a task
 * action of the verification task itself.
 *
 * **Why not `doLast` on the verification task, which is where all of this used to live.** Gradle's
 * own `JacocoReportBase` constructor calls
 * `onlyIf("Any of the execution data files exists", spec)` where the spec is
 * `Iterables.any(getExecutionData(), File::exists)` — read out of `gradle-jacoco-9.7.1.jar`'s
 * bytecode, not assumed. `JacocoReport` and `JacocoCoverageVerification` both extend that class,
 * so both carry it. An `onlyIf` short-circuits a task *before* its actions run, and
 * `outputs.upToDateWhen { false }` does not defeat it — that guard answers a different question
 * (is this task up to date) than `onlyIf` does (should this task run at all). The consequence was
 * measured, not theorised: with `core/model/src/test` moved aside, an ordinary whole-project
 * `./gradlew jacocoJvmCoverageVerification` printed
 * `:core:model:jacocoJvmCoverageVerification SKIPPED`, evaluated no rule, printed no `COVERAGE:`
 * line at all, and exited 0. Both tiers had that hole.
 *
 * So the reporting lives in its own plain task, which has no `onlyIf` of its own and is wired as a
 * **finalizer** of the verification task. A finalizer runs even when the task it finalizes is
 * skipped by `onlyIf` — verified directly with a throwaway probe build before this was written,
 * not inferred from the documentation — which is what makes this announcement structurally
 * incapable of going quiet. It is also why the notice can speak in the past tense: it runs after
 * the gate, whether the gate ran, passed, failed or was skipped.
 *
 * A genuine Kotlin `object`, for the reason [UngatedClassChecker]'s own doc gives: a script-level
 * `private fun` called from inside `doLast { }` captures the whole script object, which the
 * configuration cache refuses to serialize.
 */
object CoverageGateNotice {
  /**
   * Says what [verificationTaskName] did and did not evaluate for [modulePath], and then runs the
   * per-class checks that decide whether saying "enforced" was true.
   *
   * [executionData] is resolved by the caller at execution time and tested with `File.exists()`,
   * mirroring Gradle's own `onlyIf` spec exactly (see this object's doc) rather than approximating
   * it: this function's whole job is to describe a decision Gradle already made, so it must ask
   * the same question Gradle asked.
   *
   * Warns rather than failing, in every state, because that is the posture of every other signal
   * in this build and because an absent `.exec` is a legitimate state — a module whose tests are
   * all `@Disabled`, or one that has none yet. What must never happen is that it is quiet.
   */
  fun report(
    modulePath: String,
    hasJvmTestSource: Boolean,
    verificationTaskName: String,
    reportTaskName: String?,
    reportXmlFile: File?,
    allFloors: List<CoverageFloor>,
    evaluatedFloors: List<CoverageFloor>,
    executionData: Collection<File>,
    deferredTo: String?,
    perClassChecksRunBy: String?,
    onGitHubActions: Boolean,
    logger: Logger,
  ) {
    if (allFloors.isEmpty()) {
      // Loud, not silent: a module simply absent from `coverageFloors` produced no signal at all
      // before this existed -- `:app` was the documented case when that was written, and nothing
      // stopped (or announced) a *future* module landing in `settings.gradle.kts` with no floor
      // and no comment explaining why. Every module has a measured floor today, `:app` included,
      // so this fires for nothing right now; it exists for the next module to arrive. Not a build
      // failure -- an ungated module is a real, sometimes-correct state.
      CoverageWarning.emit(
        logger,
        onGitHubActions,
        "COVERAGE: $modulePath has no entry in `coverageFloors` (root build.gradle.kts) -- its " +
          "branch and line coverage is unenforced in both tiers. If that is deliberate, say so " +
          "at that table -- every entry there documents the choices behind its own numbers, " +
          "including the counters it deliberately does not gate; if not, add a measured floor.",
      )
      return
    }

    val presentExecutionData = executionData.filter { it.exists() }
    if (presentExecutionData.isEmpty() && evaluatedFloors.isEmpty() && deferredTo != null &&
      !hasJvmTestSource
    ) {
      // Skipped, but this gate was owed nothing: every one of this module's floors needs
      // instrumented data, so the tier below has no rule of its own to evaluate whether execution
      // data exists or not. `:core:database` is the module that motivated this branch -- Room
      // needs the Android framework's SQLite and Robolectric is banned project-wide, so its Room
      // and DAO coverage can never come from a JVM test. [Corrected on a Task 4 re-review: this
      // comment used to claim the module "has no JVM tests at all and never will", which was true
      // when it was written and stopped being true the moment Task 2 added `KeystoreCipherTest`
      // (its cryptographic contract needs no Android framework, only Room and the DAO layer do) --
      // the module carries real JVM tests today for the code that needs no framework, and nobody
      // revisited this prose. The same false premise had propagated into `ci/mutation-probes.sh`'s
      // own header; both are fixed together.]
      //
      // Split out from the general no-data branch below deliberately. That branch says "usually
      // this means the module's tests did not run or no longer exist", which for a module in this
      // shape is both wrong and permanent: it would fire on every Tier 1 build forever. This
      // project has already ruled, when deciding how to warn about vacuous floors, that a warning
      // which fires constantly becomes noise and takes the mechanism down with it. The state is
      // still announced -- silence is never the answer here -- but it is announced as the
      // unremarkable fact it is, and it still names the gate that does the work.
      //
      // `!hasJvmTestSource` is load-bearing and was missing from the first version of this branch.
      // Without it the condition tested for *absent execution data* while the message asserted
      // *absent test sources*, so a module that HAD JVM tests and then lost them -- deleted,
      // renamed, all `@Disabled` -- got this reassuring message instead of the loud one. A review
      // reproduced exactly that by deleting `:core:designsystem`'s `ThemeTest`: it printed "the
      // expected steady state ... not a missing-test warning" and exited 0. That made the fix for
      // the twelfth instance of this project's silent-gate family into the thirteenth, which is
      // the fourth time in this codebase that a fix for one instance created the next. The test
      // and the claim must be the same question.
      CoverageWarning.emit(
        logger,
        onGitHubActions,
        "COVERAGE: $modulePath -- $verificationTaskName had nothing to evaluate: all " +
          "${allFloors.size} of its coverage floors need instrumented execution data, and this " +
          "module has no JVM tests to produce any. They are enforced by $deferredTo instead. " +
          "This is the expected steady state for a module tested only on a device, not a " +
          "missing-test warning; if this module ever gains a JVM test, its floors should be " +
          "re-measured and any that no longer need an emulator moved into this tier.",
      )
      return
    }
    if (presentExecutionData.isEmpty()) {
      // The state this whole task exists for. Nothing below can be said honestly: no rule was
      // evaluated and no report was produced, so the module's floors are simply unchecked this
      // run -- and, without this line, indistinguishable from all of them passing.
      CoverageWarning.emit(
        logger,
        onGitHubActions,
        "COVERAGE: $modulePath -- $verificationTaskName did NOT run, so none of its " +
          "${allFloors.size} coverage floors were evaluated. Gradle skipped it through the " +
          "`onlyIf(\"Any of the execution data files exists\")` its own JacocoReportBase " +
          "attaches, because every execution data file this task reads is absent. It looked for " +
          "${executionData.joinToString { it.name }.ifEmpty { "no named file" }}, and for any " +
          "`**/*.ec` under every module's build/outputs/code_coverage -- that glob contributes " +
          "no files at all when those directories are absent, so it never appears by name here. " +
          "Usually this means the module's tests did not run or no longer exist. This build " +
          "says nothing about $modulePath's coverage.",
      )
      return
    }

    // "Evaluated", never "enforced". The review found the fast gate reporting that it had
    // "enforced all 1 of its coverage floors" for a floor that matched no class and therefore
    // enforced nothing at all -- a claim stronger than the work done. What this task can honestly
    // say is that JaCoCo evaluated the rules it was given; whether each of those rules matches a
    // class carrying counters of its own kind is a separate question, answered below only where
    // [reportXmlFile] is available, and named explicitly as unanswered where it is not.
    val deferred = allFloors.size - evaluatedFloors.size
    val caveat = perClassChecksRunBy?.let {
      " Whether each of those floors actually matches a class with counters of its kind is not" +
        " checked here -- $it does that."
    }.orEmpty()
    when {
      evaluatedFloors.isEmpty() ->
        // `annotate = false`: this is the designed steady state for `:app` and
        // `:core:designsystem`, whose every floor is a Compose LINE floor only the emulator tier
        // can measure, so it would appear on every single pull request. Still `warn` in the log --
        // the point stands that this task passing says nothing about those modules -- but an
        // annotation nobody can act on trains people to ignore the ones they can.
        CoverageWarning.emit(
          logger,
          false,
          "COVERAGE: $modulePath -- $verificationTaskName evaluated 0 of its ${allFloors.size} " +
            "coverage floors: every one of them needs an emulator. They are enforced instead by " +
            "${deferredTo.orEmpty()}. This task passing says nothing about $modulePath's coverage.",
        )
      deferred > 0 ->
        logger.lifecycle(
          "COVERAGE: $modulePath -- $verificationTaskName evaluated ${evaluatedFloors.size} of " +
            "its ${allFloors.size} coverage floors; the rest are left to ${deferredTo.orEmpty()}." +
            caveat,
        )
      else ->
        logger.lifecycle(
          "COVERAGE: $modulePath -- $verificationTaskName evaluated all ${allFloors.size} of its " +
            "coverage floors.$caveat",
        )
    }

    if (reportXmlFile == null || reportTaskName == null) return
    UngatedClassChecker.warnUngatedCoverage(
      modulePath = modulePath,
      reportTaskName = reportTaskName,
      xmlFile = reportXmlFile,
      allFloors = allFloors,
      evaluatedFloors = evaluatedFloors,
      onGitHubActions = onGitHubActions,
      logger = logger,
    )
  }
}

subprojects {
  // `tasks.withType(...).configureEach { }` applies whenever a task of that type is registered —
  // before or after this line runs — so this is safe regardless of whether a given module's task
  // was auto-registered eagerly (the `java`/`kotlin.jvm` + `jacoco` plugin combination JVM modules
  // get) or lazily (`configureAndroidJacocoReport`/`configureAndroidJacocoCoverageVerification` in
  // build-logic, for Android modules); no `afterEvaluate` is needed to sequence this correctly.
  //
  // Load-bearing, not defensive boilerplate: proving `:core:model`'s floor could fail (see
  // task-7-report.md) surfaced that the JVM-auto-registered `jacocoTestCoverageVerification` task
  // does *not* itself depend on `test` in this Gradle/plugin combination — running it in isolation
  // silently reused whatever stale (or entirely absent) `.exec` data happened to already sit on
  // disk instead of forcing a fresh test run, so a coverage gate run right after a source change
  // could read pre-change data and pass regardless of what the change did. `jacocoTestReport` has
  // the identical gap for the identical reason. The Android path already avoids this
  // (`configureAndroidJacocoReport`/`configureAndroidJacocoCoverageVerification` explicitly depend
  // on `testDebugUnitTest`); this makes every module's report *and* verification task depend on
  // its own `test` lifecycle task the same way, generically, rather than trusting invocation order
  // (CI step ordering, or a developer's own command) to always happen to run tests first. Verified
  // across all six modules, not just the one (`:core:model`) the bug first surfaced in: every
  // module's `jacocoTestCoverageVerification` task graph includes its own `test` task.
  tasks.withType<JacocoReport>().configureEach { dependsOn("test") }

  // The full gate: every floor, merged JVM + instrumented execution data. Rules only — everything
  // this task used to *report* now lives in its notice task below, because an `onlyIf` can skip a
  // task's actions and did (see [CoverageGateNotice]'s own doc for the measured failure).
  tasks.withType<JacocoCoverageVerification>().configureEach {
    // The JVM-only gate is a `JacocoCoverageVerification` too, so it would otherwise be handed the
    // whole table and the merged execution data by this very block. It is configured on its own
    // terms further down, from the task this one produces.
    if (name == JVM_COVERAGE_VERIFICATION_TASK_NAME) return@configureEach

    dependsOn("test")

    val floors = coverageFloors[project.path].orEmpty()
    if (floors.isEmpty()) return@configureEach

    // Ensures a fresh XML report always exists for this task's notice to read, whatever order
    // tasks were invoked in (the CI workflow already runs "Coverage report" before "Coverage gate"
    // as separate steps, but this makes that guaranteed rather than assumed).
    dependsOn(FULL_COVERAGE_REPORT_TASK_NAME)
    // Two identical plain-command runs in a row previously reported UP-TO-DATE the second time
    // (byte-identical XML, byte-identical execution data, nothing at all had changed) and skipped
    // this task outright. The JaCoCo Ant check it runs is fast (this project's modules are small
    // today), so re-running it unconditionally costs real but negligible time in exchange for a
    // gate that cannot silently go stale between runs. Note what this does *not* buy: it has no
    // effect on the `onlyIf` Gradle's own `JacocoReportBase` attaches — see [CoverageGateNotice].
    outputs.upToDateWhen { false }

    violationRules {
      isFailOnViolation = true
      floors.forEach { floor ->
        rule {
          element = floor.element
          // Only assigned when non-empty: JaCoCo/Gradle treats an *explicitly assigned* empty
          // `includes`/`excludes` list as "match zero classes" (a vacuous, always-passing rule),
          // not as "no restriction" -- confirmed empirically while proving this rule can fail (see
          // task-7-report.md): an unconditional `includes = floor.includes` with
          // `floor.includes == emptyList()` silently evaluated over zero classes and passed at
          // *any* minimum, including 0.99 against a module measuring 0.11. Leaving the property
          // untouched (its own unset default) is what makes "no restriction" actually mean that.
          if (floor.includes.isNotEmpty()) includes = floor.includes
          if (floor.excludes.isNotEmpty()) excludes = floor.excludes
          limit {
            counter = floor.counter
            value = "COVEREDRATIO"
            minimum = floor.minimum
          }
        }
      }
    }
  }

  // Tier 1's half of the gate, plus the notice task each gate needs. Registered only where the
  // full task exists (every module applies `jacoco` through a convention plugin, but
  // `plugins.withId` keeps that a fact rather than an assumption), and derived from the full task
  // rather than restating any of it: same classes, same source dirs, the same execution data minus
  // the instrumented half, and the subset of the same floor list that
  // `isEnforceableWithoutAnEmulator` selects.
  //
  // Why a second task rather than a flag on the first: a `-P`-switched gate is one typo away from
  // silently evaluating the wrong half, and the two genuinely differ in their *inputs*, not only
  // in which rules they apply — this one must not be able to pass on execution data a developer's
  // last emulator run happened to leave on disk.
  plugins.withId("jacoco") {
    val floors = coverageFloors[project.path].orEmpty()
    val jvmFloors = floors.filter(::isEnforceableWithoutAnEmulator)
    val modulePath = project.path

    val jvmVerification = tasks.register<JacocoCoverageVerification>(JVM_COVERAGE_VERIFICATION_TASK_NAME) {
      group = "verification"
      description = "Fails if a coverage floor that needs no emulator drops below its minimum " +
        "-- the Tier 1 subset of $FULL_COVERAGE_VERIFICATION_TASK_NAME. See root build.gradle.kts."

      dependsOn("test")
      dependsOn(FULL_COVERAGE_REPORT_TASK_NAME)

      // Read here, inside the registration block, so it runs at realization time: `.get()`
      // realizes the full task, which applies the `configureEach` above to it first, so what is
      // copied below is the fully configured value rather than an empty default.
      val fullVerification =
        tasks.named(FULL_COVERAGE_VERIFICATION_TASK_NAME, JacocoCoverageVerification::class.java).get()
      classDirectories.setFrom(fullVerification.classDirectories)
      sourceDirectories.setFrom(fullVerification.sourceDirectories)
      executionData.setFrom(jvmOnly(fullVerification.executionData))

      outputs.upToDateWhen { false }

      violationRules {
        isFailOnViolation = true
        jvmFloors.forEach { floor ->
          rule {
            element = floor.element
            // See the identical lines on the full task above: an explicitly-assigned empty
            // includes/excludes means "match zero classes", not "no restriction".
            if (floor.includes.isNotEmpty()) includes = floor.includes
            if (floor.excludes.isNotEmpty()) excludes = floor.excludes
            limit {
              counter = floor.counter
              value = "COVEREDRATIO"
              minimum = floor.minimum
            }
          }
        }
      }
    }

    // One notice per gate. `finalizedBy`, not `doLast` on the gate itself: see
    // [CoverageGateNotice]'s doc for the `onlyIf` that made every `doLast` here suppressible, and
    // for the probe build that confirmed a finalizer still runs when its finalized task is
    // skipped that way.
    //
    // Both notices read the *same* report, `jacocoTestReport`, even though the two gates enforce
    // over different execution data. That is sound, not a shortcut, and the reason is narrow: the
    // only things [UngatedClassChecker] reads out of that XML are `missed + covered` totals per
    // counter, and a total is a property of the analysed *bytecode*, not of the execution data --
    // exec data moves coverage between "missed" and "covered" without changing their sum. So "does
    // this floor match any class carrying counters of its kind" and "does this class carry any
    // counters at all" have the same answer whichever tier's data produced the report, while the
    // Tier 1 *gate* keeps enforcing over `jvmOnly` data and stays independent of any emulator run.
    //
    // A dedicated JVM-only report was built first and then removed, and the reason recorded here
    // at the time was wrong, so it is worth stating what actually happened. The symptom was real:
    // in some invocation shapes a report came out with `SetupViewModel$1` at 18 instructions on
    // one line with no branches, against a class file that really has 42 instructions, two lines
    // and five branches. The cause was **not** that anything analysed the wrong bytecode -- the
    // class inputs were byte-identical across the two runs, same files, same md5, same
    // `<sessioninfo>`. It was that the two runs used different JaCoCo versions, 0.8.14 against the
    // pinned 0.8.12, and 0.8.14's Kotlin-coroutine and Compose filters simply report different
    // numbers. That is fixed at its root in `configureJacoco` (build-logic), which is why both
    // notices can now read one report; the second report task bought nothing once the analyzer
    // stopped varying. See task-8-report.md.
    fun registerNotice(
      noticeTaskName: String,
      verificationTaskName: String,
      reportTaskName: String?,
      evaluatedFloors: List<CoverageFloor>,
      deferredTo: String?,
      perClassChecksRunBy: String?,
    ) {
      val notice = tasks.register(noticeTaskName) {
        group = "verification"
        description = "Reports what $verificationTaskName evaluated, including when Gradle " +
          "skipped it for want of execution data. Never fails the build."

        // No outputs and never up-to-date: this task must execute on every invocation that asks
        // for its gate, including a configuration-cache reuse run (task execution still happens on
        // a cache hit -- the cache skips reconfiguring, not rerunning).
        outputs.upToDateWhen { false }

        // Read through `providers.environmentVariable` rather than `System.getenv` in the task
        // action: this makes the value a declared configuration-cache input, so an entry stored
        // locally is not silently reused in CI with annotations switched off. GitHub Actions sets
        // `GITHUB_ACTIONS=true` on every runner.
        val onGitHubActions = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true"
        if (reportTaskName != null) dependsOn(reportTaskName)

        val verification =
          tasks.named(verificationTaskName, JacocoCoverageVerification::class.java).get()
        // Captured as the live FileCollection, resolved inside `doLast`: the whole point is to ask
        // the same question at the same moment Gradle's own `onlyIf` asked it.
        val gatedExecutionData = verification.executionData
        // A plain `File`, resolved eagerly here. `JacocoReport.reports.xml.outputLocation` is a
        // `Report` property, not a task output property Gradle's dependency/serialization
        // machinery can associate back to its producer: a `TaskProvider` `.get()`-resolved inside
        // `doLast` hit the deprecated "Task.project at execution time" warning, and a
        // `.flatMap { it.reports.xml.outputLocation }` `Provider` failed under
        // `--configuration-cache` with "error writing value of type 'FlatMapProvider'". Resolving
        // it now yields something trivially serializable.
        val reportXmlFile: File? = reportTaskName?.let {
          tasks.named(it, JacocoReport::class.java).get().reports.xml.outputLocation.get().asFile
        }

        // Resolved eagerly at configuration time, like `reportXmlFile` above and for the same
        // serialization reason. This is what separates "this module never had JVM tests" from
        // "this module's JVM tests just vanished" -- see the quiet branch in
        // `CoverageGateNotice.report`, which a review found could not tell those apart.
        val hasJvmTestSource = projectDir.resolve("src/test").isDirectory

        doLast {
          CoverageGateNotice.report(
            modulePath = modulePath,
            hasJvmTestSource = hasJvmTestSource,
            verificationTaskName = verificationTaskName,
            reportTaskName = reportTaskName,
            reportXmlFile = reportXmlFile,
            allFloors = floors,
            evaluatedFloors = evaluatedFloors,
            executionData = gatedExecutionData.files,
            deferredTo = deferredTo,
            perClassChecksRunBy = perClassChecksRunBy,
            onGitHubActions = onGitHubActions,
            logger = logger,
          )
        }
      }
      // `tasks.matching { }.configureEach`, not `tasks.named(verificationTaskName)`: this whole
      // block runs from `plugins.withId("jacoco")`, i.e. while the jacoco plugin is being applied,
      // and for an Android module `configureAndroidJacocoCoverageVerification` has not registered
      // the full gate yet at that point -- `tasks.named` threw "Task with name
      // 'jacocoTestCoverageVerification' not found in project ':app'" outright. A `matching`
      // collection applies to a task registered before *or* after this line, the same reason
      // `Jacoco.kt` and the `configureEach` above use the lazy form.
      tasks.matching { it.name == verificationTaskName }.configureEach { finalizedBy(notice) }
    }

    registerNotice(
      noticeTaskName = FULL_COVERAGE_NOTICE_TASK_NAME,
      verificationTaskName = FULL_COVERAGE_VERIFICATION_TASK_NAME,
      reportTaskName = FULL_COVERAGE_REPORT_TASK_NAME,
      // The full gate evaluates the whole table, so nothing is deferred and `deferredTo` is
      // unreachable rather than merely unused.
      evaluatedFloors = floors,
      deferredTo = null,
      // This is the tier that runs the per-class checks, so it has no caveat to add.
      perClassChecksRunBy = null,
    )
    registerNotice(
      noticeTaskName = JVM_COVERAGE_NOTICE_TASK_NAME,
      verificationTaskName = JVM_COVERAGE_VERIFICATION_TASK_NAME,
      // Reads the same report the full gate's notice does, and runs the same two per-class
      // checks. Both tiers, deliberately: `warnVacuousFloors` is exactly the check that detects a
      // floor which cannot fail at any minimum, and the one time this build had such a floor it
      // was in the *Tier 1* subset -- `:feature:setup`'s `SetupViewModel*1`/`*2` BRANCH floor,
      // which passed Tier 1 at a minimum of 0.99 while Tier 2 failed it at 0.60, because Tier 1
      // was silently analysing with an unpinned JaCoCo (see `configureJacoco` in build-logic).
      // The check was switched off on the only tier that had the defect.
      //
      // A previous round wired this to `null` on the grounds that pulling `jacocoTestReport` into
      // a Tier 1 task graph made it "analyse bytecode that does not match the class files it was
      // handed". That was a misdiagnosis: the bytecode was byte-identical (same 16 files, same
      // md5, same `<sessioninfo>`) and the difference was the analyzer version, 0.8.14 versus the
      // pinned 0.8.12, resolved differently depending on the task graph. With the pin actually
      // binding, this report is now byte-for-byte the same numbers in either invocation shape --
      // re-tested, `SetupViewModel$1` 37/42 INSTRUCTION, 3/5 BRANCH, 2/2 LINE via both
      // `jacocoJvmCoverageVerification` and `jacocoTestReport`.
      //
      // Sound despite the two tiers gating on different execution data, for a reason that is
      // narrow and worth stating: the only figures either check reads are `missed + covered`
      // totals, and a total is a property of the analysed bytecode, not of the execution data --
      // exec data moves coverage between "missed" and "covered" without changing their sum. The
      // Tier 1 *gate* still enforces over `jvmOnly` data and stays independent of any emulator run.
      reportTaskName = FULL_COVERAGE_REPORT_TASK_NAME,
      evaluatedFloors = jvmFloors,
      deferredTo = "`$FULL_COVERAGE_VERIFICATION_TASK_NAME`, which needs the instrumented " +
        "execution data only the emulator journey produces (.forgejo/workflows/e2e.yml)",
      // Runs the per-class checks itself now, so it has no caveat to add either.
      perClassChecksRunBy = null,
    )

    // Into `check`, unlike the full task, which cannot run without a device. This is what makes
    // the fast floors enforced by a plain `./gradlew build` rather than only by a CI step -- the
    // gap the review found when `check --dry-run` listed no jacoco task at all.
    tasks.named("check").configure { dependsOn(jvmVerification) }
  }
}

// `:core:network`'s `LiveNavidromeTest` and `:core:cast`'s `LiveNavidromeProxyTest` need a real
// Navidrome container listening on
// localhost:4533 (see ci/navidrome.compose.yml, ci/configure-libraries.sh) — not true for a plain
// `./gradlew test` in a developer's inner loop, nor for the other steps of the CI
// job. `Testing.kt`'s `configureJUnit5` already excludes anything tagged
// `"live"` from every ordinary `Test` task project-wide; this is the one task that does the
// opposite — includes *only* `"live"`-tagged tests — and it is registered for exactly the
// modules that have such a test. Registered here, not in
// `core/network/build.gradle.kts`: every module build file contains only `plugins {}` and
// `dependencies {}` (`ConventionTest` enforces it), so a one-off task like this belongs at the
// root, next to the coverage floor table it is policy alongside, not mechanism inside
// build-logic (nothing here is reusable machinery a second module would ever need).
//
// A list rather than one `project(...)` block: `:core:cast` joined in Plan 6 Task 6. Both are
// `nitrosonic.jvm.library` modules, so both have a plain `test` source set with a runtime classpath —
// which is the same fact that makes `:core:cast` a JVM module in the first place.
//
// `LIVE_NAVIDROME_TEST_TASK_NAME` (`Testing.kt`) is the shared constant that keeps this task's own
// name and `configureJUnit5`'s carve-out for it from drifting apart — see that constant's own doc
// for the exact failure a plain string literal on each side already caused once.
listOf(":core:network", ":core:cast").forEach { livePath ->
  project(livePath) {
    // `afterEvaluate`, not a bare `project(...) { }` body: this root script's own evaluation runs
    // before `:core:network`'s build.gradle.kts applies `nitrosonic.jvm.library` (the plugin that
    // creates the `SourceSetContainer` extension `the<SourceSetContainer>()` below reads) —
    // confirmed empirically: without `afterEvaluate`, this failed project configuration outright
    // with "Extension of type 'SourceSetContainer' does not exist", because `project(path) { }`
    // configures its target eagerly, as part of *this* script's own evaluation, not deferred until
    // the target project's own build script has run.
    afterEvaluate {
      // Captured *here*, at the `afterEvaluate` level, not inside `tasks.register<Test>(...) { }`
      // below: `the<T>()` resolves against its receiver's own extensions, and a `Task` is itself
      // `ExtensionAware` (that is how `JacocoTaskExtension` gets attached to it) — calling
      // `the<SourceSetContainer>()` *inside* the task's configuration lambda resolves it against
      // that lambda's implicit receiver, the task, not this project, and fails the same way (also
      // confirmed empirically: the task's own registered extensions at that point were exactly
      // `[ExtraPropertiesExtension, JacocoTaskExtension]` — never `SourceSetContainer` — because a
      // `Test` task has no such extension of its own; only the project does).
      val testSourceSet = the<SourceSetContainer>()["test"]

      tasks.register<Test>(LIVE_NAVIDROME_TEST_TASK_NAME) {
        group = "verification"
        description = "Runs the \"live\"-tagged tests in $livePath (and only those) against a " +
          "real Navidrome container on localhost:4533 -- see ci/navidrome.compose.yml. Run by the " +
          "job in .forgejo/workflows/pr.yml, after that job starts the container " +
          "and runs ci/configure-libraries.sh."

        testClassesDirs = testSourceSet.output.classesDirs
        classpath = testSourceSet.runtimeClasspath

        useJUnitPlatform {
          includeTags("live")
        }

        // The eleventh silent gate, and the one guarding the claim the spec singles out ("anything
        // whose subject is Navidrome's behaviour is tested against a pinned Navidrome container").
        // Without this the gate passes with **no Navidrome at all**. Measured, container stopped and
        // port dead:
        //
        //     ./gradlew :core:network:liveNavidromeTest                 -> UP-TO-DATE, BUILD SUCCESSFUL
        //     (delete this task's outputs) ... --build-cache            -> FROM-CACHE, BUILD SUCCESSFUL
        //
        // The second is the CI-reachable one: `gradle.properties` sets `org.gradle.caching=true`,
        // `gradle/actions/setup-gradle@v6` restores the Gradle user home (which holds
        // `caches/build-cache-1`) between runs, and `Test` is a `@CacheableTask` -- so any later run
        // whose `:core:network` inputs are unchanged (a docs-only PR, a workflow-only PR, a re-run of
        // a flaked job) restores this task and never opens a socket, while `Start Navidrome` and
        // `Configure libraries` above it become decoration.
        //
        // A task whose *whole subject* is a live server has no legitimate up-to-date or cached
        // answer: the inputs Gradle hashes say nothing about whether the container is running or what
        // it contains. So this task always executes. Verified after adding this line, container still
        // stopped: `3 tests completed, 3 failed`, BUILD FAILED, under both invocations above.
        //
        // Not the same case as the `onlyIf` caveat on the JaCoCo tasks elsewhere in this file: this
        // is a plain `Test` task with no `onlyIf`, so nothing short-circuits its actions.
        //
        // `cacheIf { false }` as well as `upToDateWhen { false }`, rather than trusting one to imply
        // the other -- they are separate decisions in Gradle (is this task up to date; may its result
        // be stored/loaded) and the failure this closes came from the second one.
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
      }
    }
  }
}

// `:app`'s `ConventionTest` guards the build by *reading files* — every module build file, every
// build-logic source, the version catalogue, `.forgejo/workflows/e2e.yml` and
// `ci/prepare-emulator.sh`. None of those are inputs of the task that runs it, so Gradle had no
// reason to re-run it when one of them changed: editing a workflow and running
// `./gradlew :app:testDebugUnitTest --tests '*ConventionTest*'` reported UP-TO-DATE and passed,
// with the injected violation still in the file. Confirmed by injection, twice, before this block
// existed — which makes it the same shape of defect as a coverage floor that cannot fail, and the
// reason a convention rule that scans a file must declare that file.
//
// Registered here, not in `app/build.gradle.kts`: every module build file contains only
// `plugins {}` and `dependencies {}` (`ConventionTest` itself enforces that), so a one-off like
// this belongs at the root alongside the `liveNavidromeTest` registration above.
//
// The patterns deliberately mirror what `ConventionTest` actually walks. If a future rule there
// starts reading something outside this set, it will silently stop being re-run — so extend this
// list in the same commit.
//
// `tasks.withType<Test>().configureEach` with a name check, not `afterEvaluate { tasks.named(...) }`:
// AGP registers `testDebugUnitTest` from its own variant callbacks, which run *after* this
// project's `afterEvaluate` — that spelling failed outright with "Task with name
// 'testDebugUnitTest' not found in project ':app'". `configureEach` applies to a task registered
// before or after this line, the same reason `Jacoco.kt` and the `subprojects` block above use it.
project(":app") {
  tasks.withType<Test>().configureEach {
    if (name == "testDebugUnitTest") {
      val scannedByConventionTest = rootProject.fileTree(rootProject.projectDir) {
        include("**/build.gradle.kts")
        // Read by ConventionTest's `every Gradle project has a coverage floor` rule, which
        // compares settings.gradle.kts's includes against coverageFloors's keys. Nothing else in
        // this fileTree matches it -- `**/build.gradle.kts` does not.
        include("settings.gradle.kts")
        include("build-logic/**/*.kt")
        include("build-logic/**/*.kts")
        include("gradle/libs.versions.toml")
        include(".forgejo/workflows/*.yml")
        include(".github/workflows/*.yml")
        include("ci/*.sh")
        exclude("**/build/**")
        exclude("**/.git/**")
        exclude("**/.gradle/**")
      }
      inputs.files(scannedByConventionTest)
        .withPropertyName("filesScannedByConventionTest")
        // RELATIVE, not ABSOLUTE: the content and repository-relative path are what the rules
        // assert on, so a checkout at a different absolute path must still hit the build cache.
        .withPathSensitivity(PathSensitivity.RELATIVE)
    }
  }
}

// ------------------------------------------------------------------------------------------------
// The resolved-classpath mock guard.
//
// `plan-2-inherited.md` item 3, and `ConventionTest`'s own note asking for it. That test bans mock
// frameworks by scanning *declared* names in the catalogue, module build files and build-logic
// sources -- which cannot catch one arriving transitively, and this plan adds Room, DataStore,
// Coil, Hilt-navigation and their transitive graphs, exactly when "declared" and "resolved" stop
// being the same set. Two guards, deliberately: the textual one runs in seconds with no
// resolution, this one is the real answer.
// ------------------------------------------------------------------------------------------------

/**
 * Every mock framework this project bans, by Maven group. Groups rather than artifact names
 * because a framework's artifact set changes between versions while its group does not, and
 * because a group match cannot be defeated by a rename.
 *
 * `org.objenesis` is on the list although it is not itself a mock framework: it is the
 * instantiation engine every JVM mocking library depends on, so its presence on a test runtime
 * classpath means one of them arrived, whatever it is called.
 *
 * **`ConventionTest`'s `no mock framework is declared in any build file or convention plugin`
 * scans this file too, and would fail on the literals below.** It carves out this one declaration
 * by name and, in the same rule, asserts that every name *it* bans is covered by a group here --
 * so the carve-out cannot quietly become a hole, and the two guards cannot drift apart. See that
 * test.
 */
val BANNED_MOCK_GROUPS = listOf(
  "org.mockito",
  "io.mockk",
  "org.easymock",
  "org.powermock",
  "dev.mokkery",
  "io.mockative",
  "org.jmockit",
  "org.objenesis",
)

/**
 * Which resolvable configurations actually reach a test JVM or a test APK, **matched rather than
 * listed** -- and that is a correction this task measured, not a preference.
 *
 * The brief named three literals: `testRuntimeClasspath`, `testDebugRuntimeClasspath` and
 * `androidTestDebugRuntimeClasspath`. Only the first exists in this build. Every Android module
 * calls them `debugUnitTestRuntimeClasspath` and `debugAndroidTestRuntimeClasspath` -- printed
 * from the build itself, per project:
 *
 *     :app, :core:database, :core:designsystem, :feature:setup, :feature:library
 *         -> [debugAndroidTestRuntimeClasspath, debugRuntimeClasspath,
 *             debugUnitTestRuntimeClasspath, releaseRuntimeClasspath]
 *     :core:model, :core:network, :core:testing
 *         -> [runtimeClasspath, testRuntimeClasspath]
 *
 * So the literal list covered **three of eight modules and none of the Android ones** -- including
 * `:app`, whose `debugUnitTestRuntimeClasspath` `ConventionTest`'s own comment already records as
 * resolving 141 artifacts. Combined with the brief's `if (resolvedByConfiguration.isEmpty())
 * return@afterEvaluate`, the guard would simply not have been registered for those five projects:
 * `./gradlew verifyNoMockFrameworks` would have reported success having inspected the three
 * modules least likely to acquire a transitive mock, which is a guard reporting safety it did not
 * measure.
 *
 * A pattern rather than a longer list because the failure above was a *name* failure: any
 * configuration that both mentions a test and is a runtime classpath is in scope, whatever a
 * future AGP calls it, and a pattern that stops matching in a project still fails loudly through
 * [MockFrameworkChecker]'s empty-input branch rather than silently shrinking the guard.
 * `debugRuntimeClasspath`/`releaseRuntimeClasspath`/`runtimeClasspath` are deliberately excluded:
 * a mock framework on a *production* classpath is a different (worse) problem and one
 * `ConventionTest`'s declared-name scan already covers.
 */
val MOCK_GUARD_CONFIGURATION_PATTERN = Regex("^.*[Tt]est.*RuntimeClasspath$")

/** The name of the guard task, so the workflow step and `ConventionTest` can name the same string. */
val MOCK_GUARD_TASK_NAME = "verifyNoMockFrameworks"

object MockFrameworkChecker {
  /**
   * Fails when any [banned] group appears in [resolved], and **also** fails when [resolved] is
   * empty. The second half is the point: a check that cannot report its own subject's absence is
   * not a check, and a guard that silently inspects zero classpaths reads exactly like a guard
   * that found nothing wrong.
   */
  fun check(projectPath: String, resolved: Map<String, List<String>>, banned: List<String>) {
    if (resolved.isEmpty()) {
      throw GradleException(
        "$projectPath: verifyNoMockFrameworks resolved no classpaths at all. Either this project " +
          "has no test configuration (in which case it should not have this task) or the names " +
          "MOCK_GUARD_CONFIGURATION_PATTERN matches have drifted. A guard that inspects " +
          "nothing passes for the wrong reason.",
      )
    }
    val offenders = resolved.flatMap { (configuration, artifacts) ->
      artifacts.filter { artifact -> banned.any { artifact.startsWith("$it:") } }
        .map { "$configuration -> $it" }
    }
    if (offenders.isNotEmpty()) {
      throw GradleException(
        "$projectPath: a mock framework reached a test classpath: $offenders. This project uses " +
          "hand-written fakes only (see the spec's testing section); a test satisfied by a mock " +
          "returning what it was told returns no information.",
      )
    }
  }
}

subprojects {
  // `afterEvaluate`, because a project's configurations do not exist until its own build script
  // and its plugins have run -- the same reason the `liveNavidromeTest` registration above uses it.
  afterEvaluate {
    // `:core` and `:feature` are container projects: `settings.gradle.kts` includes `:core:model`
    // and friends, which brings their parents into the build with no plugins, no configurations
    // and no `check` task. That -- not "a module with no tests" -- is the only legitimate reason
    // to skip, and it is tested by asking for the thing this guard actually attaches to rather
    // than by name-matching a path. Confirmed by running it the other way first: with no condition
    // at all the build died with "Task with name 'check' not found in project ':core'".
    if (tasks.findByName("check") == null) return@afterEvaluate

    val modulePath = path
    val banned = BANNED_MOCK_GROUPS

    val guard = tasks.register(MOCK_GUARD_TASK_NAME) {
      group = "verification"
      description = "Fails if any mock framework is on a resolved test runtime classpath."

      // **Read here, inside the task's own configuration block, not in `afterEvaluate` above.**
      // `tasks.register` is lazy, so this runs when the task is realized -- after AGP's variant
      // callbacks have created `debugUnitTestRuntimeClasspath` and
      // `debugAndroidTestRuntimeClasspath`. Read one level out, in `afterEvaluate`, and every
      // Android module reports an entirely empty container: measured, printed per project,
      // `:app -> []`, `:core:database -> []`, `:core:designsystem -> []`, `:feature:library -> []`,
      // `:feature:setup -> []`, against `[runtimeClasspath, testRuntimeClasspath]` for the three
      // JVM modules. With the brief's early return on an empty result that is a guard which
      // quietly stops existing for five of eight projects while `./gradlew verifyNoMockFrameworks`
      // still says BUILD SUCCESSFUL.
      val inputs = configurations
        .filter { it.isCanBeResolved && MOCK_GUARD_CONFIGURATION_PATTERN.matches(it.name) }
        .sortedBy { it.name }
        .map { configuration ->
          // A lazy Provider captured at configuration time, never a live Configuration read inside
          // the task action: this is the pattern `Jacoco.kt`'s agent assertion already uses, and it
          // is what keeps the configuration cache able to serialize this task.
          //
          // The **resolution result**, not `incoming.artifacts.resolvedArtifacts`, which the brief
          // used. Artifacts are files, so asking for them makes this guard build every project
          // dependency first -- and asking for them from a task action fails outright:
          // `:core:network:verifyNoMockFrameworks` died with "Querying the mapped value of
          // provider(java.util.Set) before task ':core:model:jar' has completed is not supported".
          // A guard on *which components are on the graph* needs the graph, not the jars.
          configuration.name to configuration.incoming.resolutionResult.rootComponent.map { root ->
            val seen = LinkedHashSet<String>()
            val queue = ArrayDeque<ResolvedComponentResult>()
            queue.add(root)
            while (queue.isNotEmpty()) {
              val component = queue.removeFirst()
              if (!seen.add(component.id.displayName)) continue
              component.dependencies.filterIsInstance<ResolvedDependencyResult>()
                .forEach { queue.add(it.selected) }
            }
            seen.toList()
          }
        }

      doLast {
        MockFrameworkChecker.check(modulePath, inputs.associate { it.first to it.second.get() }, banned)
      }
    }
    tasks.named("check") { dependsOn(guard) }
  }
}

/**
 * `build-logic`'s own JVM tests, wired into the root build's `check`.
 *
 * `build-logic` is a **separate Gradle build** (`pluginManagement { includeBuild("build-logic") }`
 * in settings.gradle.kts), so its tasks are invisible to `./gradlew check` and to every CI job:
 * nothing in `.github/workflows/` names them, and nothing would. That is not a detail -- until
 * Plan 3 Task 5's review round, `build-logic` had no test source set at all, and the two security
 * gates it contains (`VerifyMergedManifestTask`, `VerifyNoDestructiveMigrationTask`) had their
 * *behaviour* verified nowhere. Adding a test that nothing runs would have been the same defect
 * with a longer changelog.
 *
 * `gradle.includedBuild(..).task(..)` is the supported way to depend across that boundary. Named
 * from the root's own `check` rather than added to a CI step, for the reason every other gate in
 * this file is: a check that has to be remembered is a check that stops running.
 */
tasks.named("check") {
  dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
}
