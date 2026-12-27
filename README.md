# Muse

Play music stored on your Android phone. Use **Huddle** to listen together and let anyone choose the next song.

**[Download Muse.apk](https://github.com/HaseebUllahButt/Muse/releases/latest/download/Muse.apk)** · Android 8 or later · [Release notes](https://github.com/HaseebUllahButt/Muse/releases/latest)

![Muse, an offline music player for Android, showing Now Playing](docs/muse.jpg)

## Play music

1. Open Muse on a phone with Android 8 or later. Android 8 uses the phone’s fixed equalizer bands.
2. Enter your name and tap **Continue**. Friends see this name in Huddle.
3. Allow access to music and select a folder that contains your songs.
4. Open **Library** or **Search** and tap a song to play it.

Muse asks for missing permissions when you open it. Microphone access lets you talk in Huddle and use the visualizer.
When you start or join a nearby Huddle, Muse tries to turn on Bluetooth. If your phone asks, approve Bluetooth and turn on Wi-Fi.

With **All files access**, Muse can rename new songs in selected folders.
Online lyrics and cover searches can send song and artist names to external services.

## Play a voice note or audio file

1. Tap **Open with** or **Share** in WhatsApp or another app.
2. Choose **Muse**. You can play an Opus voice note without adding it to your library.
3. Open the track menu and tap **Return to my queue** to go back to your music.

Muse plays one file at a time, up to 256 MB. Leave Huddle first to keep the audio private.

## Keep listening

Swipe Muse away from recent apps. Music and Huddle can continue. Tap the notification to return.
If your phone stops Muse when you clear all apps, open **Settings** in Muse and tap **Keep listening**.

## Listen together with Huddle

1. Open **Huddle** in Muse on both phones. For the simplest setup, connect
   both phones to the same Wi-Fi network.
2. On one phone, tap **Start a Huddle**.
3. On the other phone, wait for the host's name to appear. Then tap **Join**.
4. If Muse shows a four-digit code, compare it on both phones. Tap **Allow**
   on the host phone if the codes match.
5. Tap **Choose a song** and select a track. Muse shares the audio with the
   group and keeps playback in sync.
   To pick several songs, press and hold a song, then tap the others.
   Tap **Play now** or **Add to queue**. The songs play for everyone, one after another.
6. Swipe Muse away to keep listening in the background. Tap the Huddle notification to return.
7. Tap **Leave** to disconnect. The host can tap **End Huddle** for everyone.
   To remove one person, the host taps the cross beside their name.
   A playing song continues on each phone. A paused song stays paused.

<details>
<summary>Invite a friend over the internet</summary>

1. Start a Huddle and tap **Invite by link**. Use **Copy link** or **Share** to send it privately.
2. Open the link on the other phone and tap **Join**. You can also paste the link under **Huddle → Join with link**.
3. Compare the four digits on both phones. Tap **Allow** on the host phone if they match.

Each link admits one phone. Unused links expire after 15 minutes. Create a new link for each friend.
Hide the Huddle to block new joins. End it to close its links.

Both phones need internet access for remote invites. Bluetooth and shared Wi-Fi are optional.
Cloudflare coordinates the connection. Muse encrypts the connection details before sending them.
The phones use WebRTC to exchange music, controls and voice. The invitation service stores no songs.
A direct connection can reveal your network address to the other person.
If direct traffic fails, Muse can use a TURN relay or separate encrypted Cloudflare WebSocket connections for music and controls.
Song transfers and voice use mobile data when you connect through a mobile network.

</details>

<details>
<summary>Voice chat and group volume</summary>

### Talk while you listen

Press and hold the microphone in Huddle or on the player. If Android asks for microphone
access, allow it and hold the button again. Everyone with voice support hears you.
Your music gets quieter when the microphone starts. Other phones wait for 60 milliseconds
of audible voice before lowering their music. A short gap keeps the volume steady.
Release the button to stop. Muse sends 0.2 seconds more, so your last word is not cut.
On some phones the microphone stops the music for a moment. Only that phone catches up. The others play on.
Some phones start the microphone slowly while they remove echo. After two slow starts, Muse uses a faster
microphone setting there and mutes that phone's own music while you talk.
The music returns to its previous volume after the last person stops.
Muse sends voice through the host over the encrypted Huddle connections. It does not save voice clips.

### Share volume in groups

Open **Huddle settings** and tap **Volume groups** while hosting or listening.

1. Tap **Share my current volume** as the host to start the Main group.
2. Tap **New group** to add a separate slider for another group, such as Patio.
3. Check the level and who controls it before you tap **Join** as a guest.
4. Tap **Switch** to change groups or **Leave** to keep your current volume and listen independently.

The host can tap **Give control** to pick a guest in that group.
The guest gets that group's slider. The host can tap **Take back control** at any time.
Control returns to the host when that guest leaves the group.
Only the group slider changes the shared level. Each phone starts with independent volume.
Use your volume buttons to lower or mute your phone without leaving the group.
Tap **Match group again** to remove your personal limit.

On Android 9 and later, Muse uses the volume levels Android reports for each audio output.
It turns the music down between steps to match the group's target in decibels (dB).
If either phone lacks this information, Muse uses the nearest volume percentage.
The dB number shows the change from full volume. Different speakers and headphones can still sound louder or quieter.

</details>

<details>
<summary>Connection tips and privacy controls</summary>

If a phone does not appear, keep Huddle open on both phones. Turn on Bluetooth
and allow nearby device access. Some Android versions also ask for location access.

On Android 8 and 9, use the same Wi-Fi or an invite link.
Bluetooth can find a host. Direct group setup and Bluetooth music need Android 10 or later.

Leave Wi-Fi on for fast local transfers, even when you use mobile data.
Muse checks that the host can answer on your Wi-Fi before it shows **Same Wi-Fi**.
Muse can use Bluetooth to find the host while music plays over Wi-Fi.
Muse uses shared Wi-Fi while it keeps up. If songs load slowly or timing stays unsteady, Muse tries Wi-Fi Direct.
It keeps shared Wi-Fi as a backup after the switch.
Without shared Wi-Fi, nearby phones try Wi-Fi Direct first. The internet can join if Direct fails or takes over 6 seconds.
Wi-Fi Direct is a separate link. Other apps keep using your normal Wi-Fi or mobile data.
Your internet can slow down if Direct and your router use different channels.
If the host's Wi-Fi Direct link fails, Muse can try the other phone as the Wi-Fi Direct host.
Bluetooth can carry the connection details while Muse checks Wi-Fi.
Without internet, Muse can set up a local hotspot before the first song.
Accept the Android prompt to join it. Muse uses Bluetooth for music if the faster links fail.
On some phones, this replaces your Wi-Fi connection until you leave the Huddle. Muse warns the joining person first.

Each guest sees the current link at the top of Huddle: **Wi-Fi**, **Wi-Fi Direct**, **Bluetooth** or **Internet**.
The host sees the link beside each person's name.
If Huddle stays on Bluetooth, tap **Retry Wi-Fi** on either phone.
On Android 8 through 12, tap **OK** when Huddle asks to turn on Location.
If you skip the prompt, tap **Turn on Location** in Huddle to try again.
If the phone cannot show the prompt, tap **Open settings**. Muse does not request your coordinates.
Let Muse set up the connection. Starting the phone's mobile hotspot can disconnect Wi-Fi Direct.

Muse uses your own copy only if it is the same file, or a copy you saved from a Huddle.
Other versions of a song can start at a different moment, so Muse gets the host's version. It can get missing covers and timed lyrics separately.
Playback waits for every listener to get a new song.
Muse checks playback timing again when the connection changes.
If you cancel a transfer before delivery, your shared folder skips that song.

In **Huddle settings**, use **Ask before people join** to review new listeners.
Once everyone has joined, turn on **Hide this Huddle**. Current listeners stay connected.
Turn it off to let more people find and join the session.

</details>

<details>
<summary>Save songs and playlists from Huddle</summary>

Muse creates one folder in **Library → Shared songs** when you save the first song.
The folder lists the host first, then listeners in join order. Tap **Rename** inside the folder
to change its name on this phone. The same group keeps its folder after a name or host change.
A new installation has a new ID.

Each Huddle starts with **All songs**. The folder keeps songs in first-play order without duplicates.
Turn on **Save received songs** to keep new audio in **Music/Huddles**.
To save a collection, tap the folder icon next to Huddle settings when people are together.
Choose **New playlist** or select an existing playlist from this group.
Muse adds earlier songs from this Huddle and songs you play next.
Choose **All songs** to stop adding songs to the playlist.
Playlists use the original files. Your previous playlists and sender folders stay available.

**Recently added** still shows your newest songs first.

</details>

## Library and sound

![The Muse Library and ten-band equalizer](docs/library-sound.jpg)

<details>
<summary>Library, themes and automatic file names</summary>

Change your name in **Settings → Profile**. Choose **Classic** or **Onyx** in **Settings → Color**.
Both colors spread the album art across Now Playing. Muse shows the full cover in its original shape.
Open **Library → Queue** to see the upcoming songs.

After you copy songs into a selected folder, tap the circular arrow beside **Settings**
in **Library**. Muse checks each selected folder and its subfolders. You can also
use **Settings → Library → Rescan music folders**.

With **All files access**, Muse renames new music files in the selected folders
to `Title ｜ Artist` and keeps the original extension. It skips name conflicts,
songs without title and artist tags, and songs in the play queue. This does not
change the audio.

</details>

<details>
<summary>Equalizer and output profiles</summary>

Tap the **Sound** icon in the bottom bar. Choose a preset or save your own.
Use **Preamp** to change the overall level. Muse automatically limits peaks when you raise the gain.
Use **Bass** and **Treble** for broad changes. Drag a point on the graph to adjust one frequency band.
Double-tap a control to reset it. Open **More** for headphones and stereo settings.
Tap the device icon beside the power switch to choose an output profile.

</details>

<details>
<summary>Lyrics, timing and offline use</summary>

Swipe up on **Now Playing** for lyrics. Muse highlights the current line
and follows the song. Tap a line to jump to it. Swipe down anywhere to close Lyrics.

Muse uses timed lyrics from the song file or a matching `.lrc` file.
If online lyrics are on, Muse checks the song details and length on LRCLIB.
Muse keeps downloaded and shared lyrics for offline use. It also saves a matching
`.lrc` file beside the song when Android allows it. Existing files stay untouched.

Tap **Timing** and choose **Earlier** or **Later** to move the lyrics by 0.1 seconds.
Muse remembers the change for that song. Tap **Reset** to use the original timing.
When only line times are available, Muse estimates the word times within each line.
Songs without timing do not show lyrics.

Local playback works offline. Online features such as cover art and lyrics
can send song and artist names to external services. Missing covers download
only on Wi-Fi, never on mobile data.

</details>

## Updates and development

<details>
<summary>Check for updates and manage downloads</summary>

Muse checks GitHub about every six hours. Android can delay these checks.
Muse downloads updates over Wi-Fi with no data limit. Phones in a nearby Huddle
can also share a newer version of Muse over local Wi-Fi, Wi-Fi Direct or a hotspot.
Both phones need Muse 1.1.24 or later for nearby updates. Get the first upgrade
from **Settings → Updates → Check for updates** on each older phone.

Muse checks the app name, version and signing certificate before it accepts an
update from another phone. Music transfers take priority. No Bluetooth music link
or remote invitation carries app updates. Turn off **Download updates** to disable
automatic downloads and nearby sharing.

On Android 12 or later, turn on **Install automatically** in **Settings → Updates**.
You can also choose **When idle** in the update notice. This schedules the current
update and future updates. Muse waits until your phone is idle, the screen is off,
music has stopped and you have left Huddle.

If Android asks, turn on **Allow from this source** for Muse and return to the app.
Muse continues the update without opening a browser or asking you to find a file.
Android can still require confirmation for an update. On Android 8 through 11,
confirm each update. To install an update immediately, clear the automatic update
option if shown and tap **Update now**. Android closes Muse during installation.

Tap **Check for updates** to check at any time. Manual downloads can use mobile data.
Muse checks the app, version and signing certificate before installation.
Keep Muse installed to preserve your music settings and library.

</details>

<details>
<summary>Build and install from source</summary>

Use Bash with JDK 17, `curl`, `sha256sum`, `zip`, `unzip`, and the Android SDK. Install Android SDK Platform 35
and Build Tools 35.0.0. Set `ANDROID_HOME` if your SDK is outside
`$HOME/Android/Sdk`. The build script runs the Android tools directly.
The first build downloads Android WebRTC, OkHttp, Okio and the Google Play location settings client.
The versions are pinned. The files come from Maven Central and Google Maven.
The script checks each SHA-256 hash before use. See [the invite service](cloudflare/README.md) for deployment steps.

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

</details>

<details>
<summary>Publish a release</summary>

1. Increase the version in `AndroidManifest.xml`. Use three numbers.
   For version `1.2.3`, set the version code to `1002003`.
   The code equals `major * 1000000 + minor * 1000 + patch`.
2. Commit the changes. Run `tools/release.sh` on the original signing machine.
   It checks the tests, package name, signing certificate and version.
3. Push the reviewed commit to GitHub. Create a release for that commit.
   Use the exact tag from `build/release-tag`, for example `v1.2.3`.
4. Attach `build/Muse.apk` and `build/Muse.apk.sha256`. Add release notes.
5. Publish it as the latest stable release. For an urgent release, add
   `<!-- muse-urgent -->` to the release notes. Muse shows a notice on the next
   check and still waits for playback and Huddle to stop before automatic installation.

The app does not carry the native WebRTC library for invite links. Muse downloads it on
Wi-Fi after the first invite. If you change the WebRTC version in `build.sh`, run
`tools/call-library.sh`. Then publish the new files and update `CallLibrary.java`.

For a gradual release, publish a GitHub prerelease with the final version tag.
Add `<!-- muse-rollout:10 -->` to the notes for the first 10 percent of phones.
Use a number from 1 to 99. Each installation keeps its own random group number.
Publish the same file as a stable release to reach everyone. Normal previews and
drafts stay out of automatic checks. Older versions see stable releases only.

Keep the original signing key outside the repository. A new key cannot
update existing installations. Builds from a different signing machine
can use a separate app ID for testing.

</details>
