package com.ccs.sprig;

import android.app.Application;
import android.content.SharedPreferences;
import com.ccs.sprig.core.HarExporter;
import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.proxy.ProxyServer;
import com.ccs.sprig.core.rules.MatchReplaceRules;
import com.ccs.sprig.ui.MatchReplaceStore;
import com.ccs.sprig.core.http3.Http3Client;
import com.ccs.sprig.vpn.CaptureVpnService;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class SprigApp extends Application {
    private static final long MIB = 1024L * 1024L;
    private static final long MAX_HEAP = Runtime.getRuntime().maxMemory();
    private static SprigApp instance;
    // Conservative retained-storage cap; device-derived tuning remains pending benchmarks.
    private final com.ccs.sprig.core.memory.MemoryBudget memoryBudget=new com.ccs.sprig.core.memory.MemoryBudget(Math.max(8L*MIB,Math.min(48L*MIB,MAX_HEAP/5)));
    private final SessionStore store = new SessionStore(1000, Math.max(4L * MIB, Math.min(24L * MIB, MAX_HEAP / 10L)),memoryBudget);
    private final InterceptController interceptor = new InterceptController();
    private volatile ProxyServer proxy;
    private SharedPreferences preferences;
    private final Set<String> proxyOwners = new HashSet<>();
    private volatile String matchReplaceError = "";
    private final Object sessionLock = new Object();
    private volatile boolean sessionLoaded;
    private volatile java.util.List<com.ccs.sprig.core.session.SessionRule> sessionRules = java.util.Collections.emptyList();
    private volatile com.ccs.sprig.core.session.SessionHandler sessionHandler;
    private volatile String sessionError = "";
    private final com.ccs.sprig.core.session.CookieJar cookieJar = new com.ccs.sprig.core.session.CookieJar(this::inSessionScope);
    private volatile com.ccs.sprig.projects.ProjectJournal.Writer journal;
    private final java.util.function.Consumer<com.ccs.sprig.core.model.Exchange> journalHook = exchange -> { com.ccs.sprig.projects.ProjectJournal.Writer w = journal; if (w != null) w.offer(exchange); };
    public static SprigApp get() { return instance; }
    @Override public void onCreate() {
        super.onCreate(); instance = this;
        preferences = getSharedPreferences("sprig", MODE_PRIVATE);
        // Synchronous on purpose: before any component of this new process exists. One binder call, no I/O.
        CaptureVpnService.clearStaleForeground(this);
    }
    public com.ccs.sprig.core.memory.MemoryBudget getMemoryBudget() { return memoryBudget; }
    public SessionStore getStore() { return store; }
    public InterceptController getInterceptor() { return interceptor; }
    public SharedPreferences getPreferences() { return preferences; }
    /** Lazy construction; CA key generation occurs in proxy worker start, never Application startup. */
    public synchronized ProxyServer getProxy() {
        if (proxy == null) {
            try {
                ProxyServer configured = new ProxyServer(store, interceptor, new File(getNoBackupFilesDir(), "authority"), CaptureVpnService::protectSocket);
                configured.setConnectionLimit(MAX_HEAP <= 128L * MIB ? 2 : MAX_HEAP <= 256L * MIB ? 4 : 8);
                configured.setEmbedderPackage(getPackageName());
                // Android System WebView queries this Google service for form-field predictions by itself; the inspection browser must not.
                configured.setRefusedConnectHosts(java.util.Collections.singleton("content-autofill.googleapis.com"));
                configured.setHttp3Client(new Http3Client(CaptureVpnService::protectSocket));
                proxy = configured;
                applyWebSocketRules();
            } catch (IOException error) {
                throw new IllegalStateException("Cannot open the local certificate authority", error);
            }
            applySettings();
            applyMatchReplace();
        }
        return proxy;
    }
    /**
     * The loopback listener is shared by VPN capture and the in-app browser. Each named owner holds it
     * until release; it stops only when the last owner leaves. Call from a worker thread.
     */
    public ProxyServer acquireProxy(String owner) throws IOException {
        synchronized (proxyOwners) {
            ProxyServer shared = getProxy();
            shared.start(0);
            proxyOwners.add(owner);
            return shared;
        }
    }
    public void releaseProxy(String owner) {
        synchronized (proxyOwners) {
            proxyOwners.remove(owner);
            ProxyServer shared = proxy;
            if (shared != null && proxyOwners.isEmpty()) shared.stop();
        }
    }
    /** Never creates the proxy or its CA; null until some tool needed it. */
    public ProxyServer getProxyIfCreated() { return proxy; }
    public boolean holdsProxy(String owner) { synchronized (proxyOwners) { return proxyOwners.contains(owner); } }
    /** Installs the saved match/replace rules; a damaged saved value disables rewriting and is reported, never half-applied. */
    public void applyMatchReplace() {
        ProxyServer current = proxy;
        if (current == null) return;
        try {
            current.setMatchReplaceRules(new MatchReplaceRules(MatchReplaceStore.load(preferences)));
            matchReplaceError = "";
        } catch (RuntimeException invalid) {
            current.setMatchReplaceRules(MatchReplaceRules.EMPTY);
            matchReplaceError = invalid.getMessage() == null ? invalid.getClass().getSimpleName() : invalid.getMessage();
        }
    }
    public String matchReplaceError() { return matchReplaceError; }

    /** Installs saved WebSocket rewrite rules and the interception filter; damaged values disable them. */
    public void applyWebSocketRules() {
        ProxyServer current = proxy;
        if (current == null) return;
        try {
            current.getWebSockets().setRules(com.ccs.sprig.ui.WebSocketRulesStore.load(preferences));
            current.getWebSockets().interceptor().setFilter(com.ccs.sprig.ui.WebSocketRulesStore.filterDirection(preferences), com.ccs.sprig.ui.WebSocketRulesStore.filterRegex(preferences));
        } catch (RuntimeException invalid) {
            current.getWebSockets().setRules(null);
            current.getWebSockets().interceptor().setFilter(null, null);
        }
    }

    // ---------------------------------------------------------------- session handling

    private boolean inSessionScope(String host) { for (com.ccs.sprig.core.session.SessionRule rule : sessionRules) if (rule.enabled && rule.inScope(host)) return true; return false; }
    private File sessionFile() { return new File(getNoBackupFilesDir(), "session-rules.bin"); }
    /** Loads saved rules once; file I/O and decryption, so worker threads only. */
    public java.util.List<com.ccs.sprig.core.session.SessionRule> getSessionRules() { ensureSessionRules(); return sessionRules; }
    public String sessionError() { return sessionError; }
    public com.ccs.sprig.core.session.CookieJar getCookieJar() { return cookieJar; }
    public com.ccs.sprig.core.session.SessionHandler getSessionHandler() { ensureSessionRules(); return sessionHandler; }
    private void ensureSessionRules() {
        if (sessionLoaded) return;
        synchronized (sessionLock) {
            if (sessionLoaded) return;
            try {
                byte[] saved = com.ccs.sprig.projects.SecureBlob.read(sessionFile(), new com.ccs.sprig.projects.AndroidProjectKey());
                install(saved == null ? java.util.Collections.emptyList() : com.ccs.sprig.core.session.SessionRules.fromJson(new String(saved, java.nio.charset.StandardCharsets.UTF_8)));
                sessionError = "";
            } catch (IOException | RuntimeException failed) {
                install(java.util.Collections.emptyList());
                sessionError = failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
            }
            sessionLoaded = true;
        }
    }
    /** Saves (encrypted) and installs rules; worker threads only. */
    public void saveSessionRules(java.util.List<com.ccs.sprig.core.session.SessionRule> rules) throws IOException {
        synchronized (sessionLock) {
            byte[] json = com.ccs.sprig.core.session.SessionRules.toJson(rules).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try { com.ccs.sprig.projects.SecureBlob.write(sessionFile(), json, new com.ccs.sprig.projects.AndroidProjectKey()); }
            finally { java.util.Arrays.fill(json, (byte) 0); }
            install(rules);
            sessionError = "";
            sessionLoaded = true;
        }
    }
    private void install(java.util.List<com.ccs.sprig.core.session.SessionRule> rules) {
        sessionRules = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(rules));
        sessionHandler = rules.isEmpty() ? null : new com.ccs.sprig.core.session.SessionHandler(rules, cookieJar);
    }
    /**
     * Tool transport with session handling: requests covered by an enabled rule get jar cookies and macro
     * values and may trigger one re-login and retry. Other requests go out unchanged. Worker threads only.
     */
    public com.ccs.sprig.core.model.Exchange sendTool(com.ccs.sprig.core.session.SessionRule.Tool tool, String url, byte[] raw, String protocol, boolean preserveHost) throws IOException {
        return sendTool(tool, url, raw, protocol, preserveHost, java.util.Collections.emptySet());
    }
    /** As above; session handling leaves the cookies named in {@code testedCookies} (the tool's own payloads) unchanged. */
    public com.ccs.sprig.core.model.Exchange sendTool(com.ccs.sprig.core.session.SessionRule.Tool tool, String url, byte[] raw, String protocol, boolean preserveHost, Set<String> testedCookies) throws IOException {
        ProxyServer current = getProxy();
        com.ccs.sprig.core.session.Macro.Transport transport = (target, bytes, version) -> current.replay(target, bytes, version, preserveHost);
        com.ccs.sprig.core.session.SessionHandler handler = getSessionHandler();
        return handler == null ? transport.send(url, raw, protocol) : handler.send(tool, url, raw, protocol, transport, testedCookies);
    }

    // ---------------------------------------------------------------- project journal

    /** Starts recording every captured exchange into a project's journal, replacing any running journal (returned for closing off the UI thread). */
    public synchronized com.ccs.sprig.projects.ProjectJournal.Writer startJournal(com.ccs.sprig.projects.ProjectJournal.Writer writer) {
        com.ccs.sprig.projects.ProjectJournal.Writer previous = journal;
        journal = writer;
        store.addRecordListener(journalHook);
        return previous;
    }
    public synchronized com.ccs.sprig.projects.ProjectJournal.Writer stopJournal() {
        com.ccs.sprig.projects.ProjectJournal.Writer previous = journal;
        journal = null;
        store.removeRecordListener(journalHook);
        return previous;
    }
    public com.ccs.sprig.projects.ProjectJournal.Writer activeJournal() { return journal; }
    public void applySettings() {
        ProxyServer current = proxy;
        if (current == null) return;
        current.setMitmEnabled(preferences.getBoolean("mitm", true));
        Set<String> scope = new HashSet<>();
        for (String host : preferences.getString("scope", "").split("[\\s,]+")) {
            host = host.trim().toLowerCase(Locale.ROOT);
            if (!host.isEmpty()) scope.add(host);
        }
        current.setScope(scope);
    }
    public void exportHar(OutputStream output) throws IOException { HarExporter.write(store.snapshot(), output); }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // Captured secrets live only in the bounded session; retain user work while capture is active.
        if (level >= TRIM_MEMORY_COMPLETE && !CaptureVpnService.isRunning()) store.clear();
    }
}
