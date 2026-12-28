package com.volskip;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

/** Choose how to skip: hold, double-press, or hold via Shizuku. Opened from VolSkip's accessibility page. */
public class SettingsActivity extends Activity {
    private TextView shizukuStatus;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        SharedPreferences prefs = getSharedPreferences(VolSkipService.PREFS, MODE_PRIVATE);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);

        RadioButton hold = radio(R.string.mode_hold, pad);
        RadioButton dbl = radio(R.string.mode_double, pad);
        RadioButton shizuku = radio(R.string.mode_shizuku, pad);
        RadioGroup group = new RadioGroup(this);
        group.addView(hold);
        group.addView(dbl);
        group.addView(shizuku);
        String mode = VolSkipService.mode(prefs);
        group.check(VolSkipService.DOUBLE.equals(mode) ? dbl.getId()
                : VolSkipService.SHIZUKU.equals(mode) ? shizuku.getId() : hold.getId());
        group.setOnCheckedChangeListener((g, id) -> {
            prefs.edit().putString(VolSkipService.MODE, id == dbl.getId() ? VolSkipService.DOUBLE
                    : id == shizuku.getId() ? VolSkipService.SHIZUKU : VolSkipService.HOLD).apply();
            if (id == shizuku.getId()) requestShizuku();
        });
        shizuku.setOnClickListener(v -> requestShizuku()); // re-tap to retry the permission

        CheckBox screenOn = new CheckBox(this);
        screenOn.setText(R.string.shizuku_screen_on);
        screenOn.setPadding(pad / 2, pad / 2, 0, pad / 2);
        screenOn.setChecked(prefs.getBoolean(VolSkipService.SCREEN_ON, false));
        screenOn.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(VolSkipService.SCREEN_ON, on).apply());

        shizukuStatus = text(0, pad);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.addView(text(R.string.settings_heading, pad));
        root.addView(group);
        root.addView(screenOn);
        root.addView(shizukuStatus);
        root.addView(text(R.string.settings_note, pad));

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);
        Shizuku.addRequestPermissionResultListener(permissionResult);
    }

    private final Shizuku.OnRequestPermissionResultListener permissionResult = (code, result) -> updateStatus();

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionResult);
        super.onDestroy();
    }

    private void requestShizuku() {
        try {
            if (Shizuku.pingBinder() && !VolSkipService.shizukuReady()) Shizuku.requestPermission(0);
        } catch (Throwable ignored) { }
        updateStatus();
    }

    private void updateStatus() {
        boolean running;
        try { running = Shizuku.pingBinder(); } catch (Throwable t) { running = false; }
        shizukuStatus.setText(!running ? R.string.shizuku_not_running
                : VolSkipService.shizukuReady() ? R.string.shizuku_ready : R.string.shizuku_no_permission);
    }

    private RadioButton radio(int text, int pad) {
        RadioButton b = new RadioButton(this);
        b.setId(View.generateViewId());
        b.setText(text);
        b.setPadding(pad / 2, pad / 2, 0, pad / 2);
        return b;
    }

    private TextView text(int text, int pad) {
        TextView t = new TextView(this);
        if (text != 0) t.setText(text);
        t.setPadding(0, pad / 2, 0, pad / 2);
        return t;
    }
}
