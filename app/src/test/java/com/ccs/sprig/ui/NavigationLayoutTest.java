package com.ccs.sprig.ui;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Looper;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.RecyclerView;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.model.Exchange;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.navigation.NavigationBarView;
import com.google.android.material.navigationrail.NavigationRailView;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;

/** Navigation structure on phone and tablet widths. Robolectric geometry; device screenshots are recorded separately. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = SprigApp.class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
public class NavigationLayoutTest {
    private static final String TABLET = "sw600dp-w1280dp-h800dp-land-xhdpi";

    @Before public void acknowledgeNotice() {
        SprigApp.get().getPreferences().edit().putBoolean(BetaNoticeDialog.ACKNOWLEDGED, true).commit();
        RepeaterWorkspace.INSTANCE.clear();
    }

    @After public void clearWorkspace() { RepeaterWorkspace.INSTANCE.clear(); }

    @Test @Config(qualifiers = "w411dp-h891dp-xhdpi")
    public void phoneUsesFiveItemBottomBarAndSettingsInTopBar() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get(); View decor = activity.getWindow().getDecorView();
            assertNull("Phones must not show the rail", find(decor, NavigationRailView.class));
            BottomNavigationView bar = find(decor, BottomNavigationView.class); assertNotNull(bar);
            assertArrayEquals(new int[]{SprigNavigation.OVERVIEW, SprigNavigation.PROXY, SprigNavigation.TARGET, SprigNavigation.REPEATER, SprigNavigation.TOOLS}, ids(bar));
            assertEquals(SprigNavigation.OVERVIEW, bar.getSelectedItemId());
            assertNotNull(findText(decor, activity.getString(R.string.overview_steps_title)));
            layout(decor, 411, 891);
            View gear = decor.findViewById(R.id.sprig_navigation_settings); assertNotNull(gear);
            assertEquals(activity.getString(R.string.nav_settings), gear.getContentDescription().toString());
            assertTrue("Settings action must be a 48dp target", gear.getHeight() >= dp(decor, 48) && gear.getWidth() >= dp(decor, 48));
            gear.performClick(); idle();
            assertEquals("No bottom destination is selected while Settings is open", 0, checked(bar));
            assertNotNull(findText(decor, activity.getString(R.string.settings_scope_moved)));
            bar.setSelectedItemId(SprigNavigation.OVERVIEW); idle();
            assertNotNull("The item selected before Settings must open again", findText(decor, activity.getString(R.string.overview_steps_title)));
            assertEquals(SprigNavigation.OVERVIEW, bar.getSelectedItemId()); assertEquals(1, checked(bar));
            bar.setSelectedItemId(SprigNavigation.TARGET); idle();
            assertEquals(SprigNavigation.TARGET, bar.getSelectedItemId());
            assertNotNull(findText(decor, activity.getString(R.string.sitemap_intro)));
            assertNotNull(findText(decor, activity.getString(R.string.target_edit_scope)));
        }
    }

    @Test @Config(qualifiers = TABLET)
    public void tabletUsesSevenItemRailWithSettingsHeaderAndKeepsMainScreenForToolScreens() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get(); View decor = activity.getWindow().getDecorView();
            assertNull("Tablets must not show the bottom bar", find(decor, BottomNavigationView.class));
            NavigationRailView rail = find(decor, NavigationRailView.class); assertNotNull(rail);
            assertArrayEquals(new int[]{SprigNavigation.OVERVIEW, SprigNavigation.TARGET, SprigNavigation.PROXY, SprigNavigation.REPEATER, SprigNavigation.INTRUDER, SprigNavigation.SCANNER, SprigNavigation.TOOLS}, ids(rail));
            layout(decor, 1280, 800);
            for (int i = 0; i < rail.getMenu().size(); i++) assertTrue("Every rail item stays visible when collapsed", rail.getMenu().getItem(i).isVisible());
            View gear = rail.findViewById(R.id.sprig_navigation_settings); assertNotNull("Settings lives in the rail header", gear);
            gear.performClick(); idle();
            assertEquals(0, checked(rail));
            assertNotNull(findText(decor, activity.getString(R.string.settings_scope_moved)));
            layout(decor, 1280, 800); preview(decor, "nav-tablet-settings");
            rail.setSelectedItemId(SprigNavigation.OVERVIEW); idle();
            assertNotNull(findText(decor, activity.getString(R.string.overview_steps_title)));
            for (int destination : new int[]{SprigNavigation.OVERVIEW, SprigNavigation.TARGET, SprigNavigation.TOOLS}) { rail.setSelectedItemId(destination); layout(decor, 1280, 800); preview(decor, "nav-tablet-" + destination); }
            rail.setSelectedItemId(SprigNavigation.INTRUDER); idle();
            Intent next = Shadows.shadowOf(activity).getNextStartedActivity(); assertNotNull(next);
            assertEquals(IntruderActivity.class.getName(), next.getComponent().getClassName());
            assertTrue((next.getFlags() & Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) != 0);
            assertTrue("A rail switch has no window animation", (next.getFlags() & Intent.FLAG_ACTIVITY_NO_ANIMATION) != 0);
            assertFalse(activity.isFinishing());
        }
    }

    @Test @Config(qualifiers = TABLET)
    public void tabletToolScreenKeepsRailAndReturnsToHostedDestinationWithoutFinishing() {
        try (ActivityController<IntruderActivity> controller = Robolectric.buildActivity(IntruderActivity.class).setup()) {
            IntruderActivity activity = controller.get(); View decor = activity.getWindow().getDecorView();
            assertNotNull(decor.findViewById(R.id.sprig_navigation_frame));
            NavigationRailView rail = find(decor, NavigationRailView.class); assertNotNull(rail);
            assertEquals(SprigNavigation.INTRUDER, rail.getSelectedItemId());
            layout(decor, 1280, 800); preview(decor, "nav-tablet-intruder");
            rail.setSelectedItemId(SprigNavigation.PROXY); idle();
            Intent next = Shadows.shadowOf(activity).getNextStartedActivity(); assertNotNull(next);
            assertEquals(MainActivity.class.getName(), next.getComponent().getClassName());
            assertEquals(SprigNavigation.PROXY, next.getIntExtra(SprigNavigation.EXTRA_DESTINATION, -1));
            assertTrue((next.getFlags() & Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) != 0);
            assertTrue("A rail switch has no window animation", (next.getFlags() & Intent.FLAG_ACTIVITY_NO_ANIMATION) != 0);
            assertFalse("Navigating away must not end a running attack", activity.isFinishing());
            assertEquals("This screen keeps its own item until another screen comes to front", SprigNavigation.INTRUDER, rail.getSelectedItemId());
            rail.setSelectedItemId(SprigNavigation.INTRUDER); idle();
            assertNull("Selecting the current tool does not restart it", Shadows.shadowOf(activity).getNextStartedActivity());
        }
    }

    @Test @Config(qualifiers = TABLET)
    public void railSectionsHaveNoCloseButton() {
        try (ActivityController<IntruderActivity> intruder = Robolectric.buildActivity(IntruderActivity.class).setup();
             ActivityController<ScannerActivity> scanner = Robolectric.buildActivity(ScannerActivity.class).setup()) {
            String close = intruder.get().getString(R.string.common_close);
            assertNull(findText(intruder.get().getWindow().getDecorView(), close));
            assertNull(findText(scanner.get().getWindow().getDecorView(), close));
        }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-xhdpi")
    public void phoneToolScreensKeepTheirCloseButton() {
        try (ActivityController<IntruderActivity> intruder = Robolectric.buildActivity(IntruderActivity.class).setup();
             ActivityController<ScannerActivity> scanner = Robolectric.buildActivity(ScannerActivity.class).setup()) {
            String close = intruder.get().getString(R.string.common_close);
            assertNotNull("Without a rail the close button is the visible way back", findText(intruder.get().getWindow().getDecorView(), close));
            assertNotNull(findText(scanner.get().getWindow().getDecorView(), close));
        }
    }

    @Test @Config(qualifiers = "uk-rUA-" + TABLET)
    public void railWidensForLongUkrainianLabelsAtLargeFontScale() {
        RuntimeEnvironment.setFontScale(1.3f);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get(); View decor = activity.getWindow().getDecorView();
            NavigationRailView rail = find(decor, NavigationRailView.class); assertNotNull(rail);
            assertEquals("Інструменти", rail.getMenu().findItem(SprigNavigation.TOOLS).getTitle().toString());
            int width = SprigNavigation.railWidth(activity);
            assertTrue("Long labels at 1.3x must widen the rail beyond the 80dp default", width > dp(decor, 80));
            assertTrue("The rail stays narrow enough for content", width <= dp(decor, 128));
            assertEquals(width, rail.getMinimumWidth());
            layout(decor, 1280, 800);
            assertTrue(rail.getWidth() >= width);
        }
    }

    @Test @Config(qualifiers = TABLET)
    public void railFrameTakesStartInsetSoContentIsNotPaddedTwice() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            NavigationBarView rail = SprigNavigation.create(activity, true, SprigNavigation.OVERVIEW, null);
            View content = new View(activity); final WindowInsetsCompat[] seen = new WindowInsetsCompat[1];
            ViewCompat.setOnApplyWindowInsetsListener(content, (view, insets) -> { seen[0] = insets; return insets; });
            LinearLayout frame = SprigNavigation.frame(activity, rail, content);
            WindowInsetsCompat insets = new WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(48, 24, 0, 16)).build();
            ViewCompat.dispatchApplyWindowInsets(frame, insets);
            assertEquals(48, rail.getPaddingLeft()); assertEquals(24, rail.getPaddingTop()); assertEquals(16, rail.getPaddingBottom());
            assertNotNull(seen[0]);
            Insets passed = seen[0].getInsets(WindowInsetsCompat.Type.systemBars());
            assertEquals("The start inset belongs to the rail", 0, passed.left);
            assertEquals(24, passed.top); assertEquals(16, passed.bottom);
        }
    }

    @Test public void catalogExplainsEveryToolInEnglishAndUkrainianAndOpensDeclaredScreens() throws Exception {
        Context english = RuntimeEnvironment.getApplication();
        Configuration configuration = new Configuration(english.getResources().getConfiguration()); configuration.setLocale(new Locale("uk", "UA"));
        Context ukrainian = english.createConfigurationContext(configuration);
        for (ToolCatalog.Tool tool : ToolCatalog.ALL) {
            for (Context context : new Context[]{english, ukrainian}) {
                for (int text : new int[]{tool.title, tool.what, tool.when, tool.group.title, tool.group.detail, tool.kind.label})
                    assertFalse(context.getString(text).trim().isEmpty());
                // Only the inline Decoder card has no open action.
                if (tool != ToolCatalog.DECODER) assertFalse(context.getString(tool.open).trim().isEmpty()); else assertEquals(0, tool.open);
            }
            assertNotEquals("When-to-use text must be translated: " + english.getString(tool.title), english.getString(tool.when), ukrainian.getString(tool.when));
            if (tool.screen != null) {
                assertNotNull(english.getPackageManager().getActivityInfo(new ComponentName(english, tool.screen), 0));
                assertSame(tool, ToolCatalog.forScreen(tool.screen));
            }
        }
        assertEquals("Огляд", ukrainian.getString(R.string.nav_overview));
        assertEquals("Scope: 3 хости", ukrainian.getResources().getQuantityString(R.plurals.target_scope_hosts, 3, 3));
    }

    @Test @Config(qualifiers = TABLET)
    public void tabletHistoryShowsSelectedExchangeBesideListAndSendsItToRepeater() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            Exchange exchange = new Exchange(); exchange.id = 1; exchange.timeMillis = System.currentTimeMillis();
            exchange.method = "GET"; exchange.url = "https://fixture.test/api/status"; exchange.status = 200; exchange.durationMillis = 24; exchange.protocol = "HTTP/1.1";
            exchange.requestHeaders = "GET /api/status HTTP/1.1\r\nHost: fixture.test\r\n\r\n";
            exchange.responseHeaders = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n";
            exchange.responseBody = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            SprigApp.get().getStore().record(exchange);
            MainActivity activity = controller.get(); View decor = activity.getWindow().getDecorView();
            activity.showDestination(SprigNavigation.PROXY); Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400));
            layout(decor, 1280, 800);
            assertNotNull(findText(decor, activity.getString(R.string.history_detail_empty)));
            RecyclerView list = find(decor, RecyclerView.class); assertNotNull(list); assertTrue(list.getChildCount() > 0);
            list.getChildAt(0).performClick(); idle(); layout(decor, 1280, 800);
            assertNull("Tablet shows the exchange in the side pane, not a dialog", ShadowDialog.getLatestDialog());
            preview(decor, "nav-tablet-proxy-detail");
            View send = findText(decor, activity.getString(R.string.action_send_repeater)); assertNotNull(send);
            assertNotNull(findText(decor, activity.getString(R.string.action_send_scanner)));
            send.performClick(); idle();
            assertEquals(SprigNavigation.REPEATER, find(decor, NavigationRailView.class).getSelectedItemId());
            assertEquals("https://fixture.test/api/status", RepeaterWorkspace.INSTANCE.current().url);
            assertNotNull("Request and response headings mark the two panes", findText(decor, activity.getString(R.string.ui_request_4aed0)));
            assertNotNull(findText(decor, activity.getString(R.string.ui_response_6e617)));
            layout(decor, 1280, 800); preview(decor, "nav-tablet-repeater");
        }
    }

    @Test public void destinationFromToolScreenIsAppliedOnceAndSavedPageWinsOnRecreate() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            controller.newIntent(new Intent(RuntimeEnvironment.getApplication(), MainActivity.class).putExtra(SprigNavigation.EXTRA_DESTINATION, SprigNavigation.TARGET)); idle();
            MainActivity activity = controller.get(); View decor = activity.getWindow().getDecorView();
            assertNotNull(findText(decor, activity.getString(R.string.sitemap_intro)));
            assertFalse(activity.getIntent().hasExtra(SprigNavigation.EXTRA_DESTINATION));
            find(decor, NavigationBarView.class).setSelectedItemId(SprigNavigation.TOOLS); idle();
            controller.recreate(); idle();
            MainActivity recreated = controller.get();
            assertNotNull(findText(recreated.getWindow().getDecorView(), recreated.getString(R.string.page_tools_subtitle)));
            assertEquals(SprigNavigation.TOOLS, find(recreated.getWindow().getDecorView(), NavigationBarView.class).getSelectedItemId());
        }
    }

    private static int[] ids(NavigationBarView bar) { Menu menu = bar.getMenu(); int[] ids = new int[menu.size()]; for (int i = 0; i < ids.length; i++) ids[i] = menu.getItem(i).getItemId(); return ids; }
    private static int checked(NavigationBarView bar) { int count = 0; for (int i = 0; i < bar.getMenu().size(); i++) if (bar.getMenu().getItem(i).isChecked()) count++; return count; }
    private static void idle() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }
    private static int dp(View view, int value) { return Math.round(value * view.getResources().getDisplayMetrics().density); }
    private static void layout(View view, int widthDp, int heightDp) { idle(); int width = dp(view, widthDp), height = dp(view, heightDp); view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)); view.layout(0, 0, width, height); idle(); }
    private static void preview(View view, String name) {
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(view.getWidth(), view.getHeight(), android.graphics.Bitmap.Config.ARGB_8888); view.draw(new android.graphics.Canvas(bitmap));
        java.io.File directory = new java.io.File("build/test-previews"); assertTrue(directory.isDirectory() || directory.mkdirs());
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(new java.io.File(directory, name + ".png"))) { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)); } catch (java.io.IOException error) { throw new AssertionError(error); }
        bitmap.recycle();
    }
    private static View findText(View view, String text) { if (view instanceof TextView && ((TextView) view).getText().toString().equals(text)) return view; if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) { View result = findText(((ViewGroup) view).getChildAt(i), text); if (result != null) return result; } return null; }
    private static <T> T find(View view, Class<T> type) { if (type.isInstance(view)) return type.cast(view); if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) { T result = find(((ViewGroup) view).getChildAt(i), type); if (result != null) return result; } return null; }
}
