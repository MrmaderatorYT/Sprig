package com.ccs.sprig.ui;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.proxy.ProxyServer;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputLayout;
import java.util.Locale;

/**
 * Inspection browser. Its WebView reaches the network only through Sprig's loopback proxy, so pages opened
 * here appear in HTTP history without VPN capture, root or a manually installed CA. If the proxy override is
 * unavailable the browser refuses to load anything; there is no direct-connection fallback.
 */
public final class BrowserActivity extends AppCompatActivity {
    public static final String EXTRA_URL = "browser_url";
    /** Set together with {@link #EXTRA_URL} only by an explicit "open in browser" action. */
    public static final String EXTRA_LOAD = "browser_load";
    static final String PROXY_OWNER = "browser";
    private static final int MAX_URL = 2048;
    /** Process-local continuity between browser visits; never written to disk by Sprig. */
    private static volatile String lastUrl = "";
    private static volatile boolean staleDataCleared;
    /** Live screens, main thread only. The proxy override is process-wide, so only the last screen may remove it. */
    private static int screens;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private FrameLayout pageHost;
    private EditText address;
    private TextView security, notice;
    private LinearProgressIndicator progress;
    private MaterialButton back, forward, reload;
    private volatile ProxyServer proxy;
    private boolean ready, failed, loading, proxyOverridden;
    private String pendingUrl = "";
    private ScriptHandler domScript;
    private boolean domListening;

    /** Brings the existing browser forward with its page, or creates it. {@code url} may be null; a given one is opened. */
    static void open(android.app.Activity from, String url) {
        Intent intent = new Intent(from, BrowserActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        if (url != null) intent.putExtra(EXTRA_URL, url).putExtra(EXTRA_LOAD, true);
        SprigNavigation.start(from, intent);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (failed) {
            failed = false;
            notice.setTextColor(SprigViews.MUTED); notice.setText(R.string.browser_intro);
            start();
        }
        String requested = urlFrom(intent);
        if (requested.isEmpty()) return;
        if (intent.getBooleanExtra(EXTRA_LOAD, false)) navigate(requested); else address.setText(requested);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        screens++;
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        LinearLayout root = SprigViews.column(this);
        root.setBackgroundColor(SprigViews.BACKGROUND);
        // The page area, not the address field, holds initial focus, so the first tap on the address selects all of it.
        root.setFocusableInTouchMode(true);
        SprigViews.applyInsets(root, 0);

        LinearLayout bar = SprigViews.row(this);
        bar.setPadding(dp(6), dp(4), dp(6), 0);
        back = navButton("‹", R.string.browser_back); back.setOnClickListener(v -> { if (web != null && web.canGoBack()) web.goBack(); });
        forward = navButton("›", R.string.browser_forward); forward.setOnClickListener(v -> { if (web != null && web.canGoForward()) web.goForward(); });
        reload = navButton("⟳", R.string.browser_reload); reload.setOnClickListener(v -> { if (web == null || !ready) return; if (loading) web.stopLoading(); else web.reload(); });
        bar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        bar.addView(forward, new LinearLayout.LayoutParams(dp(48), dp(48)));
        bar.addView(reload, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextInputLayout addressField = SprigViews.field(this, getString(R.string.browser_address), false, 1, MAX_URL);
        address = addressField.getEditText();
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        address.setSelectAllOnFocus(true);
        address.setOnEditorActionListener((view, action, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN;
            if (action == EditorInfo.IME_ACTION_GO || enter) { navigate(address.getText().toString()); return true; }
            return false;
        });
        bar.addView(addressField, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton menu = navButton("⋮", R.string.browser_menu); menu.setOnClickListener(v -> showMenu());
        bar.addView(menu, new LinearLayout.LayoutParams(dp(48), dp(48)));
        root.addView(bar);

        security = SprigViews.text(this, "", 11, SprigViews.MUTED);
        security.setPadding(dp(16), dp(4), dp(16), dp(4));
        security.setMaxLines(2);
        root.addView(security);
        progress = new LinearProgressIndicator(this);
        progress.setIndicatorColor(SprigViews.PRIMARY); progress.setTrackColor(SprigViews.SURFACE_HIGH);
        progress.setMax(100); progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(-1, -2));

        pageHost = new FrameLayout(this);
        notice = SprigViews.text(this, getString(R.string.browser_intro), 13, SprigViews.MUTED);
        notice.setPadding(dp(24), dp(28), dp(24), dp(24));
        notice.setLineSpacing(dp(3), 1);
        pageHost.addView(notice, new FrameLayout.LayoutParams(-1, -2));
        root.addView(pageHost, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        SprigNavigation.attach(this, SprigNavigation.PROXY);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { if (web != null && web.canGoBack()) web.goBack(); else finish(); }
        });

        String requested = urlFrom(getIntent());
        String restored = state != null ? state.getString("url", "") : "";
        String shown = !requested.isEmpty() ? requested : !restored.isEmpty() ? restored : lastUrl;
        address.setText(shown);
        boolean explicitLoad = !requested.isEmpty() && getIntent().getBooleanExtra(EXTRA_LOAD, false) && state == null;
        // A page the user already had open may be restored; anything else waits for an explicit Go.
        pendingUrl = explicitLoad ? requested : !restored.isEmpty() ? restored : "";
        updateNavigation();
        start();
    }

    private static String urlFrom(Intent intent) {
        String value = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        return value == null || value.length() > MAX_URL ? "" : value;
    }

    private MaterialButton navButton(String glyph, int description) {
        MaterialButton button = SprigViews.textButton(this, glyph);
        button.setTextSize(20); button.setPadding(0, 0, 0, 0);
        button.setContentDescription(getString(description));
        return button;
    }

    /** Creates the WebView and routes it through the proxy; any failure leaves the browser inert with a visible reason. */
    private void start() {
        if (!proxyOverrideSupported()) { fail(getString(R.string.browser_unsupported)); return; }
        try { web = createWebView(); }
        catch (RuntimeException missing) { fail(getString(R.string.browser_no_webview)); return; }
        web.setVisibility(View.INVISIBLE);
        pageHost.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
        security.setText(R.string.browser_starting);
        Thread starter = new Thread(() -> {
            try {
                // May generate the device CA on first use; never on the main thread.
                ProxyServer acquired = SprigApp.get().acquireProxy(PROXY_OWNER);
                int port = acquired.getPort();
                main.post(() -> { if (isDestroyed()) return; proxy = acquired; overrideProxy(port); });
                // The first HTTPS page otherwise waits for this key; a failure here surfaces when that page needs it.
                try { acquired.getAuthority().prepare(); } catch (Exception later) { /* retried on first use */ }
            } catch (Exception error) {
                main.post(() -> { if (!isDestroyed()) fail(getString(R.string.browser_proxy_failed, message(error))); });
            }
        }, "sprig-browser-start");
        starter.setDaemon(true);
        starter.start();
    }

    private static boolean proxyOverrideSupported() {
        try { return WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE); }
        catch (Throwable unavailable) { return false; }
    }

    private void overrideProxy(int port) {
        if (port <= 0) { fail(getString(R.string.browser_proxy_failed, "port")); return; }
        try {
            // Loopback and local names also go through the proxy so local test servers are inspectable.
            // No direct rule is added: when the proxy is unreachable, requests fail instead of bypassing it.
            ProxyConfig config = new ProxyConfig.Builder().addProxyRule("127.0.0.1:" + port).removeImplicitRules().build();
            ProxyController.getInstance().setProxyOverride(config, ContextCompat.getMainExecutor(this), () -> {
                if (isDestroyed() || failed) return;
                proxyOverridden = true; ready = true;
                if (!staleDataCleared) { staleDataCleared = true; clearBrowsingData(); }
                web.setVisibility(View.VISIBLE);
                security.setText(R.string.browser_ready);
                if (!pendingUrl.isEmpty()) { String url = pendingUrl; pendingUrl = ""; navigate(url); }
            });
        } catch (RuntimeException error) {
            fail(getString(R.string.browser_proxy_failed, message(error)));
        }
    }

    private void fail(String reason) {
        failed = true; ready = false;
        if (web != null) { pageHost.removeView(web); web.destroy(); web = null; }
        notice.setVisibility(View.VISIBLE);
        notice.setTextColor(SprigViews.AMBER);
        notice.setText(reason);
        security.setText(R.string.browser_inactive);
        updateNavigation();
    }

    // JavaScript is required to exercise real web applications; file, content and window access stay disabled.
    @SuppressLint("SetJavaScriptEnabled")
    private WebView createWebView() {
        WebView view = new WebView(this);
        view.setBackgroundColor(0xffffffff);
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setGeolocationEnabled(false);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        // No URL reputation lookups: visited addresses are not sent to a third-party service.
        settings.setSafeBrowsingEnabled(false);
        // WebView adds X-Requested-With: <package> to requests; the proxy removes it (ProxyServer.setEmbedderPackage).
        // No system autofill prompts over a target's forms. (WebView's own prediction service is refused in the proxy.)
        view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        view.setWebViewClient(new Client());
        view.setWebChromeClient(new Chrome());
        view.setDownloadListener((url, userAgent, disposition, type, length) -> toast(R.string.browser_download_blocked));
        // The opt-in DOM monitor stays on for the process once enabled; it must be installed before the first load.
        if (DomMonitor.enabled && !installDomMonitor(view)) DomMonitor.enabled = false;
        return view;
    }

    private void navigate(String input) {
        String url = normalize(input);
        if (url == null) { toast(R.string.browser_invalid_url); return; }
        if (failed) return;
        if (!ready || web == null) { pendingUrl = url; return; }
        if (targetsOwnProxy(Uri.parse(url))) { toast(R.string.browser_blocked_proxy); return; }
        hideKeyboard();
        notice.setVisibility(View.GONE);
        address.setText(url);
        web.loadUrl(url);
    }

    /** Accepts http(s) URLs and bare hosts; a bare host is opened over HTTPS. Nothing is sent to a search service. */
    static String normalize(String input) {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty() || value.length() > MAX_URL || value.indexOf(' ') >= 0) return null;
        String lower = value.toLowerCase(Locale.ROOT);
        if (!(lower.startsWith("http://") || lower.startsWith("https://"))) {
            if (value.contains("://") || lower.startsWith("javascript:") || lower.startsWith("data:") || lower.startsWith("file:")
                    || lower.startsWith("content:") || lower.startsWith("intent:") || lower.startsWith("about:") || lower.startsWith("blob:")) return null;
            value = "https://" + value;
        }
        Uri uri = Uri.parse(value);
        String host = uri.getHost();
        return host == null || host.isEmpty() ? null : value;
    }

    private boolean targetsOwnProxy(Uri uri) {
        ProxyServer current = proxy;
        String host = uri.getHost();
        if (current == null || host == null || uri.getPort() != current.getPort()) return false;
        String name = host.toLowerCase(Locale.ROOT);
        return name.equals("127.0.0.1") || name.equals("localhost") || name.equals("[::1]") || name.equals("::1");
    }

    private void updateSecurity(String url) {
        if (failed || url == null) return;
        Uri uri = Uri.parse(url);
        String host = uri.getHost(), scheme = uri.getScheme();
        ProxyServer current = proxy;
        if (host == null || scheme == null || current == null) { security.setText(R.string.browser_ready); security.setTextColor(SprigViews.MUTED); return; }
        if (scheme.equalsIgnoreCase("https")) {
            boolean inspected = current.shouldInspectHost(host);
            security.setText(getString(inspected ? R.string.browser_inspected : R.string.browser_passthrough, host));
            security.setTextColor(inspected ? SprigViews.PRIMARY : SprigViews.MUTED);
        } else {
            security.setText(getString(R.string.browser_cleartext, host));
            security.setTextColor(SprigViews.AMBER);
        }
    }

    private void updateNavigation() {
        boolean usable = web != null && ready && !failed;
        back.setEnabled(usable && web.canGoBack());
        forward.setEnabled(usable && web.canGoForward());
        reload.setEnabled(usable);
        reload.setText(loading ? "✕" : "⟳");
        reload.setContentDescription(getString(loading ? R.string.browser_stop : R.string.browser_reload));
        address.setEnabled(!failed);
    }

    private static boolean domMonitorSupported() {
        try { return WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER); }
        catch (Throwable unavailable) { return false; }
    }

    /** Adds the instrumentation script and its report channel for every frame of pages loaded from now on. */
    private boolean installDomMonitor(WebView view) {
        if (!domMonitorSupported()) return false;
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
                WebViewCompat.addWebMessageListener(view, DomMonitor.BRIDGE, java.util.Collections.singleton("*"), (source, message, origin, mainFrame, reply) -> {
                    // Page-authored text: stored as bounded data only.
                    if (DomMonitor.accept(message.getData()) && DomMonitor.count() == 1) toast(R.string.dom_first_finding);
                });
            domListening = true;
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                domScript = WebViewCompat.addDocumentStartJavaScript(view, DomMonitor.script(), java.util.Collections.singleton("*"));
            return true;
        } catch (RuntimeException failure) {
            removeDomMonitor(view);
            return false;
        }
    }

    private void removeDomMonitor(WebView view) {
        try { if (domScript != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) domScript.remove(); } catch (RuntimeException ignored) { }
        domScript = null;
        try { if (domListening && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) WebViewCompat.removeWebMessageListener(view, DomMonitor.BRIDGE); } catch (RuntimeException ignored) { }
        domListening = false;
    }

    private void toggleDomMonitor() {
        if (web == null || failed) return;
        if (DomMonitor.enabled) { DomMonitor.enabled = false; removeDomMonitor(web); toast(R.string.dom_disabled); }
        else if (installDomMonitor(web)) { DomMonitor.enabled = true; toast(R.string.dom_enabled); }
        else { toast(R.string.dom_unsupported); return; }
        if (web.getUrl() != null) web.reload();
    }

    private void loadWithCanary() {
        String url = web == null ? null : web.getUrl();
        if (url == null || normalize(url) == null) { toast(R.string.browser_no_page); return; }
        if (!DomMonitor.enabled) { toast(R.string.dom_enable_first); return; }
        String marked = DomMonitor.withCanary(url);
        if (marked.length() > MAX_URL) { toast(R.string.browser_invalid_url); return; }
        boolean fragmentOnly = marked.split("#", 2)[0].equals(url.split("#", 2)[0]);
        navigate(marked);
        // A fragment-only change does not reload the document, and the sources are read on load.
        if (fragmentOnly) main.postDelayed(() -> { if (web != null) web.reload(); }, 300);
    }

    private void askWebMessage() {
        if (web == null || web.getUrl() == null) { toast(R.string.browser_no_page); return; }
        TextInputLayout data = SprigViews.field(this, getString(R.string.dom_message_data), true, 4, 4096);
        data.getEditText().setText(getString(R.string.dom_message_default, DomMonitor.canary()));
        LinearLayout form = SprigViews.column(this);
        form.setPadding(dp(24), dp(8), dp(24), 0);
        form.addView(SprigViews.text(this, getString(R.string.dom_message_note), 12, SprigViews.MUTED));
        form.addView(data, SprigViews.spaced(this, -1, -2, 10));
        new MaterialAlertDialogBuilder(this).setTitle(R.string.dom_send_message).setView(form)
                .setPositiveButton(R.string.dom_send, (dialog, which) -> {
                    // The text is passed as a quoted JavaScript string literal, never concatenated as code.
                    if (web != null) web.evaluateJavascript("window.postMessage(" + org.json.JSONObject.quote(SprigViews.value(data)) + ",'*')", null);
                }).setNegativeButton(R.string.common_cancel, null).show();
    }

    private void showDomFindings() {
        java.util.List<DomMonitor.Finding> findings = DomMonitor.snapshot();
        if (findings.isEmpty()) { new MaterialAlertDialogBuilder(this).setTitle(R.string.dom_findings).setMessage(getString(R.string.dom_no_findings, DomMonitor.canary())).setPositiveButton(R.string.common_close, null).show(); return; }
        androidx.recyclerview.widget.RecyclerView list = new androidx.recyclerview.widget.RecyclerView(this);
        list.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(this));
        list.setPadding(dp(16), dp(8), dp(16), 0);
        list.setAdapter(new androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            @androidx.annotation.NonNull @Override public androidx.recyclerview.widget.RecyclerView.ViewHolder onCreateViewHolder(@androidx.annotation.NonNull ViewGroup parent, int type) {
                TextView row = SprigViews.text(BrowserActivity.this, "", 12, SprigViews.TEXT);
                row.setPadding(dp(8), dp(10), dp(8), dp(10)); row.setMinHeight(dp(48)); row.setMaxLines(4);
                row.setLayoutParams(new ViewGroup.LayoutParams(-1, -2));
                return new androidx.recyclerview.widget.RecyclerView.ViewHolder(row) { };
            }
            @Override public void onBindViewHolder(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.ViewHolder holder, int position) {
                DomMonitor.Finding finding = findings.get(position);
                TextView row = (TextView) holder.itemView;
                row.setTextColor(finding.kind.equals("sink") ? SprigViews.AMBER : SprigViews.TEXT);
                row.setText(getString(R.string.dom_row, domKind(finding.kind), finding.sink, finding.value.length() > 160 ? finding.value.substring(0, 160) : finding.value));
                row.setOnClickListener(v -> new MaterialAlertDialogBuilder(BrowserActivity.this).setTitle(finding.sink).setMessage(finding.text())
                        .setPositiveButton(R.string.common_close, null).setNeutralButton(R.string.workflow_copy, (d, w) -> copyText(finding.text())).show());
            }
            @Override public int getItemCount() { return findings.size(); }
        });
        new MaterialAlertDialogBuilder(this).setTitle(getString(R.string.dom_findings_count, findings.size())).setView(list)
                .setPositiveButton(R.string.common_close, null)
                .setNeutralButton(R.string.dom_clear, (dialog, which) -> DomMonitor.clear()).show();
    }

    private String domKind(String kind) {
        switch (kind) {
            case "sink": return getString(R.string.dom_kind_sink);
            case "source": return getString(R.string.dom_kind_source);
            case "message": return getString(R.string.dom_kind_message);
            case "listener": return getString(R.string.dom_kind_listener);
            default: return getString(R.string.dom_kind_dom);
        }
    }

    private void copyText(String value) {
        android.content.ClipboardManager clipboard = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Sprig", value));
    }

    private void showDomMenu() {
        String[] items = {getString(DomMonitor.enabled ? R.string.dom_turn_off : R.string.dom_turn_on), getString(R.string.dom_findings_count, DomMonitor.count()),
                getString(R.string.dom_load_canary), getString(R.string.dom_copy_canary, DomMonitor.canary()), getString(R.string.dom_send_message)};
        new MaterialAlertDialogBuilder(this).setTitle(R.string.dom_title).setItems(items, (dialog, which) -> {
            if (which == 0) toggleDomMonitor();
            else if (which == 1) showDomFindings();
            else if (which == 2) loadWithCanary();
            else if (which == 3) { copyText(DomMonitor.canary()); toast(R.string.dom_canary_copied); }
            else askWebMessage();
        }).show();
    }

    private void showMenu() {
        String[] items = {getString(R.string.browser_scan_page), getString(R.string.browser_open_sitemap), getString(R.string.browser_clear_data), getString(R.string.browser_close), getString(R.string.dom_title)};
        new MaterialAlertDialogBuilder(this).setItems(items, (dialog, which) -> {
            if (which == 4) { showDomMenu(); return; }
            if (which == 0) {
                String url = web == null ? null : web.getUrl();
                if (url == null || normalize(url) == null) { toast(R.string.browser_no_page); return; }
                startActivity(new Intent(this, ScannerActivity.class).putExtra(ScannerActivity.EXTRA_SEED_URL, url));
            } else if (which == 1) startActivity(new Intent(this, SiteMapActivity.class));
            else if (which == 2) new MaterialAlertDialogBuilder(this).setMessage(R.string.browser_clear_confirm)
                    .setPositiveButton(R.string.browser_clear_data, (d, w) -> { clearBrowsingData(); if (web != null) { web.clearHistory(); updateNavigation(); } toast(R.string.browser_cleared); })
                    .setNegativeButton(R.string.common_cancel, null).show();
            else finish();
        }).show();
    }

    /** Cookies, DOM storage and the HTTP cache of the inspection browser. Captured history is not affected. */
    private void clearBrowsingData() {
        try {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
            WebStorage.getInstance().deleteAllData();
            if (web != null) { web.clearCache(true); web.clearFormData(); }
        } catch (RuntimeException unavailable) {
            toast(R.string.browser_no_webview);
        }
    }

    private void hideKeyboard() {
        InputMethodManager keyboard = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(address.getWindowToken(), 0);
        address.clearFocus();
    }

    private void toast(int message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(float value) { return SprigViews.dp(this, value); }
    private static String message(Throwable error) { return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(); }

    @Override protected void onSaveInstanceState(Bundle out) {
        String url = web == null ? null : web.getUrl();
        if (url != null && url.length() <= MAX_URL) out.putString("url", url);
        super.onSaveInstanceState(out);
    }

    @Override protected void onPause() { if (web != null) web.onPause(); super.onPause(); }
    @Override protected void onResume() { super.onResume(); if (web != null) web.onResume(); }

    @Override protected void onDestroy() {
        screens--;
        main.removeCallbacksAndMessages(null);
        if (web != null) {
            String url = web.getUrl();
            if (url != null && url.length() <= MAX_URL && normalize(url) != null) lastUrl = url;
            web.stopLoading();
            ((ViewGroup) web.getParent()).removeView(web);
            web.destroy(); web = null;
        }
        if (isFinishing() && screens == 0) {
            if (proxyOverridden) try { ProxyController.getInstance().clearProxyOverride(Runnable::run, () -> { }); } catch (RuntimeException ignored) { }
            // Stopping the listener closes sockets; keep that off the main thread.
            Thread release = new Thread(() -> SprigApp.get().releaseProxy(PROXY_OWNER), "sprig-browser-stop");
            release.setDaemon(true);
            release.start();
        }
        super.onDestroy();
    }

    private final class Client extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!(scheme.equals("http") || scheme.equals("https"))) {
                if (request.isForMainFrame()) toast(R.string.browser_scheme_blocked);
                return true;
            }
            if (targetsOwnProxy(uri)) { if (request.isForMainFrame()) toast(R.string.browser_blocked_proxy); return true; }
            return false;
        }

        @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
            loading = true; notice.setVisibility(View.GONE);
            if (!address.hasFocus()) address.setText(url);
            updateSecurity(url); updateNavigation();
        }

        @Override public void onPageFinished(WebView view, String url) {
            loading = false; progress.setVisibility(View.INVISIBLE);
            if (!address.hasFocus()) address.setText(url);
            updateSecurity(url); updateNavigation();
        }

        @Override public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) { updateNavigation(); }

        @SuppressLint("WebViewClientOnReceivedSslError") // Proceeds only for leaves issued by this device's own CA; see BrowserTrust.
        @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            ProxyServer current = proxy;
            if (current != null && BrowserTrust.shouldProceed(error, current.getAuthority())) handler.proceed();
            else {
                handler.cancel();
                security.setText(getString(R.string.browser_certificate_rejected, Uri.parse(error.getUrl() == null ? "" : error.getUrl()).getHost()));
                security.setTextColor(SprigViews.ERROR);
            }
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (!request.isForMainFrame()) return;
            security.setText(getString(R.string.browser_load_failed, String.valueOf(error.getDescription())));
            security.setTextColor(SprigViews.ERROR);
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            // The renderer died (crash or low memory). Tear the view down instead of letting the app be killed.
            fail(getString(R.string.browser_renderer_gone));
            return true;
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override public void onProgressChanged(WebView view, int value) {
            progress.setProgressCompat(value, false);
            progress.setVisibility(value >= 100 ? View.INVISIBLE : View.VISIBLE);
        }
        @Override public void onPermissionRequest(PermissionRequest request) { request.deny(); }
        @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) { callback.invoke(origin, false, false); }
        @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            callback.onReceiveValue(null);
            toast(R.string.browser_upload_blocked);
            return true;
        }
    }
}
