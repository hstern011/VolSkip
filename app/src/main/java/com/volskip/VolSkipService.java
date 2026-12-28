package com.volskip;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.session.MediaSessionManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.KeyEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import rikka.shizuku.Shizuku;

/**
 * With music playing: Volume Up -> next track, Volume Down -> previous track, triggered by either
 *
 *  - HOLD: a long press, screen on only. Uses Android's hidden
 *    MediaSessionManager.setOnVolumeKeyLongPressListener API (adb-granted permission), which routes
 *    only long presses to us. Android only detects long presses while the screen is on, so we listen
 *    only then; with the screen off the keys are left alone.
 *
 *  - DOUBLE: two presses in the same direction in quick succession, screen on or off. We can't see
 *    the keys with the screen off, but we can see the music volume change each press causes. On a
 *    double press we put the volume back to where it was and skip.
 *
 *  - SHIZUKU: a long press, screen on or off, in any app. Through Shizuku (which runs with adb's
 *    privileges) we read the volume keys' raw input events, time the hold ourselves, and on a long
 *    press skip and, on release, put the volume back to where it was before the press. Android
 *    still handles every press as normal. Falls back to HOLD while Shizuku isn't running.
 */
public class VolSkipService extends AccessibilityService
        implements SharedPreferences.OnSharedPreferenceChangeListener {
    static final String PREFS = "volskip", MODE = "mode", HOLD = "hold", DOUBLE = "double", SHIZUKU = "shizuku";
    /** Shizuku mode: also skip with the screen on (using the hold-mode listener). Off by default. */
    static final String SCREEN_ON = "shizuku_screen_on";

    private static final String TAG = "VolSkip";
    private static final String LISTENER_CLASS =
            "android.media.session.MediaSessionManager$OnVolumeKeyLongPressListener";
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final long DOUBLE_PRESS_MS = 400, MIN_GAP_MS = 120, CONFIRM_MS = 150;
    /** Shell command run through Shizuku: stream the raw events of the input device with the volume keys. */
    private static final String READ_KEYS = "for d in /dev/input/event*; do "
            + "if getevent -pl $d 2>/dev/null | grep -q KEY_VOLUMEUP; then exec cat $d; fi; done";
    private static final int EV_KEY = 1, KEY_VOLUMEDOWN = 114, KEY_VOLUMEUP = 115;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audio;
    private PowerManager power;
    private Vibrator vibrator;
    private MediaSessionManager sessions;
    private SharedPreferences prefs;
    private Method setListener; // null if the hidden API or the adb permission isn't available
    private Object listener;

    // Double-press state
    private int lastDirection, volumeBefore, knownVolume;
    private long lastPressAt, lastStepAt;

    // Shizuku state
    private Process reader; // `cat` of the volume-key input device, running as shell via Shizuku
    private boolean keyHeld, heldUp, skippedThisHold;
    private int settledVolume; // music volume before the current press

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (VOLUME_CHANGED.equals(i.getAction())) onVolumeChanged(i);
            else updateListener(); // screen on/off
        }
    };

    private final Shizuku.OnBinderReceivedListener shizukuStarted = this::updateReader;
    private final Shizuku.OnBinderDeadListener shizukuStopped = this::updateReader;
    private final Shizuku.OnRequestPermissionResultListener shizukuPermission = (code, result) -> updateReader();

    static String mode(SharedPreferences p) {
        return p.getString(MODE, HOLD);
    }

    static boolean shizukuReady() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    protected void onServiceConnected() {
        audio = getSystemService(AudioManager.class);
        power = getSystemService(PowerManager.class);
        vibrator = getSystemService(Vibrator.class);
        sessions = getSystemService(MediaSessionManager.class);
        try {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/media/session/MediaSessionManager");
            Class<?> listenerClass = Class.forName(LISTENER_CLASS);
            setListener = MediaSessionManager.class.getMethod(
                    "setOnVolumeKeyLongPressListener", listenerClass, Handler.class);
            listener = Proxy.newProxyInstance(
                    listenerClass.getClassLoader(), new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "onVolumeKeyLongPress": onLongPress((KeyEvent) args[0]); return null;
                            case "hashCode": return System.identityHashCode(proxy);
                            case "equals": return proxy == args[0];
                            case "toString": return "VolSkipListener";
                            default: return null;
                        }
                    });
            setListener.invoke(sessions, null, null); // throws if the adb permission is missing
        } catch (Throwable t) {
            Log.e(TAG, "Hold mode unavailable", t);
            setListener = null;
        }
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(this);
        knownVolume = settledVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(VOLUME_CHANGED);
        registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        Shizuku.addBinderReceivedListenerSticky(shizukuStarted);
        Shizuku.addBinderDeadListener(shizukuStopped);
        Shizuku.addRequestPermissionResultListener(shizukuPermission);
        updateReader();
        warnIfHoldUnavailable();
        Log.i(TAG, "Started, mode: " + mode(prefs));
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        Log.i(TAG, "Mode: " + mode(p));
        lastPressAt = 0;
        knownVolume = settledVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        handler.removeCallbacks(pendingSkip);
        updateReader();
        warnIfHoldUnavailable();
    }

    private void warnIfHoldUnavailable() {
        if (setListener == null && HOLD.equals(mode(prefs))) {
            Toast.makeText(this, "VolSkip: hold mode needs the adb grant command (see README), "
                    + "then toggle VolSkip off and on. Double-press mode works without it.", Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Listen for long presses with the screen on in hold mode, and in Shizuku mode when "also with the
     * screen on" is ticked or Shizuku isn't running; otherwise leave the keys to Android.
     */
    private void updateListener() {
        if (setListener == null) return;
        String m = mode(prefs);
        boolean on = power.isInteractive() && (HOLD.equals(m)
                || (SHIZUKU.equals(m) && (reader == null || prefs.getBoolean(SCREEN_ON, false))));
        try {
            setListener.invoke(sessions, on ? listener : null, on ? handler : null);
        } catch (Throwable t) {
            Log.e(TAG, "Could not set listener", t);
        }
    }

    /**
     * Hold mode. Called for a held key: the initial DOWN (repeat count 0) exactly once, then repeated
     * DOWNs, then UP. Android doesn't change the volume during a long press while we listen, so when
     * nothing is playing we step the volume ourselves on every DOWN, like a normal hold.
     */
    private void onLongPress(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return;
        boolean up = e.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP;
        if (!audio.isMusicActive()) { // nothing playing: ramp the volume as usual
            audio.adjustSuggestedStreamVolume(up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
            return;
        }
        if (e.getRepeatCount() == 0) skip(up); // skip once per hold
    }

    /**
     * Double-press mode: two music-volume steps in the same direction in quick succession.
     *
     * Android delivers this broadcast to a background app ~0.5 s late and merges any that are still
     * waiting, so two quick presses usually arrive as ONE broadcast. We therefore count steps against
     * the last volume we saw (not the broadcast's own "previous" value): 2 steps at once is a double
     * press. When broadcasts do arrive one per step, two 1-step changes within DOUBLE_PRESS_MS count.
     *
     * Holding a key with the screen on also makes quick steps (one ~0.25 s after the press, then one
     * every ~0.05 s): steps closer than MIN_GAP_MS, or 3+ at once, mean a held key. A double press
     * only skips if no further step follows within CONFIRM_MS.
     */
    private void onVolumeChanged(Intent i) {
        if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return;
        int now = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
        int steps = now - knownVolume, before = knownVolume;
        knownVolume = now;
        if (!keyHeld) settledVolume = now; // Shizuku mode: volume changed by a short press or the slider
        if (steps == 0 || !DOUBLE.equals(mode(prefs))) return; // includes our own restore below

        handler.removeCallbacks(pendingSkip); // any further step cancels a pending skip
        long t = SystemClock.uptimeMillis(), gap = t - lastStepAt;
        lastStepAt = t;
        if (gap < MIN_GAP_MS || Math.abs(steps) > 2 || !audio.isMusicActive()) { // held key, or no music
            lastPressAt = 0;
            return;
        }
        int direction = Integer.signum(steps);
        if (Math.abs(steps) == 2 || (direction == lastDirection && t - lastPressAt < DOUBLE_PRESS_MS)) {
            if (Math.abs(steps) == 2) volumeBefore = before;
            lastDirection = direction;
            lastPressAt = 0;
            handler.postDelayed(pendingSkip, CONFIRM_MS);
        } else {
            lastDirection = direction;
            lastPressAt = t;
            volumeBefore = before;
        }
    }

    private final Runnable pendingSkip = () -> {
        knownVolume = volumeBefore;
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBefore, 0);
        skip(lastDirection > 0);
    };

    /** Run a shell command as Shizuku's shell user. */
    private static Process shell(String command) throws Exception {
        // Shizuku.newProcess is private in API 13 but is the simplest way to run one shell command.
        Method newProcess = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        return (Process) newProcess.invoke(null, new String[]{"sh", "-c", command}, null, null);
    }

    /** Shizuku mode: start or stop the raw key reader to match the mode and Shizuku's state. */
    private void updateReader() {
        boolean want = SHIZUKU.equals(mode(prefs)) && shizukuReady();
        if (want && reader == null) {
            try {
                Process p = shell(READ_KEYS);
                reader = p;
                new Thread(() -> readKeys(p), "VolSkipKeys").start();
                Log.i(TAG, "Reading volume keys via Shizuku");
            } catch (Throwable t) {
                Log.e(TAG, "Could not start Shizuku key reader", t);
            }
        } else if (!want && reader != null) {
            reader.destroy();
            reader = null;
        }
        updateListener();
    }

    /** Runs on a background thread: parse struct input_event (64-bit: 16-byte time, type, code, value). */
    private void readKeys(Process p) {
        byte[] b = new byte[24];
        ByteBuffer ev = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(p.getInputStream()))) {
            while (true) {
                in.readFully(b);
                int type = ev.getShort(16), code = ev.getShort(18), value = ev.getInt(20);
                if (type == EV_KEY && (code == KEY_VOLUMEUP || code == KEY_VOLUMEDOWN) && value != 2) {
                    handler.post(() -> onRawKey(code == KEY_VOLUMEUP, value == 1));
                }
            }
        } catch (Throwable t) {
            Log.i(TAG, "Shizuku key reader stopped: " + t);
        }
        handler.post(() -> {
            if (reader == p) {
                reader = null;
                updateListener();
            }
        });
    }

    private void onRawKey(boolean up, boolean down) {
        if (down) {
            // Screen on: leave the press to Android (a normal hold ramps the volume), or to the hold-mode
            // listener if "also with the screen on" is ticked; it skips without ramping the volume.
            if (power.isInteractive()) return;
            keyHeld = true;
            heldUp = up;
            skippedThisHold = false;
            handler.postDelayed(rawLongPress, ViewConfiguration.getLongPressTimeout());
            return;
        }
        if (!keyHeld) return; // release of a press we left alone
        handler.removeCallbacks(rawLongPress);
        keyHeld = false;
        if (skippedThisHold) {
            skippedThisHold = false;
            restoreVolume();
        } else {
            handler.postDelayed(() -> { // a normal press: remember the volume it set
                if (!keyHeld) settledVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            }, 200);
        }
    }

    private final Runnable rawLongPress = () -> {
        if (!audio.isMusicActive()) return; // nothing playing: let the hold behave as normal
        skippedThisHold = true;
        skip(heldUp);
    };

    /**
     * After a skip, undo the volume change the hold caused. Android 15+ ignores volume changes from
     * background apps ("audio hardening"), so we press the opposite volume key the right number of
     * times through Shizuku's shell instead: Android then changes the volume itself.
     */
    private void restoreVolume() {
        int steps = audio.getStreamVolume(AudioManager.STREAM_MUSIC) - settledVolume;
        if (steps == 0) return;
        String key = steps > 0 ? " KEYCODE_VOLUME_DOWN" : " KEYCODE_VOLUME_UP";
        try {
            shell("input keyevent" + key.repeat(Math.abs(steps)));
        } catch (Throwable t) {
            Log.e(TAG, "Could not restore volume", t);
        }
    }

    private void skip(boolean next) {
        int media = next ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, media));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, media));
        Log.i(TAG, next ? "Skipped to next track" : "Skipped to previous track");
        if (vibrator != null) {
            // HARDWARE_FEEDBACK is allowed from background apps; an unlabelled vibration can be dropped.
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK));
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (prefs != null) {
            unregisterReceiver(receiver);
            prefs.unregisterOnSharedPreferenceChangeListener(this);
            Shizuku.removeBinderReceivedListener(shizukuStarted);
            Shizuku.removeBinderDeadListener(shizukuStopped);
            Shizuku.removeRequestPermissionResultListener(shizukuPermission);
        }
        if (reader != null) reader.destroy();
        try { if (setListener != null) setListener.invoke(sessions, null, null); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
}
