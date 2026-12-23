package com.ccs.sprig.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.proxy.CertificateAuthority;
import com.ccs.sprig.core.proxy.ProxyServer;
import com.ccs.sprig.core.rules.MatchReplaceRule;
import java.io.File;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** JVM/Robolectric coverage for the browser trust decision, shared proxy ownership, rule storage and new screens. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = SprigApp.class)
public class ProductionWorkflowTest {
    private static X509Certificate leaf(CertificateAuthority authority, String host) throws Exception {
        return (X509Certificate) authority.serverKeyStore(host).getCertificateChain("leaf")[0];
    }

    private static CertificateAuthority authority(String name) throws Exception {
        File dir = new File(RuntimeEnvironment.getApplication().getCacheDir(), name + System.nanoTime());
        assertTrue(dir.mkdirs());
        return new CertificateAuthority(dir);
    }

    /** A second browser screen could remove the process-wide proxy override under the first one. */
    @Test public void openingTheBrowserAgainReturnsToTheSameScreen() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            BrowserActivity.open(controller.get(), "https://target.test/a");
            android.content.Intent next = Shadows.shadowOf(controller.get()).getNextStartedActivity();
            assertEquals(BrowserActivity.class.getName(), next.getComponent().getClassName());
            assertTrue((next.getFlags() & android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) != 0);
            assertEquals("https://target.test/a", next.getStringExtra(BrowserActivity.EXTRA_URL));
            assertTrue(next.getBooleanExtra(BrowserActivity.EXTRA_LOAD, false));
        }
    }

    /** The SslError/SslCertificate unwrapping around this decision cannot be built under Robolectric and is device-verified only. */
    @Test public void browserAcceptsOnlyAnUnknownIssuerErrorForOwnLeafOfTheRequestedHost() throws Exception {
        CertificateAuthority own = authority("own"), other = authority("other");
        X509Certificate ownLeaf = leaf(own, "target.test");
        assertTrue(BrowserTrust.decide(true, false, "https://target.test/login", ownLeaf, own));
        assertTrue(BrowserTrust.decide(true, false, "wss://target.test:8443/socket", ownLeaf, own));
        assertFalse("leaf for another host", BrowserTrust.decide(true, false, "https://other.test/", ownLeaf, own));
        assertFalse("host only in userinfo", BrowserTrust.decide(true, false, "https://target.test@other.test/", ownLeaf, own));
        assertFalse("foreign CA with the same subject name", BrowserTrust.decide(true, false, "https://target.test/", leaf(other, "target.test"), own));
        assertFalse("date, name or structural error present", BrowserTrust.decide(true, true, "https://target.test/", ownLeaf, own));
        assertFalse("no unknown-issuer error", BrowserTrust.decide(false, false, "https://target.test/", ownLeaf, own));
        assertFalse(BrowserTrust.decide(true, false, "http://target.test/", ownLeaf, own));
        assertFalse(BrowserTrust.decide(true, false, null, ownLeaf, own));
        assertFalse(BrowserTrust.decide(true, false, "https://target.test/", null, own));
        assertFalse(BrowserTrust.decide(true, false, "https://target.test/", ownLeaf, null));
        assertFalse(BrowserTrust.shouldProceed(null, own));
    }

    @Test public void addressBarAcceptsOnlyWebAddresses() {
        assertEquals("https://example.test", BrowserActivity.normalize(" example.test "));
        assertEquals("http://10.0.2.2:8080/a?b=1", BrowserActivity.normalize("http://10.0.2.2:8080/a?b=1"));
        assertEquals("https://localhost:8443/", BrowserActivity.normalize("localhost:8443/"));
        for (String refused : new String[]{"", "two words", "javascript:alert(1)", "file:///data/data/x", "content://x/y", "intent://x#Intent;end",
                "data:text/html,x", "ftp://example.test/", "about:blank", "https://", "blob:https://example.test/1"})
            assertNull(refused, BrowserActivity.normalize(refused));
    }

    @Test public void sharedProxyStopsOnlyWhenItsLastOwnerLeaves() throws Exception {
        SprigApp app = SprigApp.get();
        ProxyServer proxy = app.acquireProxy("vpn");
        try {
            int port = proxy.getPort();
            assertTrue(port > 0);
            assertSame(proxy, app.acquireProxy("browser"));
            assertEquals("a second owner must not restart the listener", port, proxy.getPort());
            app.releaseProxy("vpn");
            assertTrue(app.holdsProxy("browser")); assertFalse(app.holdsProxy("vpn"));
            try (Socket socket = new Socket()) { socket.connect(new InetSocketAddress("127.0.0.1", port), 2000); }
            app.releaseProxy("vpn");
            try (Socket socket = new Socket()) { socket.connect(new InetSocketAddress("127.0.0.1", port), 2000); }
            app.releaseProxy("browser");
            assertTrue("listener must be closed after the last owner released it", refusesConnections(port));
        } finally { app.releaseProxy("vpn"); app.releaseProxy("browser"); }
    }

    /** On Linux a closed listener still takes connections until the thread blocked in accept() returns, so allow it a moment. */
    private static boolean refusesConnections(int port) throws InterruptedException {
        for (int attempt = 0; attempt < 200; attempt++) {
            try (Socket socket = new Socket()) { socket.connect(new InetSocketAddress("127.0.0.1", port), 2000); }
            catch (java.io.IOException refused) { return true; }
            Thread.sleep(10);
        }
        return false;
    }

    @Test public void rulesRoundTripAndDamagedStorageIsNeverHalfApplied() throws Exception {
        List<MatchReplaceRule> rules = Arrays.asList(
                new MatchReplaceRule(MatchReplaceRule.Target.REQUEST_HEADER, true, false, "User-Agent: a", "User-Agent: \"b\" \\ é", "Example.test", "note"),
                new MatchReplaceRule(MatchReplaceRule.Target.RESPONSE_BODY, false, true, "(?i)secure=(\\w+)", "secure=$1x", "", ""));
        List<MatchReplaceRule> decoded = MatchReplaceStore.decode(MatchReplaceStore.encode(rules));
        assertEquals(2, decoded.size());
        for (int i = 0; i < 2; i++) {
            MatchReplaceRule a = rules.get(i), b = decoded.get(i);
            assertEquals(a.target, b.target); assertEquals(a.enabled, b.enabled); assertEquals(a.regex, b.regex);
            assertEquals(a.match, b.match); assertEquals(a.replacement, b.replacement); assertEquals(a.host, b.host); assertEquals(a.comment, b.comment);
        }
        assertTrue(MatchReplaceStore.decode("").isEmpty());
        for (String damaged : new String[]{"{", "{\"version\":2,\"rules\":[]}", "{\"version\":1}",
                "{\"version\":1,\"rules\":[{\"target\":\"REQUEST_BODY\",\"enabled\":true,\"regex\":true,\"match\":\"(\",\"replacement\":\"\"}]}",
                "{\"version\":1,\"rules\":[{\"target\":\"NOPE\",\"enabled\":true,\"regex\":false,\"match\":\"a\",\"replacement\":\"\"}]}"}) {
            try { MatchReplaceStore.decode(damaged); fail(damaged); } catch (IllegalArgumentException expected) { }
        }
        SprigApp app = SprigApp.get();
        SharedPreferences preferences = app.getPreferences();
        ProxyServer proxy = app.getProxy();
        try {
            MatchReplaceStore.save(preferences, rules);
            app.applyMatchReplace();
            assertEquals(2, proxy.getMatchReplaceRules().rules().size()); assertEquals("", app.matchReplaceError());
            preferences.edit().putString(MatchReplaceStore.KEY, "{broken").commit();
            app.applyMatchReplace();
            assertFalse(proxy.getMatchReplaceRules().isActive()); assertFalse(app.matchReplaceError().isEmpty());
        } finally { preferences.edit().remove(MatchReplaceStore.KEY).commit(); app.applyMatchReplace(); }
    }

    @Test public void siteMapAndRuleScreensOpenFromCapturedStateWithoutStartingTheProxy() throws Exception {
        SprigApp app = SprigApp.get();
        app.getStore().clear();
        Exchange exchange = new Exchange();
        exchange.method = "GET"; exchange.url = "https://fixture.invalid/api/items/42?page=1"; exchange.status = 200;
        app.getStore().record(exchange);
        Context context = RuntimeEnvironment.getApplication();
        assertNotNull(context);
        try (ActivityController<SiteMapActivity> controller = Robolectric.buildActivity(SiteMapActivity.class).setup()) {
            long deadline = System.currentTimeMillis() + 5000;
            String text = "";
            while (System.currentTimeMillis() < deadline && !text.contains("fixture.invalid")) {
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                text = allText(controller.get().getWindow().getDecorView());
                Thread.sleep(20);
            }
            assertTrue(text, text.contains("https://fixture.invalid"));
        }
        try (ActivityController<MatchReplaceActivity> controller = Robolectric.buildActivity(MatchReplaceActivity.class).setup()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(controller.get().isFinishing());
        }
        app.getStore().clear();
    }

    @Test public void domMonitorStoresOnlyBoundedWellFormedPageReports() {
        DomMonitor.clear();
        String canary = DomMonitor.canary();
        assertTrue(canary.matches("sprig[a-z0-9]{7}"));
        assertTrue(DomMonitor.script().contains("'" + canary + "'"));
        assertFalse(DomMonitor.script().contains("__CANARY__") || DomMonitor.script().contains("__BRIDGE__"));
        assertTrue(DomMonitor.accept("{\"k\":\"sink\",\"s\":\"element.innerHTML\",\"v\":\"<img src=" + canary + ">\",\"u\":\"https://fixture.invalid/\",\"t\":\"at x\"}"));
        assertFalse("duplicates are dropped", DomMonitor.accept("{\"k\":\"sink\",\"s\":\"element.innerHTML\",\"v\":\"<img src=" + canary + ">\",\"u\":\"https://fixture.invalid/\",\"t\":\"other\"}"));
        assertFalse(DomMonitor.accept("{\"k\":\"exec\",\"s\":\"x\",\"v\":\"y\"}"));
        assertFalse(DomMonitor.accept("{\"k\":\"sink\",\"s\":\"\"}"));
        assertFalse(DomMonitor.accept("not json"));
        assertFalse(DomMonitor.accept(null));
        assertFalse(DomMonitor.accept("{\"k\":\"sink\",\"s\":\"a\",\"v\":\"" + "x".repeat(DomMonitor.MAX_MESSAGE) + "\"}"));
        assertEquals(1, DomMonitor.count());
        for (int i = 0; i < DomMonitor.MAX_FINDINGS + 20; i++) DomMonitor.accept("{\"k\":\"message\",\"s\":\"m" + i + "\",\"v\":\"v\"}");
        assertEquals(DomMonitor.MAX_FINDINGS, DomMonitor.count());
        DomMonitor.clear();
        assertEquals(0, DomMonitor.count());
        assertEquals("https://t.invalid/a?q=1&sprigcanary=" + canary + "#top" + canary, DomMonitor.withCanary("https://t.invalid/a?q=1#top"));
        assertEquals("https://t.invalid/?sprigcanary=" + canary + "#" + canary, DomMonitor.withCanary("https://t.invalid/"));
        assertEquals(DomMonitor.withCanary("https://t.invalid/"), DomMonitor.withCanary(DomMonitor.withCanary("https://t.invalid/")));
    }

    @Test public void newToolScreensOpenWithoutStartingTheProxyOrSendingAnything() throws Exception {
        SprigApp app = SprigApp.get();
        ProxyServer before = app.getProxyIfCreated();
        try (ActivityController<JwtActivity> controller = Robolectric.buildActivity(JwtActivity.class).setup()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(allText(controller.get().getWindow().getDecorView()).contains("JWT"));
        }
        try (ActivityController<SmugglingActivity> controller = Robolectric.buildActivity(SmugglingActivity.class).setup()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(allText(controller.get().getWindow().getDecorView()).contains("CL.TE"));
        }
        try (ActivityController<ParamMinerActivity> controller = Robolectric.buildActivity(ParamMinerActivity.class).setup()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(controller.get().isFinishing());
        }
        assertSame("opening a tool must not create or start the proxy", before, app.getProxyIfCreated());
    }

    private static String allText(android.view.View view) {
        StringBuilder out = new StringBuilder();
        if (view instanceof android.widget.TextView) out.append(((android.widget.TextView) view).getText()).append('\n');
        if (view instanceof androidx.recyclerview.widget.RecyclerView) {
            androidx.recyclerview.widget.RecyclerView list = (androidx.recyclerview.widget.RecyclerView) view;
            list.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY));
            list.layout(0, 0, 1080, 1920);
        }
        if (view instanceof android.view.ViewGroup) { android.view.ViewGroup group = (android.view.ViewGroup) view; for (int i = 0; i < group.getChildCount(); i++) out.append(allText(group.getChildAt(i))); }
        return out.toString();
    }
}
