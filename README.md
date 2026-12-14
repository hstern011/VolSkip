# VolSkip

**Screen off, music playing:**
long-press **Volume Up** → next track, long-press **Volume Down** → previous track.
Short presses change volume as normal, and holding a key still ramps the volume when
the screen is on or nothing is playing. You'll feel a vibration when it skips.

No screens, no internet, and nothing polling in the background. Android's media
system tells the app about long presses; the app does nothing between them.

## 1. Build the APK
- **GitHub:** every push builds it. **Actions** tab → open the latest "Build APK" run → download `VolSkip-apk`.
- **or Android Studio:** open the folder → Build → Build APK(s).

## 2. Install & enable (on the Pixel, Android 13 or later)
1. Install `app-debug.apk`.
2. Settings → Apps → VolSkip → ⋮ (top right) → **Allow restricted settings**.

## 3. One-time permission (needs a computer, once only, survives reboots)
Turn on Settings → System → Developer options → **USB debugging**, plug the phone in, then run:

    adb shell pm grant com.volskip android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER

(`adb` comes with Google's "SDK Platform Tools". You can turn USB debugging off afterwards.)

## 4. Switch it on
Settings → Accessibility → VolSkip → **On**.
If you turned it on before step 3, switch it off and on again.
The accessibility service is only there so Android keeps the app running and restarts it after a reboot.

## Notes
- Skipping only happens with the screen off. To skip with the screen on too, delete
  `power.isInteractive() ||` in `VolSkipService.java`.
- The long-press delay is the system's own (~0.5 s).
- Updating: install the new APK over the old one; the permission is kept. Every build is signed with
  `debug.keystore` in this repo, so builds from GitHub and Android Studio install over each other.
- Uninstalling the app removes the permission; repeat step 3 if you reinstall.
