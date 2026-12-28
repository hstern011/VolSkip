package com.volskip;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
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
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * With music playing: Volume Up -> next track, Volume Down -> previous track, triggered by either
 *
 *  - HOLD: a long press, screen on only. Uses Android's hidden
 *    MediaSessionManager.setOnVolumeKeyLongPressListener API (adb-granted permission), which routes
 *    only long presses to us. Android only detects long presses while the screen is on, so we listen
 *    only then; with the screen off the keys are left alone.
 *
 *  - DOUBLE: two presses in the same direction within DOUBLE_PRESS_MS, screen on or off. We can't see
 *    the keys with the screen off, but we can see the music volume change each press causes. On a
 *    double press we put the volume back to where it was and skip.
 */
public class VolSkipService extends AccessibilityService
        implements SharedPreferences.OnSharedPreferenceChangeListener {
    static final String PREFS = "volskip", MODE = "mode", HOLD = "hold", DOUBLE = "double";

    private static final String TAG = "VolSkip";
    private static final String LISTENER_CLASS =
            "android.media.session.MediaSessionManager$OnVolumeKeyLongPressListener";
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final long DOUBLE_PRESS_MS = 400, MIN_GAP_MS = 120, CONFIRM_MS = 150;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audio;
    private PowerManager power;
    private Vibrator vibrator;
    private MediaSessionManager sessions;
    private SharedPreferences prefs;
    private Method setListener; // null if the hidden API or the adb permission isn't available
    private Object listener;

    // Double-press state
    private int lastDirection, volumeBefore;
    private int knownVolume;
    private long lastPressAt, lastStepAt;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (VOLUME_CHANGED.equals(i.getAction())) onVolumeChanged(i);
            else updateListener(); // screen on/off
        }
    };

    static boolean isDoubleMode(SharedPreferences p) {
        return DOUBLE.equals(p.getString(MODE, HOLD));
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
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(VOLUME_CHANGED);
        knownVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        updateListener();
        warnIfHoldUnavailable();
        Log.i(TAG, "Started, mode: " + prefs.getString(MODE, HOLD));
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        Log.i(TAG, "Mode: " + p.getString(MODE, HOLD));
        lastPressAt = 0;
        knownVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        handler.removeCallbacks(pendingSkip);
        updateListener();
        warnIfHoldUnavailable();
    }

    private void warnIfHoldUnavailable() {
        if (setListener == null && !isDoubleMode(prefs)) {
            Toast.makeText(this, "VolSkip: hold mode needs the adb grant command (see README), "
                    + "then toggle VolSkip off and on. Double-press mode works without it.", Toast.LENGTH_LONG).show();
        }
    }

    /** Listen for long presses only in hold mode with the screen on; otherwise leave the keys to Android. */
    private void updateListener() {
        if (setListener == null) return;
        boolean on = !isDoubleMode(prefs) && power.isInteractive();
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
        if (steps == 0 || !isDoubleMode(prefs)) return; // includes our own restore below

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
        handler.removeCallbacks(pendingSkip);
        if (prefs != null) {
            unregisterReceiver(receiver);
            prefs.unregisterOnSharedPreferenceChangeListener(this);
        }
        try { if (setListener != null) setListener.invoke(sessions, null, null); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
}
