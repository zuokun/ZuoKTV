# ZuoKTV for Android TV

A native TV app for ZuoKTV. The **PC keeps doing the heavy work** (YouTube downloads, vocal removal on the GPU, lyrics and timing). The TV app is the screen: it plays the song, shows the music video, and draws the lyrics with the KTV wipe and pronunciation guides. Phones keep using the PC's remote page (scan the QR code on the TV).

## Install on an NVIDIA Shield

1. On the PC, start ZuoKTV as usual (`zuoktv`). Allow it through the firewall if Windows asks.
2. On the Shield, turn on sideloading: **Settings > Device Preferences > About**, select **Build** 7 times to unlock developer options. Then go to **Settings > Device Preferences > Security & restrictions > Unknown sources** and allow **Downloader**.
3. Install **Downloader** (by AFTVnews) from the Play Store, open it and enter:
   `https://github.com/zuokun/ZuoKTV/releases/download/android-latest/ZuoKTV.apk`
   Choose **Install**.
4. Open **ZuoKTV** from the home screen. It searches the network for the PC; pick it, or type the address ZuoKTV printed (for example `192.168.1.20:8765`).

Updating: press Back for settings and choose **Update app**. The first time, Android asks you to allow ZuoKTV to install apps; allow it and press **Update app** again. To update the PC too, choose **Update PC server**: the PC pulls the latest ZuoKTV and restarts itself (if the new version needs new packages, it asks you to restart it on the PC instead). You can also install the new APK with Downloader as above; it installs over the old one and keeps your settings.

Using `adb` from the PC instead: turn on **Network debugging** in the Shield's developer options, then run `adb connect <shield-ip>` and `adb install -r ZuoKTV.apk`.

## Remote control

| Button | Does |
|---|---|
| OK / Play-Pause | Pause or resume |
| ▶ | Vocals 100% → 50% → 0% |
| ◀ | Cycle the pronunciation guides, then lyrics off, then back on |
| ▲ / ▼ | TV volume up / down (10% steps, up to 150%) |
| Fast-forward / Next | Skip the song |
| Back, Menu, or hold OK | Settings panel on the right (the song keeps playing); Back again closes it |
| Home | Leave the app |

## How it works

The app joins the PC's WebSocket as the TV (`/ws?role=tv`), the same way the browser TV page does. If a browser TV page is opened later it takes over playback, and the app offers to take it back. For each song it copies the two stems (`/media/<id>/vocals` and `/media/<id>/no_vocals`, a few MB each) and mixes them itself, so the Vocals and Music sliders, key (±6 semitones, tempo unchanged) and speed (pitch unchanged) work as on the browser TV. The music video streams from `/media/<id>/video.mp4`, and the TV reports progress and the end of each song back to the PC.

## Build

Needs JDK 17+ and the Android SDK (platform 35).

```bash
cd android
./gradlew testDebugUnitTest assembleRelease   # app/build/outputs/apk/release/app-release.apk
```

Every push that changes `android/` builds the APK on GitHub Actions and publishes it to the `android-latest` release. The APK is signed with `app/zuoktv.keystore`, which is kept in the repository on purpose: it only lets each build install over the last one, and protects nothing secret.
