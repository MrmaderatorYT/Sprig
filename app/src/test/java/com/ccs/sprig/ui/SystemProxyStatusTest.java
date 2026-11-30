package com.ccs.sprig.ui;

import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.ProxyInfo;
import android.net.Uri;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import java.util.Arrays;
import java.util.HashSet;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowConnectivityManager;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, qualifiers="en-w411dp-h891dp-xhdpi", application=SprigApp.class,
        shadows=SystemProxyStatusTest.EffectiveProxyConnectivity.class)
public class SystemProxyStatusTest {
    @Implements(ConnectivityManager.class)
    public static class EffectiveProxyConnectivity extends ShadowConnectivityManager {
        static ProxyInfo effectiveProxy;
        static boolean denied;
        static int reads;
        @Implementation protected ProxyInfo getDefaultProxy() {
            reads++;
            if (denied) throw new SecurityException("fixture");
            return effectiveProxy;
        }
    }

    @Before public void reset() {
        EffectiveProxyConnectivity.effectiveProxy = null;
        EffectiveProxyConnectivity.denied = false;
        EffectiveProxyConnectivity.reads = 0;
        SprigApp.get().getPreferences().edit().putBoolean(BetaNoticeDialog.ACKNOWLEDGED, true)
                .remove("selected_apps").commit();
    }

    @Test public void effectiveDefaultProxyDetectsGlobalConflictEvenWithoutNetworkProxy() {
        ConnectivityManager manager = SprigApp.get().getSystemService(ConnectivityManager.class);
        Shadows.shadowOf(manager).setLinkProperties(manager.getActiveNetwork(), new LinkProperties());
        EffectiveProxyConnectivity.effectiveProxy = ProxyInfo.buildDirectProxy("127.0.0.1", 8080);
        SystemProxyStatus status = SystemProxyStatus.read(SprigApp.get());
        assertEquals(SystemProxyStatus.Kind.LOOPBACK, status.kind);
        assertEquals(1, EffectiveProxyConnectivity.reads);
        assertTrue(status.summary(SprigApp.get()).contains("127.0.0.1:8080"));
        assertEquals(R.string.proxy_loopback_hint, status.explanationResource());
    }

    @Test public void classifiesDirectLoopbackAndUnavailableWithoutAssumingReachability() {
        for (String local : Arrays.asList("127.0.0.1", "127.12.3.4", "localhost", "localhost.", "::1", "0:0:0:0:0:0:0:1"))
            assertEquals(local, SystemProxyStatus.Kind.LOOPBACK, SystemProxyStatus.from(ProxyInfo.buildDirectProxy(local, 8080)).kind);
        assertEquals(SystemProxyStatus.Kind.DIRECT, SystemProxyStatus.from(ProxyInfo.buildDirectProxy("proxy.fixture.test", 3128)).kind);
        assertEquals(SystemProxyStatus.Kind.DIRECT, SystemProxyStatus.from(ProxyInfo.buildDirectProxy("127.attacker.test", 3128)).kind);
        assertEquals(SystemProxyStatus.Kind.NONE, SystemProxyStatus.read(SprigApp.get()).kind);
        EffectiveProxyConnectivity.denied = true;
        assertEquals(SystemProxyStatus.Kind.UNAVAILABLE, SystemProxyStatus.read(SprigApp.get()).kind);
    }

    @Test public void pacAndMalformedHostDoNotExposeCredentialsOrEvaluateUrls() {
        SystemProxyStatus pac = SystemProxyStatus.from(ProxyInfo.buildPacProxy(Uri.parse("https://user:secret@localhost/proxy.pac?token=private")));
        assertEquals(SystemProxyStatus.Kind.PAC, pac.kind);
        assertEquals(SprigApp.get().getString(R.string.proxy_pac), pac.summary(SprigApp.get()));
        assertFalse(pac.summary(SprigApp.get()).contains("secret"));
        SystemProxyStatus invalid = SystemProxyStatus.from(ProxyInfo.buildDirectProxy("user:secret@fixture.test", 8080));
        assertFalse(invalid.summary(SprigApp.get()).contains("secret"));
        assertTrue(invalid.summary(SprigApp.get()).contains(SprigApp.get().getString(R.string.proxy_host_hidden)));
    }

    @Test public void settingsExplainLocalProxyAndRefreshAfterNetworkSettingsReturn() {
        EffectiveProxyConnectivity.effectiveProxy = ProxyInfo.buildDirectProxy("127.0.0.1", 8080);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get(); View root = activity.getWindow().getDecorView();
            find(root, BottomNavigationView.class).setSelectedItemId(105);
            assertNotNull(findText(root, activity.getString(R.string.proxy_loopback, "127.0.0.1", 8080)));
            assertNotNull(findText(root, activity.getString(R.string.proxy_loopback_hint)));
            findText(root, activity.getString(R.string.proxy_open_settings)).performClick();
            Intent opened = Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(Settings.ACTION_WIRELESS_SETTINGS, opened.getAction());
            assertNull(opened.getData()); assertNull(opened.getExtras());
            controller.pause(); EffectiveProxyConnectivity.effectiveProxy = null; controller.resume();
            assertNotNull(findText(root, activity.getString(R.string.proxy_none)));
            assertNull(findText(root, activity.getString(R.string.proxy_loopback, "127.0.0.1", 8080)));
        }
    }

    @Test public void trafficScopeDistinguishesAllAppsFromSelectedAppsAndExcludesSprig() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            assertNotNull(findText(activity.getWindow().getDecorView(), activity.getString(R.string.capture_apps_summary,
                    activity.getString(R.string.ui_all_apps_except_sprig_itself_0f56e))));
        }
        SprigApp.get().getPreferences().edit().putStringSet("selected_apps", new HashSet<>(Arrays.asList(
                "com.ccs.sprig", "com.ccs.sprig.fixture", "fixture.browser"))).commit();
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get(); View root = activity.getWindow().getDecorView();
            assertNotNull(findText(root, activity.getString(R.string.capture_apps_summary, activity.getString(R.string.selected_apps_count, 2))));
            assertNotNull(findText(root, activity.getString(R.string.capture_apps_hint)));
        }
    }

    @Test @Config(qualifiers="uk-rUA-w411dp-h891dp-xhdpi")
    public void ukrainianSettingsShowPacWithoutItsSensitiveUrl() {
        EffectiveProxyConnectivity.effectiveProxy = ProxyInfo.buildPacProxy(Uri.parse("https://fixture.test/secret.pac?token=private"));
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get(); View root = activity.getWindow().getDecorView();
            find(root, BottomNavigationView.class).setSelectedItemId(105);
            assertNotNull(findText(root, "Системний HTTP-проксі"));
            assertNotNull(findText(root, activity.getString(R.string.proxy_pac)));
            assertNotNull(findText(root, activity.getString(R.string.proxy_pac_hint)));
            assertNull(findText(root, EffectiveProxyConnectivity.effectiveProxy.getPacFileUrl().toString()));
        }
    }

    private static View findText(View view, String text) {
        if (view instanceof TextView && ((TextView) view).getText().toString().equals(text)) return view;
        if (view instanceof ViewGroup) for (int i=0;i<((ViewGroup)view).getChildCount();i++) {
            View found=findText(((ViewGroup)view).getChildAt(i),text); if (found!=null) return found;
        }
        return null;
    }
    private static <T> T find(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) for (int i=0;i<((ViewGroup)view).getChildCount();i++) {
            T found=find(((ViewGroup)view).getChildAt(i),type); if (found!=null) return found;
        }
        return null;
    }
}
