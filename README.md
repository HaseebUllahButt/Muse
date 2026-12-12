# Muse

Muse plays music stored on your Android phone. Browse by artist, album or folder,
find a song by name, or make a playlist. Use **Huddle** to play the same song
on nearby phones. Anyone in the group can choose the next song.

## Play music

1. Open Muse on a phone with Android 11 or later.
2. Choose a display name. Other people in a Huddle can see it.
3. Allow access to music and select a folder that contains your songs.
4. Open **Library** or **Search** and tap a song to play it.

Local playback works offline. Online features such as cover art and lyrics
can send song and artist names to external services.

## Listen together with Huddle

1. Open **Huddle** in Muse on both phones. For the simplest setup, connect
   both phones to the same Wi-Fi network.
2. On one phone, tap **Start a Huddle**.
3. On the other phone, tap the host's name under nearby Huddles.
4. If Muse shows a four-digit code, compare it on both phones. Tap **Allow**
   on the host phone if the codes match.
5. Tap **Choose a song** and select a track. Muse shares the audio with the
   group and keeps playback in sync.
6. Tap **Leave** to disconnect. The host can tap **End Huddle** for everyone.

If a phone does not appear, keep Huddle open on both phones. Turn on Bluetooth
and allow nearby device access. Some Android versions also ask for location access.

In **Huddle settings**, use **Ask before people join** to review each request.
Turn on **Save received songs** to keep copies in Music, grouped by sender.
Find them in **Shared songs**.

## Build and install

Use Bash with JDK 17, `zip`, and the Android SDK. Install Android SDK Platform 35
and Build Tools 35.0.0. Set `ANDROID_HOME` if your SDK is outside
`$HOME/Android/Sdk`. The build script runs the Android tools directly.

From the project folder, run the following command to create a debug-signed
Android package at `build/player.apk`.

```sh
./build.sh
```

To build, install and open Muse on a phone, install Android SDK Platform Tools
and put `adb` on your path. Enable USB debugging, connect the phone and accept
the debugging request. The install step also uses GNU `timeout`.

```sh
adb devices
./build.sh install
```

With several phones connected, replace `SERIAL` with a device ID from
`adb devices`. Use a separate app ID to keep your existing Muse installation.

```sh
ADB_SERIAL=SERIAL APP_ID=dev.player.test ./build.sh install
```
