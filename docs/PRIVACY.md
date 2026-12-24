# Nitrosonic — Privacy Policy

**Last updated: 24 December 2026**

Nitrosonic is a free, open-source music and audiobook player for Android. It plays from a
[Navidrome](https://www.navidrome.org/) or Subsonic-compatible server **that you run and that you
name**. It is published under the MIT licence; the complete source is at
`github.com/helios57/nitrosonic`, and every statement below can be checked against it.

## The short version

**Nitrosonic collects nothing, sends nothing to us, and has no servers of its own.** There is no
account, no telemetry, no analytics, no advertising, and no crash reporting. The only computers
Nitrosonic talks to are ones whose addresses you typed in yourself.

## What Nitrosonic stores on your device

| What | Where | Leaves the device? |
|---|---|---|
| Your server address and password | Encrypted with a key held in the Android Keystore | Only as authentication to *your* server |
| A mirror of your library's metadata (album, artist and track names) | App-private database | No |
| A copy of your playlists (their names and which tracks are in them) | App-private database; removed when you sign out | No |
| **Audiobook positions, per book** | App-private database | **No — never, by design** |
| **Your audiobook bookmarks and the notes you type on them** | App-private database | **No — never, by design** |
| Playback settings (speed, silence skipping, volume levelling, skip button lengths, bookshelf order) | App-private storage | No |
| Cached audio | App-private cache | No |
| Your play queue and the place in it, so that it is there after a restart | App-private storage; removed when you sign out | No |
| Covers shown on the lock screen, in the notification and in the car | App-private cache; removed when you sign out | No |
| Playlists you chose to keep on the phone (their audio) | App-private storage; removed when you remove the playlist or sign out | No |
| How often you played each song, and when last | App-private database; removed when you clear your often played songs in the settings or sign out | No |
| Songs you play often (their audio, up to 1 GB) | App-private storage; removed the same way, or when other songs take their place | No |
| Waves profiles, your edits to them and the tone volume | App-private file `binaural-profiles.json` | No |
| Credentials for optional integrations (Lidarr, Bindery) | Encrypted, one Keystore key per service | Only as authentication to *your* service |
| Your thumbs up and down | **On your server**, as its own star rating | **Yes — to your server, on purpose** |

Signing out keeps your audiobook positions, your bookmarks with their notes and your playback settings
on the phone, so that they are still there when you sign in again. You can delete a bookmark at any
time.

If the app MuPlay, which Nitrosonic replaces, is on the same phone, Nitrosonic copies your audiobook
positions, bookmarks and per-book speeds from it, once. That happens between the two apps on your
phone, and only because both are signed with the same key.

All of it is removed when you uninstall the app. `android:allowBackup` is `false`, so none of it is
copied into a cloud backup.

## What Nitrosonic sends, and to whom

**To your media server, and only when you have configured one:** requests to list your libraries and
albums, to search, and to stream audio and cover art. These carry your credentials because your
server requires them.

**Nitrosonic never reports what you played and never uploads a playback position.** The Subsonic
`scrobble`, `nowPlaying`, `savePlayQueue` and `createBookmark` endpoints exist for exactly that, and
Nitrosonic does not call any of them. Where you are in each book, and every bookmark you set in one, is
written to your phone and nowhere else.

**Two things do go to your server, and only because you asked for them by tapping: your thumbs and
your playlists.** When you thumb a track up or down, Nitrosonic saves that as a star rating on your
server (`setRating`), and adds a thumbed-up track to a playlist called `promoted-<your username>`,
creating it the first time. When you make, change or delete a playlist in the app, that happens to
the playlist on your server (`createPlaylist`, `updatePlaylist`, `deletePlaylist`). That is the whole
write list. A rating and a playlist belong to the account you signed in as, which is what makes your
thumbs yours and not your household's — and it means your other Subsonic apps can see them too,
which is the point of keeping them on the server rather than on this phone. None of the four sends a
position, a timestamp, or what you are playing right now.

Those paragraphs are **checked by the build**, not just written down here:
`core/network/src/test/kotlin/io/github/helios57/nitrosonic/network/LocalOnlyProgressTest.kt` asserts the exact set of
operations the Subsonic client declares and the exact set of endpoints it can reach, split into
reads and writes, so a fifth write — or any way at all to send a listening position — fails `check`
with a message naming this document.

**To your local network, only while you are casting:** to play on a Sonos or DLNA speaker, Nitrosonic
finds speakers by sending a standard discovery message on your local network, and serves the audio
to the speaker from a small server inside the app. That server accepts connections only from your
local network, and each item is reachable only through a random single-use address that is
discarded when you stop casting.

**To an integration you configured, if you configured one:** Nitrosonic can ask a Lidarr or Bindery
instance you run to fetch music or books you do not have. Nothing is sent unless you set it up and
ask for something.

**To us: nothing.** There is no "us" to send anything to.

## Permissions

- **Internet** and **network state** — to reach the server you named, and to tell Wi-Fi from mobile
  data before downloading a song you play often.
- **Foreground service (media playback)** — to keep playing when the screen is off. Android
  requires it to be declared.
- **Notifications** — to show the playback controls you already expect on the lock screen.

Nitrosonic asks for no location, contacts, microphone, camera, or storage permissions.

## Children

Nitrosonic is not directed at children and collects nothing from anyone.

## Changes

If this policy changes, the updated version appears here with a new date, and in the repository's
history alongside the code change that prompted it.

## Contact

Open an issue at `github.com/helios57/nitrosonic`.
