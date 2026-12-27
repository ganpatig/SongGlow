# SongGlow

Names the songs playing around you, by itself, on any Android 13 or newer phone. It works the way Now Playing does on a
Pixel: the song appears on the Always On Display and the lock screen, and everything ends up in a searchable history. It
shows up nowhere else: no notification, no icon in the status bar.

**[Download the app](https://github.com/ganpatig/SongGlow/releases/latest)**

This page is about the edition offered here. The one made for Google Play is built from the same source and
[differs in a few points](#the-edition-for-google-play).

<p>
  <img src="docs/always-on.png" width="30%" alt="Always On Display with the song at the bottom">
  <img src="docs/lock-screen.jpg" width="30%" alt="Lock screen with the song below the lock">
  <img src="docs/library.png" width="30%" alt="The song library: 70,000 songs, and a list of countries to add">
</p>

## What it does

- **Finds songs by itself**, with the screen off, and shows them on the Always On Display and the lock screen. Tap the
  song on the lock screen for its cover, a heart and your music app.
- **Knows about 70,000 songs without a connection**: the 20,000 best known in the world, which come with the app, and what
  people listen to in your country, which it downloads on Wi-Fi (about 50 MB). You can add up to four more countries from
  a list of 18. No download uses mobile data unless you say so.
- **Looks up everything else online**, if you let it. Songs heard without a connection are looked up later.
- **Tap to see what's playing** from the app, the lock screen, the Quick Settings tile, the widget or the launcher
  shortcut.
- **History** with search, day and time filters, swipe actions, and a page for every song with how often you have heard
  it.
- **Favorites**, sharing, and opening songs in Spotify, YouTube Music, Apple Music, Tidal, Deezer, Qobuz, Amazon Music,
  SoundCloud, Pandora or any player that supports Android's "play this" request.
- Optionally keeps a history of songs played on the phone itself.

## Install

1. Download the APK from the [latest release](https://github.com/ganpatig/SongGlow/releases/latest) on the phone and
   open it. If Samsung's Auto Blocker stops it, turn that off under Settings › Security and privacy for the installation.
2. Open the app and follow its setup. Android blocks Accessibility at first for apps from outside a store ("Restricted
   setting"). Setup explains how to allow it.
3. Keep Always On Display switched on in the phone's settings. The song shows there and on the lock screen in the same
   place. It can be moved or switched off in the app's settings.

## How it recognizes songs

Checks only run while the screen is off. Between them nothing runs at all: the phone sleeps, and an alarm wakes it about
once a minute, up to every two minutes while it stays quiet, up to every five at night, and twice as often while
charging. Each check stops as early as it can.

1. A third of a second: is there any sound?
2. One or two seconds: is it music? A small on-device classifier decides.
3. Up to twelve seconds: which song? The phone looks among the songs it knows, and then asks the online lookup.

Once a song is known, the app works out when it will end and sleeps until then. It also rests during calls, while the
phone plays music itself, in power saving mode and when the battery is low.

**The songs on the phone** are fingerprints that people have contributed to [AcoustID](https://acoustid.org), about 1 KB
per song. They were made for comparing music files and don't work for a phone in a noisy room. So SongGlow brings a small
neural network that has learned, on freely licensed music, to see through noise, echo and talk: for every moment it says
how likely each value of the fingerprint is. The app then looks for the places in all those songs that fit best. With so
many songs some place always fits by chance, so a second, much smaller network looks at the closest ones and decides
whether one of them is really playing. All of it takes a fraction of a second.

What this can't do: a fingerprint covers the first two minutes of a song. The rest is looked up online, and the app
remembers those parts, too, so that your regulars are known all the way through.

## What it sends

Sound never leaves the phone and is never saved. For songs the phone doesn't know, a list of the loudest pitches and
their timing is sent to Shazam's public endpoint, the same way [SongRec](https://github.com/marin-m/SongRec) and
[Audile](https://github.com/aleksey-saenko/MusicRecognizer) do it. That endpoint is not an official interface, so it can
change or limit use. Cover art and song lengths come from Apple's public music catalog. Both can be switched off with one
switch in the settings, and then nothing is looked up, not even when you search for a song yourself. The songs for your
country come from this repository.

## What it may use, and why

| Permission | Asked for | Why |
| --- | --- | --- |
| Microphone | yes | To hear the music |
| Accessibility service | yes | The only kind of app that may draw on the Always On Display, and that may listen in the background without a notification. It has not asked for the ability to read the screen or to tap on anything |
| Unrestricted battery use | on Samsung phones and before Android 17 | Samsung's system freezes apps in the background and makes no exception for accessibility services. Elsewhere, checks run on time without it |
| Notification access | only for "Songs on this phone" | To learn what a music app is playing. Set up to receive no notifications |
| Internet, network state | no | The lookup, covers and songs for your country |
| Wake lock | no | To finish a check before the phone falls asleep again, and to keep the lock screen on for a moment after a tap on the song |

Nothing else is declared. If a phone holds back checks for long, the app notices and says so in its own screens, so the
battery setting can also be left out and allowed later.

## Security

- Other apps can only open the main screen. They can't start a search, reach the history or talk to the services.
- Whatever comes in from outside is checked before it is used ([`Vetted`](engine/src/main/kotlin/dev/earshot/engine/Vetted.kt)):
  encrypted addresses of known services only, ids that look like ids, and a limit on the size of texts and downloads.
  Downloaded songs are data in a fixed format, compared with a checksum. Nothing in them runs.
- Encrypted connections only, with certificates from public authorities that are in the public logs.
- The servers learn neither the phone's model nor its location.
- The history is in Android's own backup only if that is encrypted with the phone's lock.

## Where it differs from a Pixel

- A Pixel listens all the time through a chip that only Google's own app may use. SongGlow checks about once a minute, so a
  song can take a minute or two to appear, and one that is skipped early can be missed.
- Android shows a green microphone icon whenever an app listens while the screen is on. Only apps built into a phone can
  be exempt from that, so SongGlow listens by itself only while the screen is off, and closes the microphone the moment it
  comes on. If that happens in the middle of a check, the icon can still linger for up to five seconds.
- On the lock screen the song makes way as soon as the screen is touched anywhere else, so it can never cover the PIN pad.
  It is back the next time the screen turns on.

## The edition for Google Play

It has a package name of its own, `com.songglow`, so both can be on a phone at the same time. What is different:

| | From here (`dev.earshot`) | From Google Play (`com.songglow`) |
| --- | --- | --- |
| Songs it knows | The ones on the phone, and all that the online lookup finds | Only the ones on the phone |
| Covers | The real ones | Painted by the app, one for every song |
| Listens in the background | Through its accessibility service | Through a foreground service for the microphone. Android lists the app among the active ones while it runs |
| The accessibility service | Listens, and draws on the lock screen and Always On Display | Only draws |
| After a restart of the phone | Goes on by itself | Waits for one tap, on the lock screen for example |
| Battery use | Asks for "unrestricted" where the phone would hold it back | Doesn't ask |
| Before it listens or draws for the first time | Asks for Android's permissions | Also explains on a page of its own what it will do, and asks whether you agree |
| Songs played on the phone itself | Can be kept in the history | Not offered |

What the Google Play edition does with your data is in its [privacy policy](https://ganpatig.github.io/SongGlow/privacy/).

## For developers

Needs JDK 17 and the Android SDK (platform 37.2, NDK 30, CMake 4.1.2). `Full` is the edition offered here, `Play` the one
for Google Play. What only one of them has is in `app/src/full` or `app/src/play`.

```
./gradlew :app:assembleFullDebug     # to try it
./gradlew :app:assembleFullRelease   # signed if signing.properties exists
./gradlew :app:assembleFullRehearsal # the release build, able to listen to a computer instead of the microphone
./gradlew :app:bundlePlayRelease     # the file for Google Play
./gradlew :engine:test :packs:test
```

`signing.properties` holds `storeFile`, `password` and `alias`, and is not part of the repository.

| Folder | What is in it |
| --- | --- |
| `engine/` | Plain Kotlin, no Android: fingerprints, the song packs and the search through them, the lookup client, the listening schedule |
| `app/listen/` | The microphone, the music classifier, one round of listening, the service that keeps it running |
| `app/surface/` | Lock screen and Always On Display, tile, widget |
| `app/data/` | Settings, history, the song library and its downloads |
| `app/ui/` | The screens |
| `app/src/main/cpp/` | The search through tens of thousands of songs, 16 places at a time |
| `packs/` | The program that makes the song packs. It runs on GitHub: [`songs.yml`](.github/workflows/songs.yml) and [`pack.yml`](.github/workflows/pack.yml) |
| `training/` | [How both networks were made, trained and tested](training/README.md) |

The package name is `dev.earshot`, after the app's first name. It stays that way so that updates keep everything.

### How the song gets onto the Always On Display

None of this is written down by Samsung. It was read from the system itself.

- One UI hides ordinary overlays while its Always On Display is up, but leaves the windows of accessibility services.
- It ignores everything a window draws after its first picture, unless the window has the flag
  `EXTENSION_FLAG_DOZE_MODE`. `LockLine` sets that flag and also opens a new window for every change.
- A dozing screen takes no new picture until its clock moves on. A `DRAW_WAKE_LOCK` of a second and a half lets one in.
- One UI stops the animators of apps in the background, so the line fades in without one.

## License and credits

GNU General Public License 3.0, see [LICENSE](LICENSE).

- The song packs are made from fingerprints by the contributors of [AcoustID](https://acoustid.org), and are licensed
  [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0/) like those. Names are from
  [MusicBrainz](https://musicbrainz.org) and [Wikidata](https://www.wikidata.org) (CC0), and [kworb.net](https://kworb.net)
  told what is played where.
- The format of the online lookup and its rules for picking peaks follow [SongRec](https://github.com/marin-m/SongRec) by
  Marin Moulinier (GPL 3.0). How AcoustID's fingerprints are computed follows
  [Chromaprint](https://github.com/acoustid/chromaprint) by Lukáš Lalinský.
- The two networks were trained with clips from the [Free Music Archive](https://github.com/mdeff/fma) (Creative
  Commons), noises and echoes from [RIRS_NOISES](https://www.openslr.org/28) (Apache 2.0) and voices from
  [LibriSpeech](https://www.openslr.org/12) (CC BY 4.0).
- The music classifier is Google's YAMNet (Apache 2.0).

SongGlow is an independent project. It is not made by or connected to Google, Samsung, Apple, Shazam or AcoustID.
