# ChillFy for Android

A Spotify-style music player for Android: the same screens and flow (Home, Search, Your Library,
Now Playing, queue, song menus), with no ads, real downloads and the ChillFy themes built in.

- **Catalogue:** browse and search any song, album, artist, chart or playlist (Deezer's public API).
- **Playback:** each song is matched to its official audio on YouTube and streamed; the next songs
  are looked up ahead of time, and a song from search keeps going with similar songs (autoplay).
- **Downloads:** save songs, albums and playlists to the phone as m4a and play them offline.
- **Lyrics:** synced lyrics from LRCLIB on the Now Playing screen.
- **Themes:** Midnight (the Spotify look), Lofi, Glossy, Crimson, Neon, Terminal and more.
- **Import:** paste a Spotify playlist, album or song link to rebuild it in ChillFy.

Not affiliated with Spotify, Deezer or YouTube.

## Install

Build it (below), then install the APK that matches your phone. Nearly every current phone wants
`app-arm64-v8a-debug.apk`; older 32-bit phones take `app-armeabi-v7a-debug.apk`, and the Android
emulator takes `app-x86_64-debug.apk`. Allow installs from unknown sources when Android asks.

## Build

Needs JDK 21 and the Android SDK (compileSdk 36).

```
cd android
./gradlew assembleDebug
```

The APKs land in `app/build/outputs/apk/debug/`.

## How songs are found

The app talks to YouTube Music's search and YouTube's player directly, which starts a song in a
second or two. When YouTube refuses that, it falls back to the bundled
[yt-dlp](https://github.com/yt-dlp/yt-dlp) (via youtubedl-android), which updates itself daily;
Settings → Downloads has an Update button for it.
