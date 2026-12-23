package com.ccs.sprig.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import androidx.annotation.StringRes;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.ccs.sprig.R;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.navigation.NavigationBarView;
import com.google.android.material.navigationrail.NavigationRailView;

/**
 * One navigation model for every screen, modelled on the tool layout of desktop web-testing suites. Below 600dp the
 * main window shows a five-item bottom bar; from 600dp a seven-item navigation rail sits at the start edge of the main
 * window and of every tool screen, so a running Intruder attack or scan stays one tap away. Navigation only moves
 * between screens: it never starts capture, sends a request or finishes a tool screen.
 */
final class SprigNavigation {
    static final int OVERVIEW = 101, PROXY = 102, REPEATER = 103, TOOLS = 104, SETTINGS = 105, TARGET = 106, INTRUDER = 107, SCANNER = 108;
    static final String EXTRA_DESTINATION = "com.ccs.sprig.destination";
    static final int RAIL_MIN_WIDTH_DP = 600;
    private static final int[] COMPACT = {OVERVIEW, PROXY, TARGET, REPEATER, TOOLS};
    private static final int[] RAIL = {OVERVIEW, TARGET, PROXY, REPEATER, INTRUDER, SCANNER, TOOLS};

    /** Shows a destination hosted by the current window; returns false when it cannot be shown there. */
    interface Host { boolean show(int destination); }

    private SprigNavigation() { }

    static boolean useRail(Context context) { return context.getResources().getConfiguration().screenWidthDp >= RAIL_MIN_WIDTH_DP; }

    static boolean hostedByMain(int destination) { return destination != INTRUDER && destination != SCANNER; }

    static int[] items(boolean rail) { return (rail ? RAIL : COMPACT).clone(); }

    @StringRes static int label(int destination) {
        switch (destination) {
            case PROXY: return R.string.nav_proxy;
            case TARGET: return R.string.nav_target;
            case REPEATER: return R.string.nav_repeater;
            case INTRUDER: return R.string.nav_intruder;
            case SCANNER: return R.string.nav_scanner;
            case TOOLS: return R.string.nav_tools;
            case SETTINGS: return R.string.nav_settings;
            default: return R.string.nav_overview;
        }
    }

    static GlyphDrawable.Kind icon(int destination) {
        switch (destination) {
            case PROXY: return GlyphDrawable.Kind.TRAFFIC;
            case TARGET: return GlyphDrawable.Kind.TARGET;
            case REPEATER: return GlyphDrawable.Kind.SEND;
            case INTRUDER: return GlyphDrawable.Kind.INTRUDER;
            case SCANNER: return GlyphDrawable.Kind.SCANNER;
            case TOOLS: return GlyphDrawable.Kind.TOOLS;
            case SETTINGS: return GlyphDrawable.Kind.SETTINGS;
            default: return GlyphDrawable.Kind.DASHBOARD;
        }
    }

    /**
     * Builds the bottom bar or the rail with {@code current} selected. A destination the window cannot host opens its own
     * screen; {@code host} may be null for tool screens, which host none.
     */
    static NavigationBarView create(Activity activity, boolean rail, int current, Host host) {
        NavigationBarView bar = rail ? new NavigationRailView(activity) : new BottomNavigationView(activity);
        bar.setId(rail ? R.id.sprig_navigation_rail : R.id.sprig_navigation_bar);
        bar.setBackgroundColor(SprigViews.SURFACE);
        bar.setLabelVisibilityMode(NavigationBarView.LABEL_VISIBILITY_LABELED);
        ColorStateList colors = new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{SprigViews.PRIMARY, SprigViews.MUTED});
        bar.setItemIconTintList(colors);
        bar.setItemTextColor(colors);
        bar.setItemActiveIndicatorColor(ColorStateList.valueOf(SprigViews.PRIMARY_DARK));
        bar.setItemIconSize(SprigViews.dp(activity, 22));
        int order = 0;
        for (int destination : items(rail))
            bar.getMenu().add(Menu.NONE, destination, order++, activity.getString(label(destination)))
                    .setIcon(new GlyphDrawable(icon(destination), SprigViews.TEXT, SprigViews.dp(activity, 23)));
        if (rail) {
            NavigationRailView railView = (NavigationRailView) bar;
            railView.addHeaderView(settingsButton(activity, current == SETTINGS, host));
            // Long labels (for example Ukrainian "Інструменти" or large fonts) widen the rail instead of touching its edges.
            railView.setMinimumWidth(railWidth(activity));
            railView.setLabelMaxLines(2);
        }
        select(bar, current);
        bar.setOnItemSelectedListener(item -> navigate(activity, item.getItemId(), host));
        // While Settings (or a sub-screen) is open no item is checked, but the bar still reports the last one as selected.
        // Tapping it then arrives as a reselect, so it must still navigate; each host ignores a tap on the page it shows.
        bar.setOnItemReselectedListener(item -> navigate(activity, item.getItemId(), host));
        return bar;
    }

    /** Collapsed rail width: 80dp, or the widest label at the current font scale plus side padding, up to 128dp. */
    static int railWidth(Context context) {
        android.text.TextPaint paint = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12, context.getResources().getDisplayMetrics()));
        paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD); paint.setLetterSpacing(0.05f);
        float widest = 0;
        for (int destination : RAIL) widest = Math.max(widest, paint.measureText(context.getString(label(destination))));
        int wanted = (int) Math.ceil(widest) + SprigViews.dp(context, 24);
        return Math.max(SprigViews.dp(context, 80), Math.min(SprigViews.dp(context, 128), wanted));
    }

    /** Marks a destination without dispatching it; a destination outside the bar (Settings) leaves no item selected. */
    static void select(NavigationBarView bar, int destination) {
        Menu menu = bar.getMenu();
        MenuItem target = menu.findItem(destination);
        menu.setGroupCheckable(Menu.NONE, true, false);
        for (int i = 0; i < menu.size(); i++) menu.getItem(i).setChecked(false);
        if (target != null) target.setChecked(true);
        menu.setGroupCheckable(Menu.NONE, true, true);
        View header = bar instanceof NavigationRailView ? ((NavigationRailView) bar).getHeaderView() : null;
        if (header instanceof MaterialButton) styleSettings((MaterialButton) header, destination == SETTINGS);
    }

    /** @return true when the bar should mark the destination selected (it is shown in this window). */
    static boolean navigate(Activity activity, int destination, Host host) {
        // A refusal by the main window (for example an invalid Repeater draft) keeps the current page.
        if (host != null && hostedByMain(destination)) return host.show(destination);
        open(activity, destination);
        return false;
    }

    /** Opens a destination from any screen. Existing screens are brought forward, never recreated or finished. */
    static void open(Activity activity, int destination) {
        Class<?> screen = destination == INTRUDER ? IntruderActivity.class : destination == SCANNER ? ScannerActivity.class : MainActivity.class;
        if (activity.getClass() == screen && !hostedByMain(destination)) return;
        Intent intent = new Intent(activity, screen).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        if (screen == MainActivity.class) intent.putExtra(EXTRA_DESTINATION, destination);
        start(activity, intent);
    }

    /**
     * Starts or brings forward another section. With the rail the switch is instant, like a page change in the main
     * window, so the rail does not slide with the screen.
     */
    static void start(Context context, Intent intent) {
        Activity activity = context instanceof Activity ? (Activity) context : null;
        boolean instant = activity != null && useRail(activity);
        if (instant) intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        context.startActivity(intent);
        if (instant && android.os.Build.VERSION.SDK_INT < 34) skipPendingTransition(activity);
    }

    @SuppressWarnings("deprecation") // Replaced by overrideActivityTransition from API 34, which still() uses.
    private static void skipPendingTransition(Activity activity) { activity.overridePendingTransition(0, 0); }

    /**
     * With the rail, a screen opens, comes forward and closes without a window animation. From API 34 this also covers
     * screens opened by other buttons and the back gesture; before API 34 only {@link #start} switches are instant.
     */
    static void still(Activity activity) {
        if (!useRail(activity) || android.os.Build.VERSION.SDK_INT < 34) return;
        activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0);
        activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0);
    }

    /** Reads a destination requested by {@link #open}; unknown values fall back to {@code fallback}. */
    static int requested(Intent intent, int fallback) {
        int value = intent == null ? fallback : intent.getIntExtra(EXTRA_DESTINATION, fallback);
        return value >= OVERVIEW && value <= TARGET ? value : fallback;
    }

    /**
     * On a window at least 600dp wide, puts the rail at the start edge of a tool screen. Call right after
     * {@code setContentView}; the screen's own inset handling keeps working, without the start-edge inset the rail takes.
     */
    static void attach(Activity activity, int current) {
        if (!useRail(activity)) return;
        still(activity);
        ViewGroup host = activity.findViewById(android.R.id.content);
        if (host == null || host.getChildCount() != 1 || host.getChildAt(0).getId() == R.id.sprig_navigation_frame) return;
        View content = host.getChildAt(0);
        host.removeViewAt(0);
        host.addView(frame(activity, create(activity, true, current, null), content), new FrameLayout.LayoutParams(-1, -1));
    }

    /** Rail plus content. The rail takes the start, top and bottom system insets; content receives the rest. */
    static LinearLayout frame(Context context, NavigationBarView rail, View content) {
        LinearLayout frame = new LinearLayout(context);
        frame.setId(R.id.sprig_navigation_frame);
        frame.setOrientation(LinearLayout.HORIZONTAL);
        frame.setBackgroundColor(SprigViews.BACKGROUND);
        frame.addView(rail, new LinearLayout.LayoutParams(-2, -1));
        frame.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
        ViewCompat.setOnApplyWindowInsetsListener(frame, (view, insets) -> {
            Insets edge = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            boolean rtl = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            rail.setPadding(rtl ? 0 : edge.left, edge.top, rtl ? edge.right : 0, edge.bottom);
            ViewCompat.dispatchApplyWindowInsets(content, insets.inset(rtl ? 0 : edge.left, 0, rtl ? edge.right : 0, 0));
            return WindowInsetsCompat.CONSUMED;
        });
        return frame;
    }

    private static MaterialButton settingsButton(Activity activity, boolean selected, Host host) {
        MaterialButton button = new MaterialButton(activity);
        button.setId(R.id.sprig_navigation_settings);
        button.setContentDescription(activity.getString(R.string.nav_settings));
        button.setIcon(new GlyphDrawable(GlyphDrawable.Kind.SETTINGS, SprigViews.MUTED, SprigViews.dp(activity, 22)));
        button.setIconSize(SprigViews.dp(activity, 22));
        button.setIconPadding(0);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setInsetTop(0); button.setInsetBottom(0);
        int size = SprigViews.dp(activity, 56);
        button.setMinWidth(size); button.setMinimumWidth(size); button.setMinHeight(size); button.setMinimumHeight(size);
        // The rail lays its header out wrap_content and centred; without padding the 56dp minimum keeps the icon centred.
        button.setPadding(0, 0, 0, 0);
        button.setCornerRadius(SprigViews.dp(activity, 16));
        button.setLayoutParams(new ViewGroup.LayoutParams(size, size));
        styleSettings(button, selected);
        button.setOnClickListener(v -> navigate(activity, SETTINGS, host));
        return button;
    }

    private static void styleSettings(MaterialButton button, boolean selected) {
        button.setBackgroundTintList(ColorStateList.valueOf(selected ? SprigViews.PRIMARY_DARK : android.graphics.Color.TRANSPARENT));
        button.setIconTint(ColorStateList.valueOf(selected ? SprigViews.PRIMARY : SprigViews.MUTED));
        button.setSelected(selected);
    }
}
