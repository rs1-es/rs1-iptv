# AGENTS.md

RS1 IPTV: native Android app (Kotlin + Views, no Compose) to watch IPTV channels from M3U playlists. Its two constraints drive most decisions: it must stay **light** (APK about 2.4 MB, little memory) and run on **old devices** (minSdk 21, Android 5.0). See `README.md` for features and the list of source files.

Everything in the repository (code, comments, docs, commit messages) is in English. Only `values-es` and `values-fr` hold other languages.

## Build and test

```sh
./build.sh                          # unit tests + release APK in dist/rs1-iptv.apk
./build.sh install                  # same, and installs it with adb
./gradlew testDebugUnitTest         # tests only (needs JAVA_HOME pointing to JDK 17+)
```

- A full build takes several minutes on a small machine: run it in the background or with a long timeout. `gradle.properties` limits memory and workers on purpose.
- The release build uses R8 and is signed with the key in `signing/` (`rs1-iptv.jks` and `keystore.properties`, ignored by git). Never commit, print or regenerate them: without that key, installed apps cannot be updated. If the folder is missing, the build falls back to the debug key; such an APK must not be published.
- Bump `versionCode` and `versionName` in `app/build.gradle.kts` for every APK that is handed out.
- `signing/`, `dist/`, `build/`, `.gradle/`, `.kotlin/` and `local.properties` are not versioned. Never commit keystores.

## Architecture

- Two activities: `MainActivity` (channels, favorites, playlists, settings, as tabs of a single screen) and `PlayerActivity`.
- `FavoritesWidget` is the home screen widget, made with plain `RemoteViews` so as not to add another library. `Repo.refreshWidget` updates it after every write; its rows are only given logos that are already on the device, scaled down.
- `Repo` is a process-wide singleton: a reader thread, a writer thread and one long task at a time (import or backup). Results are delivered on the main thread; `Repo.listener` is the visible screen.
- `Db` is plain SQLite (`SQLiteOpenHelper`). Schema changes need a migration in `onUpgrade` that keeps favorites.
- Copies of a channel (same URL, in one or several playlists) are all stored. They share a number in `channels.twin`, set by `Db.linkTwins` after every import, and `channelIds` shows only one of them, except inside a playlist. Marking or sorting a favorite changes all its copies.
- Lists hold only channel ids; rows are read in pages. The parser and the backup work as streams. Playlists of 50,000 channels must keep working: do not load them whole.
- The player moves the same views between the portrait and full screen slots (`applyLayout`); there are no separate landscape layouts.
- What goes over the video is always dark, whatever the theme: `PlayerActivity` inflates it with a dark context, and what goes below the video (`player_lower.xml`) with that of the app. Views that move between both get their colors in `applyLook`: a view added there needs its own line.
- RTMP comes from a native library (`media3-datasource-rtmp`), the only one in the app. DRM licenses are read from the `#KODIPROP` lines of the playlist and stored with each channel (`Drm`).

## Rules that are easy to break

- **Dependencies are pinned**: Media3 1.8.1, AppCompat 1.7.1, Material 1.13.0 and RecyclerView 1.4.0 are the last ones to support API 21. Do not upgrade them or raise `minSdk` without being asked.
- **`Repo.USER_AGENT` must not contain "IPTV"**: RTVE, RAI and others answer 403 to it.
- **Player controls only appear when the user taps the video** (or presses a key on a remote in full screen). Changing channel, choosing an option or closing a panel must not bring them up. Exceptions: errors, the end of a video, and returning from a panel while paused if they were visible before.
- **Tab changes happen in one step**: load the content first, then update title, chips and list together (`showTab`), without item animations.
- `values/strings.xml` (English) is the base. Every new text goes in all languages; `TranslationsTest` fails otherwise. Steps to add a language are in `README.md`.
- Playlist addresses often carry a username and password: do not log them or show them in lists (only the host).
- Colors: `accent` (#0055D4, RS1 blue) for fills with white text; `accent_light` for icons, borders and text on the background. Each color has its light value in `values/colors.xml` and its dark one in `values-night/colors.xml`: do not write colors in layouts.
- The app follows the theme of the device only from Android 10; before that, and on TVs, it is dark by default.
- Android 5 ignores a new tint on an icon that is already loaded: set the tint before the icon (`showFavorite`).
- **Subtitles are never turned on by themselves**, except with the setting for it, which is off by default and applies to every channel that has them (`showSubtitles`): neither because the stream marks them as default nor because captions are enabled in Android, which many phones have without their owner knowing. That setting only gives their style.
- `android:singleLine` on the channel address is deliberate: Android 5 cannot ellipsize in the middle with `maxLines`.
- Everything must be reachable with a remote control or keyboard (focusable views with a visible focus state).

## Manual testing

Test on an API 21 emulator and on a recent one (API 35), in portrait and landscape.

- On the API 21 emulator many real channels fail because of its video decoder, not because of the app: use a small local stream made with `ffmpeg` (`testsrc2`) and served over HTTP at `10.0.2.2`.
- On the API 35 emulator, going from a lower to a higher quality in the same stream shows the picture enlarged and cropped, with a stale quality label. It is a bug of its `c2.goldfish.h264.decoder`: with `c2.android.avc.decoder` it is fine.
- `adb shell uiautomator dump` freezes the current rotation in `user_rotation`, and it may return nothing while a video is playing. Use `adb shell dumpsys activity top` to check focus and visibility.
- `adb shell input text` can drop letters: type long addresses in chunks.

## Git

- Remote: `rs1-es/rs1-iptv` on GitHub, branch `main`.
- Do not push, tag or publish releases unless asked.
- A release is a `vX.Y.Z` tag plus a GitHub release with the APK, named `rs1-iptv-X.Y.Z.apk`. Check first with `apksigner verify --print-certs` that it is signed by `CN=RS1 IPTV`.
