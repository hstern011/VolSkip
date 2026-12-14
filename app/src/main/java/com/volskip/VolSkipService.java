package com.volskip;

import android.accessibilityservice.AccessibilityService;
import android.media.AudioManager;
import android.media.session.MediaSessionManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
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
 * Screen off + music playing:
 *   long-press Volume Up   -> next track
 *   long-press Volume Down -> previous track
 * Short presses keep changing the volume as normal (Android handles those itself).
 * Other long presses (screen on, or nothing playing) change the volume as usual.
 *
 * Uses Android's hidden MediaSessionManager.setOnVolumeKeyLongPressListener API,
 * which only routes the *long* presses to us.
 */
public class VolSkipService extends AccessibilityService {
    private static final String TAG = "VolSkip";
    private static final String LISTENER_CLASS =
            "android.media.session.MediaSessionManager$OnVolumeKeyLongPressListener";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audio;
    private PowerManager power;
    private Vibrator vibrator;
    private MediaSessionManager sessions;
    private Method setListener;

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
            Object listener = Proxy.newProxyInstance(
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
            setListener.invoke(sessions, listener, handler);
            Log.i(TAG, "Volume long-press listener registered");
        } catch (Throwable t) {
            Log.e(TAG, "Could not register listener", t);
            Toast.makeText(this,
                    "VolSkip: permission missing. Run the adb grant command, then toggle VolSkip off and on.",
                    Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Called for a held key: the initial DOWN (repeat count 0) exactly once, then repeated DOWNs, then UP.
     * Android doesn't change the volume during a long press while we listen, so when we don't skip
     * we step the volume ourselves on every DOWN, like a normal hold.
     */
    private void onLongPress(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return;
        boolean up = e.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP;

        if (power.isInteractive() || !audio.isMusicActive()) { // screen on, or nothing playing
            audio.adjustSuggestedStreamVolume(up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
            return;
        }
        if (e.getRepeatCount() != 0) return; // skip once per hold

        int media = up ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, media));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, media));
        if (vibrator != null) {
            // HARDWARE_FEEDBACK is allowed from background apps; an unlabelled vibration can be dropped.
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK));
        }
    }

    @Override
    public void onDestroy() {
        try { if (setListener != null) setListener.invoke(sessions, null, null); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
}
