# VolSkip

Skip tracks with the volume keys while music is playing: **Volume Up** → next track,
**Volume Down** → previous track. Single presses change the volume as normal, and you'll
feel a vibration when it skips. Pick how to skip in Settings → Accessibility → VolSkip → **Settings**:

| | **Hold** (default) | **Double-press** |
|---|---|---|
| Screen off | No: press power first, then hold | Yes |
| With Spotify open on screen | No (Spotify handles the keys itself) | Yes |
| Side effects | With the screen on, a short press changes the volume when you let go | Volume blips and is put back; can't skip forward at full volume or back at zero; two quick presses to change volume will skip |
| Needs the adb command (step 3) | Yes | No |

No internet, and nothing polling in the background. Android tells the app about long presses
(hold) or volume changes (double-press); the app does nothing between them.

## 1. Build the APK
- **GitHub:** every push builds it. **Actions** tab → open the latest "Build APK" run → download `VolSkip-apk`.
- **or Android Studio:** open the folder → Build → Build APK(s).

## 2. Install & enable (on the Pixel, Android 13 or later)
1. Install `app-debug.apk`.
2. Settings → Apps → VolSkip → ⋮ (top right) → **Allow restricted settings**.

## 3. One-time permission (hold mode only; needs a computer, once only, survives reboots)
Turn on Settings → System → Developer options → **USB debugging**, plug the phone in, then run:

    adb shell pm grant com.volskip android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER

(`adb` comes with Google's "SDK Platform Tools". You can turn USB debugging off afterwards.)

## 4. Switch it on
Settings → Accessibility → VolSkip → **On**.
If you turned it on before step 3, switch it off and on again.
The accessibility service is only there so Android keeps the app running and restarts it after a reboot.

## Notes
- Why can't hold work with the screen off? Android only detects long presses on the volume keys
  while the screen is on, so a normal app can't see them with the screen off (that needs root or
  Shizuku). Double-press works around this by watching the volume change instead of the keys.
- Hold mode: while music is playing, holding a key skips instead of ramping the volume; tap
  repeatedly or use the slider. With nothing playing, holding ramps the volume as usual.
  The long-press delay is the system's own (~0.5 s).
- Double-press mode: the two presses must be within 0.4 s.
- Updating: install the new APK over the old one; the permission is kept. Every build is signed with
  `debug.keystore` in this repo, so builds from GitHub and Android Studio install over each other.
- Uninstalling the app removes the permission; repeat step 3 if you reinstall.
