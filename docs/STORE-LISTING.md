# Google Play store listing — Nitrosonic

Everything a human needs in front of them to fill in Play Console's **Main store listing** page,
plus the inventory of graphics and who or what produces each one.

**Every capability this copy claims is one a user of the shipped app can actually reach.** That is
not a promise, it is checked: `StoreListingTest` (JVM tier, runs on every `./gradlew check`) holds
each claim below against the file that implements it, and separately refuses a description that
names any of the capabilities this build does **not** have — the list under
[Not in this version](#not-in-this-version) is the same list the gate bans from the paragraphs above
it. See that test for what each rule can be made to fail on.

Re-read Play's own current requirements before the first upload. Field limits and asset sizes here
were correct when this file was written and Play changes them without notice; a stale requirement is
worse than an unknown one.

---

## Listing text

### App name (Play limit: 30 characters)

```text
Nitrosonic: Music & Audiobooks
```

### Short description (Play limit: 80 characters)

```text
Music and audiobooks from the Navidrome or Subsonic server you run yourself.
```

### Full description (Play limit: 4000 characters)

```text
Nitrosonic plays the music and audiobooks that are already on your own server.

It is a client, not a service: no catalogue, no account, no subscription. It plays what is on the
Navidrome — or any Subsonic / OpenSubsonic — server you run. If you have none, start at
navidrome.org.

MUSIC AND AUDIOBOOKS, KEPT APART

Tell Nitrosonic once which of your server's libraries hold music and which hold audiobooks. After that,
Shuffle means "shuffle this library" — shuffling music can never pull an audiobook into it.

BROWSING THAT DOES NOT WAIT FOR THE NETWORK

Your library is mirrored onto the phone, so browsing and searching are immediate. Sort albums by
name, artist, or what was added or played last. An artist's page has everything of theirs.

THUMBS THAT STEER THE SHUFFLE

Thumb a track down and shuffle never offers it again; thumb one up and it comes round twice as
often, and joins a playlist named for you on your server.

MADE FOR LISTENING WITH THE SCREEN OFF

- Media notification and lock-screen controls
- Headset and Bluetooth buttons; pauses when your headphones come out
- Quiets for navigation prompts, pauses for calls
- Albums play through without gaps
- Volume levelling from your files' ReplayGain tags
- The seek bar works even on formats your server re-encodes on the fly
- A sleep timer that fades down and pauses, by the clock or at the end of the chapter or song;
  shake the phone for five more minutes

AUDIOBOOKS ARE A DIFFERENT INSTRUMENT

A book opens in its own player. Next and Previous move a chapter at a time, and there is a
chapter list. Every book comes back to the right position, across days of music in between,
winding back a little in proportion to how long you were away. Each book keeps its own speed,
0.5x to 3.0x, and its own silence skipping.

IN THE CAR

Nitrosonic is an Android Auto media app: Continue, Books, Albums, Artists and playlists, with how
much of each book is left. "Hey Google, play <a title> on Nitrosonic" works with the app closed.

ON YOUR SPEAKERS

Send music or a book to a Sonos speaker or any DLNA/UPnP renderer. By default the audio is relayed
through your phone, so the speaker never gets your server's password. Books play at normal speed.

PLAYLISTS, ALSO WHEN THERE IS NO SIGNAL

Make and change playlists on the phone; they live on your server. Keep a playlist on the phone
and it plays with no connection at all. Songs you play often are kept too. Signing out removes both.

WAVES: BINAURAL BEATS, MADE ON THE PHONE

A different tone in each ear, under your music or alone. Steady tones (meditate,
focus, concentrate, creative, sleep, deep sleep) and programs, like a power nap. Edit any of them.
Good night: soft waves to breathe with, then silence, also on a speaker, when your story ends.
Others need headphones. Binaural beats may help you relax; their
effects on sleep and focus are not proven.

ASK FOR WHAT IS NOT THERE YET

If you run Lidarr or Bindery, Nitrosonic talks to them: search both at once, ask for an album or an
audiobook, and watch it turn up in your library. Each needs an https address — it will not send
an API key over plain http.

WHAT YOU LISTEN TO STAYS YOURS

- No account, no sign-up, no telemetry, no analytics, no ads, no crash reporting
- The only computer Nitrosonic talks to is the server whose address you typed in
- It never reports back what you played. The Subsonic protocol has endpoints for that; Nitrosonic
  does not call them
- Where you are in each book is written to your phone and uploaded nowhere
- Your server password is sealed with an Android Keystore key and kept out of device backups
- Free software, MIT licence, whole source public

NOT IN THIS VERSION

There is no Chromecast support, no Wear OS app, and no Material You.
Nothing you listen to is ever scrobbled back to your server, and that is a promise, not a gap.

Needs Android 8.0 or newer and a server you can reach from your phone.
Source, issue tracker and privacy policy: github.com/helios57/nitrosonic
```

---

## The rest of the Main store listing page

| Field | Value | Who supplies it |
|---|---|---|
| App or game | App | — |
| Category | Music & Audio | — |
| Tags | Music player, Audiobooks | — |
| Email address | *(an address the developer monitors)* | **account holder** |
| Website | `https://github.com/helios57/nitrosonic` | — |
| Phone / external marketing | leave empty | — |
| Privacy policy URL | a public URL serving `docs/PRIVACY.md` | **account holder** — see below |
| Data safety declaration | the answers in `docs/PLAY-DATA-SAFETY.md` | **account holder** |
| Content rating questionnaire | answer it honestly; Nitrosonic has no user-generated content, no ads and no in-app purchases | **account holder** |
| Target audience | 13+; Nitrosonic is not directed at children (`docs/PRIVACY.md`) | **account holder** |
| Ads | contains no ads | — |

`docs/PRIVACY.md` is the policy text; Play needs it at a **URL**, which this repository cannot
provide. The cheapest honest option is GitHub Pages over this repository, so the policy and the code
it describes stay in one history.

---

## Graphics

### Fixed-size assets

Play mandates these two sizes exactly, and rejects the upload rather than the listing when they are
wrong. `StoreListingTest` reads each file's own PNG header and checks it against this table.

| Asset | File | Pixels | Produced by |
|---|---|---|---|
| App icon | `app/src/main/ic_launcher-playstore.png` | 512x512 | `ci/generate-launcher-icon.py` |
| Feature graphic | `play/feature-graphic.png` | 1024x500 | by hand, from `art/icon/foreground.svg`, see below |

The icon is drawn in `art/icon/` as three SVG layers, and the script makes every launcher file from
them. The feature graphic is the same mark beside the name, delivered as a finished picture: after a
change to the icon it has to be drawn again. Its lettering is Archivo, under the SIL Open Font License.

### Phone screenshots

Taken from the real app on the real emulator against a real Navidrome by
**`ci/store-screenshots.sh`**, and re-taken by re-running it. Play accepts 2 to 8; it displays them
in the order they are uploaded, which is why they are numbered.

| File | What it shows |
|---|---|
| `01-connect-to-your-own-server.png` | The first screen: server URL, username, password. The whole premise, stated before anything else. |
| `02-choose-what-each-library-is-for.png` | The connected server's real libraries, each being tagged Music or Audiobooks. |
| `03-browse-your-music.png` | The music library: search, shuffle, refresh, and albums with cover art. |
| `04-browse-your-audiobooks.png` | The same screen switched to the audiobook library — the two are separate places. |
| `05-shuffle-only-this-library.png` | A shuffle that drew only from the music library. |
| `06-now-playing.png` | The player: artwork, title, artist, album, seek bar, transport. |
| `07-what-is-playing-follows-you.png` | The mini player over the library, so what is playing is one tap away from anywhere. |

The names come from `StoreScreenshotsTest`'s own `capture(...)` calls. `StoreListingTest` holds
those, this table and the committed files against each other, so a screenshot added, renamed or
deleted fails `check` until all three agree.

**These screenshots are of a made-up library.** `ci/showcase-library.py` invents the artists and
titles and draws the covers, so nothing private and nobody else's artwork is published. Without
arguments the script photographs the CI library instead, whose "Test Album" reads like an unfinished
app. To take them again, serve the made-up library from a throwaway Navidrome (never the shared one),
with the first library named Music and a second one named Audiobooks, and then:

```bash
adb reverse tcp:14534 tcp:14534
NITROSONIC_SCREENSHOT_PASSWORD='…' ci/store-screenshots.sh \
  --server http://localhost:14534 --user admin
```

The screenshots show `https://music.example.com` and `alice` on the setup screen no matter which
server the journey actually connects to — see `StoreScreenshotsTest`'s own note on why, and note
that the password field is masked in every frame either way.

### Still to supply

| Asset | Required? | Why this repository cannot produce it |
|---|---|---|
| Android Auto screenshots | **Yes, because this app declares Android Auto.** Play's Auto listing has its own screenshot slot and its own review checklist. | An Auto screenshot needs the Desktop Head Unit or a real head unit, which needs the Android Auto app and Play services — neither is on this emulator. |
| 7-inch and 10-inch tablet screenshots | Optional, but Play marks the listing as not optimised for large screens without them | Needs a tablet AVD; `ci/store-screenshots.sh` would take them unchanged against one, and the output directory would need a second folder. |
| Promo video (YouTube URL) | Optional | Not something a build produces. |
| Wear OS screenshots | Not applicable — **no watch artifact ships**, so there is no Wear listing to illustrate. See the form-factor table below. | — |
| Android TV banner and screenshots | Not applicable — no TV support is declared | See the form-factor table below. |

---

## Form factors

Each row's answer is held against the tree by `StoreListingTest`, so declaring a surface in the build
without declaring it here (or the reverse) fails `check`.

| Form factor | Declared? | What decides it |
|---|---|---|
| Phone | Yes | the application module itself |
| Android Auto | Yes | `androidAuto = true` in `app/build.gradle.kts` |
| Wear OS | No | no watch module exists, no watch artifact is built or signed by `.github/workflows/release.yml`, and `:app` declares no `wearApp(...)` |
| Android TV | No | no `android.software.leanback` in any source manifest |

Declaring Android Auto is not free: it opens a separate review surface with its own quality
checklist and its own rejection path. Plan 8 Task 10 owns walking that checklist.

**Wear OS is the row most likely to be got wrong, so read what decides it.** This repository used
to contain a `:wear` application module and a `:core:watchlink` sync engine. Both were **deleted**:
a paired watch controls Nitrosonic through the phone's **`MediaSession`** — a system component on the
watch republishes the phone's active session locally and draws its transport actions and metadata,
authorised by notification-listener access on the phone — and that is a platform feature needing no
watch app, no Data Layer and no Play services. (An earlier version of this paragraph credited Wear
OS *notification bridging*; that is not the mechanism, and Nitrosonic's media notification is ongoing,
which is not bridged at all. It also claimed Symfonium ships no watch APK, which is false — it has
one since v2.0.0. Needing no watch app is a fact about this build, not a rule other apps follow.)

So the answer is **No**, and it is now No for the simplest possible reason: there is no watch
module, nothing declares `wearApp(...)`, and `.github/workflows/release.yml` assembles and signs
`:app` and only `:app`. Declaring the Wear form factor pulls in its own review checklist and its own
rejection path, and this app has no watch artifact to put through it.

Note what is deliberately NOT claimed here. Controlling playback from a watch very likely works
today — `ConventionTest`'s `nothing marks a notification local-only, which would stop a watch
controlling playback` protects the one flag that would switch it off, and
`NitroPlaybackServiceTest.theSessionOffersTheTransportCommandsALockScreenNeeds` pins the command set
such a controller needs. It is not claimed because nobody has yet run it against a physical paired
watch, and no emulator pair fakes that. Verify it on real hardware before adding the claim.

---

## Claims, and where each one is implemented

The gate over this table checks that each named file still exists and still contains the named
symbol. It is deliberately a weak check of a strong discipline: it cannot tell you the copy is
*true*, but it does mean a claim outlives the code it rests on for exactly zero commits.

| Claim | File | Must contain |
|---|---|---|
| Connects to a Navidrome / Subsonic server you name | `feature/setup/src/main/kotlin/io/github/helios57/nitrosonic/setup/SetupViewModel.kt` | `class SetupViewModel` |
| Each library is tagged Music or Audiobooks | `core/model/src/main/kotlin/io/github/helios57/nitrosonic/model/LibraryRole.kt` | `AUDIOBOOKS` |
| Shuffle is scoped to one library, and out-of-scope tracks are dropped and reported | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/ShuffleRepository.kt` | `class ShuffleRepository` |
| Browsing and searching read a local mirror, not the network | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/dao/BrowseDao.kt` | `LIKE` |
| Albums sort by name, artist, date added or last played | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/AlbumSort.kt` | `RECENTLY_PLAYED` |
| An artist has a page with everything of theirs | `feature/library/src/main/kotlin/io/github/helios57/nitrosonic/library/ArtistScreen.kt` | `fun ArtistScreen` |
| Playlists are made, filled, renamed and deleted on the phone, and live on the server | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/PlaylistRepository.kt` | `renamePlaylist` |
| Album art | `feature/library/src/main/kotlin/io/github/helios57/nitrosonic/library/CoverArt.kt` | `CoverArtImage` |
| Refresh pulls server-side changes on demand | `feature/library/src/main/kotlin/io/github/helios57/nitrosonic/library/LibraryScreen.kt` | `Refresh library` |
| Media notification and lock-screen controls | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/PlaybackNotification.kt` | `NOTIFICATION_ID` |
| Pauses when headphones are unplugged | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/NitroPlayerFactory.kt` | `setHandleAudioBecomingNoisy` |
| Ducks for navigation prompts, pauses for calls | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/PlaybackAudioAttributes.kt` | `USAGE_MEDIA` |
| Gapless playback | `core/media/src/androidTest/kotlin/io/github/helios57/nitrosonic/media/GaplessTest.kt` | `class GaplessTest` |
| Volume levelling from ReplayGain tags, automatically | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/ReplayGainController.kt` | `class ReplayGainController` |
| Seeking works on a re-encoded stream | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/TranscodeSeek.kt` | `TranscodeSeek` |
| Android Auto browse tree: Continue, Books, Albums, Artists | `core/model/src/main/kotlin/io/github/helios57/nitrosonic/model/browse/BrowseTree.kt` | `Continue` |
| Playlists in the car, above the albums | `core/model/src/main/kotlin/io/github/helios57/nitrosonic/model/browse/BrowseTree.kt` | `playlistsFolder` |
| Books show how much is left and resume in the right part | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/AudiobookRepository.kt` | `resumeFileId` |
| One tap shuffles a library in the car | `core/model/src/main/kotlin/io/github/helios57/nitrosonic/model/browse/BrowseTree.kt` | `Shuffle ` |
| "Play … on Nitrosonic" works with the app closed | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/NitroPlaybackService.kt` | `playFromSearch` |
| No analytics, advertising or crash reporting dependency | `gradle/libs.versions.toml` | `[libraries]` |
| Listening history is never sent to the server | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/ProgressWriter.kt` | `class ProgressWriter` |
| Book positions are written to the phone only | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/dao/MediaProgressDao.kt` | `MediaProgressDao` |
| The password is sealed with an Android Keystore key | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/KeystoreCipher.kt` | `AndroidKeyStore` |
| Excluded from device backups | `app/src/main/AndroidManifest.xml` | `android:allowBackup="false"` |
| MIT licence | `LICENSE` | `MIT` |
| Android 8.0 or newer | `build-logic/convention/src/main/kotlin/KotlinAndroid.kt` | `minSdk = 26` |
| A book opens in its own player, not the music one | `app/src/main/kotlin/io/github/helios57/nitrosonic/ui/NitrosonicApp.kt` | `BookPlayerRoute` |
| Next and Previous move a chapter at a time | `feature/book/src/main/kotlin/io/github/helios57/nitrosonic/book/BookPlayerScreen.kt` | `onPreviousChapter` |
| A tappable chapter list | `feature/book/src/main/kotlin/io/github/helios57/nitrosonic/book/BookScreen.kt` | `onPlayChapter` |
| Chapters are read from the files' own tags and remembered | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/ChapterRepository.kt` | `class ChapterRepository` |
| A book resumes at the position inside the file, not just the right file | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/AudiobookResumePolicy.kt` | `class AudiobookResumePolicy` |
| ...and that is the policy the shipping player is given | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/di/MediaModule.kt` | `OneShotResumePolicy` |
| Resume winds back in proportion to how long you were away | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/SmartRewind.kt` | `object SmartRewind` |
| Per-book speed, 0.5x to 3.0x | `core/model/src/main/kotlin/io/github/helios57/nitrosonic/model/BookSettings.kt` | `MAX_SPEED` |
| Speed and silence skipping reach the real player, per book | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/BookSpeedController.kt` | `player.skipSilenceEnabled` |
| The sleep timer reaches the player the service is actually driving | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/NitroPlaybackService.kt` | `sleepTimer.attach(` |
| A shake extends the sleep timer, and the sensor listens only while one is in play | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/NitroPlaybackService.kt` | `shakeSensor.start` |
| Playing to Sonos and generic DLNA/UPnP renderers | `core/cast/src/main/kotlin/io/github/helios57/nitrosonic/cast/control/UpnpRenderer.kt` | `SetAVTransportURI` |
| Renderers are found on the network, by SSDP | `core/cast/src/main/kotlin/io/github/helios57/nitrosonic/cast/discovery/SsdpSearch.kt` | `TARGET_MEDIA_RENDERER` |
| The phone relays the audio, so the speaker gets no credential | `core/cast/src/main/kotlin/io/github/helios57/nitrosonic/cast/proxy/MediaProxyServer.kt` | `class MediaProxyServer` |
| The picker is reachable — from the music player | `app/src/main/kotlin/io/github/helios57/nitrosonic/ui/NitrosonicApp.kt` | `CastPickerSheet` |
| ...and from the book player, which says that a speaker plays at normal speed | `feature/book/src/main/kotlin/io/github/helios57/nitrosonic/book/BookPlayerScreen.kt` | `playingOnLabel(castDeviceName)` |
| Requests really reach Lidarr and Bindery — albums to one, audiobooks to the other | `integrations/requests/src/main/kotlin/io/github/helios57/nitrosonic/integrations/requests/RequestsRepository.kt` | `BinderyMediaType.AUDIOBOOK` |
| Setting an integration up is reachable with none configured | `feature/requests/src/main/kotlin/io/github/helios57/nitrosonic/requests/IntegrationsSection.kt` | `settings:integrations` |
| Songs played often are kept on the phone by themselves | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/OftenPlayedSettings.kt` | `class OftenPlayedSettings` |
| A playlist can be kept on the phone and played with no connection | `core/media/src/main/kotlin/io/github/helios57/nitrosonic/media/OfflineDownloads.kt` | `class OfflineDownloads` |
| ...and signing out removes the kept copies | `core/database/src/main/kotlin/io/github/helios57/nitrosonic/database/di/DataModule.kt` | `repository.clear()` |
| Binaural beats are generated on the phone, one tone per ear | `core/binaural/src/main/kotlin/io/github/helios57/nitrosonic/binaural/BinauralSynth.kt` | `phaseRight` |
| Good night has waves to breathe with and ends in silence | `core/binaural/src/main/kotlin/io/github/helios57/nitrosonic/binaural/Presets.kt` | `goodNight` |
| ...and can wait for the story to end | `feature/binaural/src/main/kotlin/io/github/helios57/nitrosonic/waves/MusicWait.kt` | `class MusicWait` |
| Programs move between bands over time | `core/binaural/src/main/kotlin/io/github/helios57/nitrosonic/binaural/ProfileTimeline.kt` | `class ProfileTimeline` |
| Prepared profiles: meditate, focus, concentrate, creative, sleep, deep sleep, power nap | `core/binaural/src/main/kotlin/io/github/helios57/nitrosonic/binaural/Presets.kt` | `powerNap` |
| Every profile can be edited on the phone and put back as shipped | `feature/binaural/src/main/kotlin/io/github/helios57/nitrosonic/waves/WaveEditorViewModel.kt` | `library.reset(id)` |
| An integration API key is never sent over plain http in a release build | `app/src/release/kotlin/io/github/helios57/nitrosonic/di/CleartextPolicyModule.kt` | `CleartextPolicy.Forbidden` |

### Not in this version

The full description says so in as many words, and `StoreListingTest` refuses a description that
claims any of them in the paragraphs above that section. Each was measured, not assumed — see the
audit that produced this list.

| Capability | Status in this build |
|---|---|
| Casting to Chromecast | `core/cast` speaks SSDP and UPnP `AVTransport`, and only those. There is no Google Cast dependency in `gradle/libs.versions.toml` and no `CastContext` anywhere in the tree. Sonos is reached *as* a DLNA renderer, not through SMAPI. |
| Scrobbling / play counts sent back to the server | Never, and structurally: `SubsonicApi` declares eight read endpoints and no write one, and `core/network`'s own `LocalOnlyProgressTest` fails the build if one is added. |
| Wear OS app | There is no watch module at all: `:wear` and `:core:watchlink` were deleted, nothing declares `wearApp(...)`, and `release.yml` assembles and signs `:app` and only `:app`. A watch controls playback by rendering the phone's `MediaSession`, which ships no APK. |
| Material You / dynamic colour | Light and dark only, from a fixed palette that follows the system setting. |


---

## Only the account holder can do these

Plan 8's own list, plus what this task found on top of it.

1. Register a Play Console developer account and complete identity verification.
2. For a personal account registered after November 2023: run a **closed test with 12 testers for 14
   continuous days** before production access is granted. This is a calendar dependency; nothing in
   this repository shortens it.
3. Accept the Play App Signing terms.
4. **Host `docs/PRIVACY.md` at a public URL** and paste that URL into the listing.
5. Supply a contact email address.
6. Answer the Data safety form from `docs/PLAY-DATA-SAFETY.md` and the content rating questionnaire.
7. **Supply Android Auto screenshots** and walk Play's Auto quality checklist (Plan 8 Task 10).
8. **Decide how a reviewer signs in.** This is the listing's real risk: a reviewer who opens
   Nitrosonic, sees a login box and has no Navidrome to point it at will reject the app as
   non-functional. The short description and the first line of the full description exist to make
   that expectation unmissable *before* install, but they do not substitute for giving the reviewer
   working credentials in App access. `docs/REVIEWER-ACCESS.md` is that decision made real — the
   options, what each costs, the exact text to paste into Play Console, and the measured trap that
   a reviewer account with no library grants dead-ends the app silently.
