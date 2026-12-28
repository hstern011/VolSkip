package com.volskip;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
 * Screen on + music playing (locked or unlocked):
 *   long-press Volume Up   -> next track
 *   long-press Volume Down -> previous track
 * Short presses change the volume as normal. With nothing playing, holding a key ramps the volume.
 *
 * Uses Android's hidden MediaSessionManager.setOnVolumeKeyLongPressListener API, which routes only
 * *long* presses to us. Android only detects long presses while the screen is on, so we listen only
 * then; with the screen off the volume keys are left completely alone.
 */
public class VolSkipService extends AccessibilityService {
    private static final String TAG = "VolSkip";
    private static final String LISTENER_CLASS =
            "android.media.session.MediaSessionManager$OnVolumeKeyLongPressListener";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audio;
    private Vibrator vibrator;
    private MediaSessionManager sessions;
    private Method setListener;
    private Object listener;

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            listen(Intent.ACTION_SCREEN_ON.equals(i.getAction()));
        }
    };

    @Override
    protected void onServiceConnected() {
        audio = getSystemService(AudioManager.class);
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
            Log.e(TAG, "Could not set up listener", t);
            setListener = null;
            Toast.makeText(this,
                    "VolSkip: permission missing. Run the adb grant command, then toggle VolSkip off and on.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screen, f, Context.RECEIVER_NOT_EXPORTED);
        listen(getSystemService(PowerManager.class).isInteractive());
    }

    /** Start listening for long presses (screen on) or stop, leaving the keys to Android (screen off). */
    private void listen(boolean on) {
        try {
            setListener.invoke(sessions, on ? listener : null, on ? handler : null);
            Log.i(TAG, on ? "Listening for long presses" : "Not listening (screen off)");
        } catch (Throwable t) {
            Log.e(TAG, "Could not set listener", t);
        }
    }

    /**
     * Called for a held key: the initial DOWN (repeat count 0) exactly once, then repeated DOWNs, then UP.
     * Android doesn't change the volume during a long press while we listen, so when nothing is playing
     * we step the volume ourselves on every DOWN, like a normal hold.
     */
    private void onLongPress(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return;
        boolean up = e.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP;

        if (!audio.isMusicActive()) { // nothing playing: ramp the volume as usual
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
        if (setListener != null) {
            unregisterReceiver(screen);
            listen(false);
        }
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
}
