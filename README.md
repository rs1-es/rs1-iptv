# RS1 IPTV

[![Latest release](https://img.shields.io/github/v/release/rs1-es/rs1-iptv?label=release&color=0055D4)](https://github.com/rs1-es/rs1-iptv/releases/latest)
[![Android 5.0 or later](https://img.shields.io/badge/Android-5.0%2B-0055D4?logo=android&logoColor=white)](#install)
[![License: MIT](https://img.shields.io/github/license/rs1-es/rs1-iptv?color=0055D4)](LICENSE)

A lightweight Android app to watch IPTV channels from M3U playlists. It works from Android 5.0
(API 21), so it also suits old devices, and the APK takes about 2.4 MB.

The app does not include any channels: you add your own playlists. It also suggests some
well-known public ones, of the whole world or of a country you choose, maintained by third parties.

<p>
<img src="docs/screenshots/channels.png" alt="Channel list with search and categories" width="240">
<img src="docs/screenshots/player.png" alt="Player in portrait, with the channel list below the video" width="240">
<img src="docs/screenshots/settings.png" alt="Settings" width="240">
</p>

## Features

- Import M3U playlists from a web address or a file (`.m3u8` and gzip-compressed ones too).
- Search channels by name, ignoring case and accents, and filter them by category or playlist.
  When there are many categories, they are chosen from a list with its own search.
- Channels that are in several playlists with the same URL are shown only once.
- Favorites, which survive playlist updates and can be sorted by hand. The app can start on them, and
  a home screen widget opens them directly.
- Playback of HLS, DASH, Smooth Streaming, RTMP, RTSP and MPEG-TS, with a choice of quality, audio
  track and subtitles when the channel offers them, a default resolution, and the option to always
  show the subtitles.
- Radio stations, with their logo and the song that is playing. They can also be given by a `.pls` or
  `.m3u` file that holds their address.
- Mini player: when going back to the list, the channel goes on in a bar above the tabs, with its
  picture or, for the radio, the current song.
- Optional background playback, only for the radio or for all channels: the sound goes on when leaving
  the app or turning off the screen, with controls in the notification and on the lock screen.
- Protected channels (ClearKey, Widevine and PlayReady) whose playlist includes their license, with
  the same `#KODIPROP` lines that Kodi uses.
- Brightness and volume controls in the player, also by sliding a finger up or down over the video:
  on the left half for the brightness, on the right half for the volume. Each one has its own button too.
- In portrait, the video stays on top with the channel details and the list below; in landscape,
  it fills the screen.
- Automatic reconnection when a live stream drops.
- Light and dark theme, which can follow that of the device (Android 10 or later).
- Backup of playlists, favorites and settings to a file.
- English, Spanish and French interface.
- No ads and no tracking. It only asks for permissions to use the network and to play in the background.

## Install

Download the APK from the [latest release](https://github.com/rs1-es/rs1-iptv/releases/latest) and
open it on your device. Android will ask you to allow installing apps from that source.

## Build

You need JDK 17 or later and the Android SDK (platform 37.2 and build-tools 37.0.0).

```bash
./build.sh
```

It runs the tests and leaves the APK in `dist/rs1-iptv.apk`. To also install it on a phone
connected over USB with debugging enabled:

```bash
./build.sh install
```

The APK is signed with the debug key of your computer (`~/.android/debug.keystore`), which is fine
for personal use. To sign it with a key of your own, create `signing/keystore.properties` (ignored
by git) with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.

Android only installs an update over an app signed with the same key, so to switch between your own
build and the published one you have to uninstall the app first. Export a backup from its settings
to keep your playlists and favorites.

## Project structure

Sources are in `app/src/main/java/es/rs1/iptv/`:

| File | Description |
| --- | --- |
| `M3uParser.kt` | M3U playlist reader |
| `Db.kt` | SQLite database: playlists, channels, search and favorites |
| `Repo.kt` | Downloads, imports and backups in the background |
| `MainActivity.kt`, `Adapters.kt` | Main screen |
| `PlayerActivity.kt` | Player (Media3 ExoPlayer) |
| `MiniPlayer.kt` | Bar with what goes on playing after leaving the player |
| `PlaybackService.kt` | Notification and system controls of the background playback |
| `Ogg.kt`, `Pointers.kt` | Radio stations: songs in Ogg streams, and `.pls` and `.m3u` files |
| `Drm.kt` | Licenses of protected channels |
| `Levels.kt` | Brightness and volume of the player |
| `FavoritesWidget.kt` | Home screen widget with the favorites |
| `Links.kt` | Recognizes links to video platforms, which are opened outside the app |
| `RotationWatcher.kt` | Full screen button and rotation |
| `Suggestions.kt` | Public playlists suggested when adding one, some of them by country |
| `PickerSheet.kt` | List with a search, to choose a category or a country |
| `Settings.kt`, `SettingsScreen.kt` | Settings: resolution, subtitles, background playback, start tab, theme, language, widget, backup and about |
| `Backup.kt` | Backup format (compressed JSON) |
| `LogoLoader.kt` | Loading and caching of channel logos |
| `Tls.kt` | Current root certificates for old Android versions |

The icon is in `logo/` (SVG and 512 px PNG).

## Add a language

1. Copy `res/values/strings.xml` to `res/values-xx/strings.xml` and translate it, including
   `locale`, which holds the language code. Leave out the texts marked `translatable="false"`.
2. Add the code to `Settings.LANGUAGES`, `res/xml/locales_config.xml` and `localeFilters` in
   `app/build.gradle.kts`.

`TranslationsTest` checks that no text is missing.

## Limitations

- Protected channels only play if the playlist includes a license that works. Widevine and PlayReady
  also depend on the device: many do not support PlayReady.
- SRT streams are not supported.
- Channels that are pages of YouTube, Twitch or another video platform are not played in the app: it
  offers to open them in their own app or in the browser.
- Video and audio are decoded by the device: if it does not support a format (for example HEVC or
  AC-3 on old devices), the app says so.
- Some channels only work from certain countries, and links in public playlists often expire.
- Playlists imported from a file do not update themselves: they have to be imported again.
- Backups store playlist addresses as they are, including any username and password. Do not share
  them.

## Created with Claude

This app was designed and developed with the help of artificial intelligence, specifically
[Claude](https://www.anthropic.com/claude), by Anthropic.

## Support

If you find the app useful, you can [make a donation](https://rs1.es/donate/).

## License

[MIT](LICENSE). The RS1 name and logo identify the original project.
