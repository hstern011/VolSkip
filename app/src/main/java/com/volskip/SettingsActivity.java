package com.volskip;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

/** One choice: skip by holding or by double-pressing a volume key. Opened from VolSkip's accessibility page. */
public class SettingsActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        SharedPreferences prefs = getSharedPreferences(VolSkipService.PREFS, MODE_PRIVATE);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);

        RadioButton hold = radio(R.string.mode_hold, pad);
        RadioButton dbl = radio(R.string.mode_double, pad);
        RadioGroup group = new RadioGroup(this);
        group.addView(hold);
        group.addView(dbl);
        group.check(VolSkipService.isDoubleMode(prefs) ? dbl.getId() : hold.getId());
        group.setOnCheckedChangeListener((g, id) -> prefs.edit()
                .putString(VolSkipService.MODE, id == dbl.getId() ? VolSkipService.DOUBLE : VolSkipService.HOLD)
                .apply());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.addView(text(R.string.settings_heading, pad));
        root.addView(group);
        root.addView(text(R.string.settings_note, pad));

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);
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
        t.setText(text);
        t.setPadding(0, pad / 2, 0, pad / 2);
        return t;
    }
}
