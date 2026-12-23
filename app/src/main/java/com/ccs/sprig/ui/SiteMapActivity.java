package com.ccs.sprig.ui;

import android.os.Bundle;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import com.ccs.sprig.R;
import com.google.android.material.button.MaterialButton;

/** Stand-alone site map screen; the same passive panel is embedded in the Target page of the main window. */
public final class SiteMapActivity extends AppCompatActivity {
    private SiteMapPanel panel;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        LinearLayout root = SprigViews.column(this);
        root.setBackgroundColor(SprigViews.BACKGROUND);
        SprigViews.applyInsets(root, 16);
        MaterialButton back = SprigViews.textButton(this, "‹ " + getString(R.string.sitemap_title));
        back.setOnClickListener(v -> finish());
        root.addView(back, new LinearLayout.LayoutParams(-2, -2));
        panel = new SiteMapPanel(this, state, null);
        root.addView(panel.view(), new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        SprigNavigation.attach(this, SprigNavigation.TARGET);
    }

    @Override protected void onStart() { super.onStart(); panel.start(); }
    @Override protected void onStop() { panel.stop(); super.onStop(); }
    @Override protected void onDestroy() { panel.destroy(); super.onDestroy(); }
    @Override protected void onSaveInstanceState(@NonNull Bundle out) { panel.save(out); super.onSaveInstanceState(out); }
}
