package com.ccs.sprig.ui;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.Spanned;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.navigation.NavigationBarView;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import com.ccs.sprig.SprigApp;
import com.ccs.sprig.R;
import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.PassiveAnalyzer;
import com.ccs.sprig.core.PayloadRunner;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.proxy.CertificateAuthority;
import com.ccs.sprig.vpn.CaptureVpnService;

import java.io.OutputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native, Java-only Material 3 workspace. Network work always stays off the UI thread. */
public final class MainActivity extends AppCompatActivity {
    private static final int BACKGROUND = Color.rgb(16, 20, 17);
    private static final int SURFACE = Color.rgb(25, 31, 27);
    private static final int SURFACE_HIGH = Color.rgb(34, 42, 36);
    private static final int OUTLINE = Color.rgb(58, 69, 61);
    private static final int PRIMARY = Color.rgb(182, 243, 198);
    private static final int PRIMARY_DARK = Color.rgb(23, 53, 33);
    private static final int TEXT = Color.rgb(229, 236, 230);
    private static final int MUTED = Color.rgb(157, 175, 161);
    private static final int ERROR = Color.rgb(255, 180, 171);
    private static final int AMBER = Color.rgb(238, 207, 151);
    private static final int OVERVIEW = SprigNavigation.OVERVIEW, PROXY = SprigNavigation.PROXY, REPEATER = SprigNavigation.REPEATER,
            TOOLS = SprigNavigation.TOOLS, SETTINGS_TAB = SprigNavigation.SETTINGS, TARGET = SprigNavigation.TARGET;
    /** Proxy sub-pages, in tab order. */
    static final int HISTORY_TAB = 0, INTERCEPT_TAB = 1, WEBSOCKETS_TAB = 2, RULES_TAB = 3;
    private static final int VPN_PERMISSION = 701, EXPORT_HAR = 702, EXPORT_CA = 703, NOTIFICATIONS = 704;
    private static final int IMPORT_REQUEST = 705;
    private static final RepeaterWorkspace REPEATER_WORKSPACE=RepeaterWorkspace.INSTANCE;
    private static volatile boolean projectDraftsRestored;
    private long repeaterTabId;
    private int responseSearchGeneration;
    private Runnable responseSearchTask;
    private static final int EDIT_LIMIT = 1024 * 1024;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService work = UiWorkQueue.create("sprig-ui-work",4);
    private final ExecutorService historyWork = UiWorkQueue.create("sprig-history",1);
    private int historyGeneration;
    private boolean historySearchBusy,historySearchDirty;
    private Runnable historySearchTask;
    private final ExecutorService payloadWork = UiWorkQueue.create("sprig-payload-work",1);
    private final AtomicBoolean refreshScheduled = new AtomicBoolean();
    private final Runnable storeListener = () -> {
        if (refreshScheduled.compareAndSet(false, true)) main.postDelayed(() -> {
            refreshScheduled.set(false); if (this.resumed) refreshTraffic();
        }, 150);
    };
    private final Runnable interceptListener = () -> main.post(this::refreshIntercept);
    private final Runnable statusTicker = new Runnable() {
        @Override public void run() { refreshCaptureState(); main.postDelayed(this, 1000); }
    };
    private FrameLayout content;
    private NavigationBarView navigation;
    private boolean rail;
    private int proxyTab = HISTORY_TAB;
    private TabLayout proxyTabs;
    private FrameLayout proxyContent, detailPane;
    private long selectedExchangeId;
    private SiteMapPanel siteMap;
    private Bundle siteMapState;
    private TextView scopeSummary, waitingCount;
    private MaterialButton settingsAction, emptyCaptureButton;
    private final List<Runnable> stepRefreshers = new ArrayList<>();
    private TextView topStatus;
    private int page = OVERVIEW;
    private boolean resumed;
    private TextView captureTitle, captureSubtitle, requestCount, transferCount, trafficCount;
    private TextView proxySummary, proxyExplanation;
    private MaterialButton captureButton;
    private TrafficAdapter trafficAdapter;
    private View trafficEmpty;
    private String query = "", trafficFilter = "All";
    private TextView interceptCount;
    private LinearLayout pendingContainer;
    private String repeaterUrl = "https://example.com/";
    private String repeaterRaw = "GET / HTTP/1.1\r\nHost: example.com\r\nAccept: */*\r\nConnection: close\r\n\r\n";
    private TextInputEditText urlEditor, requestEditor;
    private Spinner protocolEditor;
    private String repeaterProtocol="AUTO";
    /** Process-local Repeater send options; visible switches, never persisted, off after a process restart. */
    private static boolean repeaterRawMode, repeaterPreserveHost;
    /** Lets a tool that produced a raw-only request (for example the smuggling builder) switch the visible Raw mode on. */
    static void setRepeaterRawMode(boolean value) { repeaterRawMode = value; }
    private TextView replayResponse, replayMeta;
    private MaterialButton replayButton;
    private boolean replayBusy;
    private String lastReplayResponse = UiText.get(R.string.ui_send_a_request_to_inspect_the_response_here_f2e06);
    private String lastReplayMeta = UiText.get(R.string.ui_response_c4c92);
    private String decoderInput = "";
    private int decoderMode;
    private PayloadRunner payloadRunner;
    /** Draft text remains process-local; Android saved-state parcels stay small. */
    private static final EditorDraft DRAFT = new EditorDraft();
    private static final java.util.concurrent.atomic.AtomicReference<ReplayHandoff> REPLAY_HANDOFF=new java.util.concurrent.atomic.AtomicReference<>();
    private static final class ReplayHandoff {
        final String url,protocol;final byte[] raw;
        ReplayHandoff(String url,byte[] raw,String protocol){this.url=url;this.raw=raw.clone();this.protocol=protocol;}
    }

    /** Tool-to-tool transfer stays in-process; Android intents never carry captured credentials or bodies. */
    public static void openRepeater(Context context,String url,byte[] raw,String protocol) {
        if(raw==null||raw.length>EDIT_LIMIT)throw new IllegalArgumentException(UiText.get(R.string.ui_repeater_editor_supports_complete_requests_up_to_1_mib_bbd61));
        REPLAY_HANDOFF.set(new ReplayHandoff(url,raw,protocol));
        SprigNavigation.start(context,new Intent(context,MainActivity.class).putExtra("open_repeater",true)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }
    private boolean consumeReplayHandoff(Intent intent) {
        if(intent==null||!intent.getBooleanExtra("open_repeater",false))return false;
        ReplayHandoff handoff=REPLAY_HANDOFF.getAndSet(null);if(handoff==null)return false;
        urlEditor=requestEditor=null;protocolEditor=null;
        repeaterUrl=handoff.url;repeaterRaw=new String(handoff.raw,StandardCharsets.ISO_8859_1);
        repeaterProtocol=handoff.protocol==null?"AUTO":handoff.protocol;
        try{REPEATER_WORKSPACE.add("Request",repeaterUrl,repeaterRaw,repeaterProtocol);repeaterTabId=REPEATER_WORKSPACE.current().id;}catch(IllegalArgumentException e){toast(getString(R.string.workflow_limit));return false;}page=REPEATER;return true;
    }

    private SprigApp app() { return SprigApp.get(); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(false);
        controller.setAppearanceLightNavigationBars(false);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        rail = SprigNavigation.useRail(this);
        SprigNavigation.still(this);
        if (state != null) {
            page = state.getInt("page", OVERVIEW);
            proxyTab = state.getInt("proxy_tab", HISTORY_TAB);
            query = state.getString("query", "");
            trafficFilter = state.getString("filter", "All");
            siteMapState = state;
        } else page = takeRequestedDestination(getIntent(), page);
        if (page < OVERVIEW || page > TARGET) page = OVERVIEW;
        if (DRAFT.initialized) {
            repeaterUrl = DRAFT.url; repeaterRaw = DRAFT.request; decoderInput = DRAFT.decoder;
            decoderMode = DRAFT.decoderMode;
            repeaterProtocol = DRAFT.protocol == null ? "AUTO" : DRAFT.protocol;
        }
        if(REPEATER_WORKSPACE.current()!=null)loadRepeaterTab();
        consumeReplayHandoff(getIntent());
        LinearLayout column = column(); column.setBackgroundColor(BACKGROUND); column.setFocusableInTouchMode(true);
        column.addView(buildHeader(), new LinearLayout.LayoutParams(-1, -2));
        content = new FrameLayout(this); content.setClipChildren(true); content.setClipToPadding(true);
        column.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        navigation = SprigNavigation.create(this, rail, page, this::showDestination);
        View root;
        if (rail) {
            // The rail takes the start-edge inset; this column keeps the top/end insets and lets content clear the keyboard.
            root = SprigNavigation.frame(this, navigation, column);
            ViewCompat.setOnApplyWindowInsetsListener(column, (v, insets) -> {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, 0);
                content.setPadding(0, 0, 0, Math.max(bars.bottom, keyboard.bottom));
                return insets;
            });
        } else {
            column.addView(navigation, new LinearLayout.LayoutParams(-1, -2));
            root = column;
            ViewCompat.setOnApplyWindowInsetsListener(column, (v, insets) -> {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, 0);
                navigation.setPadding(0, 0, 0, bars.bottom);
                boolean typing = keyboard.bottom > bars.bottom;
                navigation.setVisibility(typing ? View.GONE : View.VISIBLE);
                content.setPadding(0, 0, 0, typing ? keyboard.bottom : 0);
                return insets;
            });
        }
        setContentView(root);
        column.requestFocus();
        showPage(page);
        if (!app().getPreferences().getBoolean(BetaNoticeDialog.ACKNOWLEDGED, false)
                && getSupportFragmentManager().findFragmentByTag(BetaNoticeDialog.TAG) == null) {
            new BetaNoticeDialog().show(getSupportFragmentManager(), BetaNoticeDialog.TAG);
        }
    }

    /** A destination requested by the rail of a tool screen is applied once and removed, so recreation keeps the saved page. */
    private static int takeRequestedDestination(Intent intent, int fallback) {
        int requested = SprigNavigation.requested(intent, fallback);
        if (intent != null) intent.removeExtra(SprigNavigation.EXTRA_DESTINATION);
        return requested;
    }

    /** Shows a destination this window hosts; Intruder and Scanner have their own screens. */
    boolean showDestination(int destination) {
        if (!SprigNavigation.hostedByMain(destination) || destination < OVERVIEW || destination > TARGET) return false;
        return destination == page || showPage(destination);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);setIntent(intent);
        if(consumeReplayHandoff(intent)){showPage(REPEATER);return;}
        int requested=takeRequestedDestination(intent,-1);
        if(requested!=-1)showPage(requested);
    }

    @Override protected void onStart() {
        super.onStart(); resumed = true;
        if(projectDraftsRestored){
            projectDraftsRestored=false;urlEditor=requestEditor=null;protocolEditor=null;
            // An empty project must not resurrect credentials from the previous Activity draft.
            repeaterUrl="https://example.com/";repeaterRaw="GET / HTTP/1.1\r\nHost: example.com\r\nAccept: */*\r\nConnection: close\r\n\r\n";repeaterProtocol="AUTO";repeaterTabId=0;
            loadRepeaterTab();showPage(page);
        }
        app().getStore().addListener(storeListener);
        app().getInterceptor().addListener(interceptListener);
        if (siteMap != null) siteMap.start();
        main.post(statusTicker);
        refreshTraffic(); refreshIntercept();
    }

    @Override protected void onStop() {
        retainDraft();
        resumed = false; main.removeCallbacks(statusTicker);
        if (siteMap != null) siteMap.stop();
        app().getStore().removeListener(storeListener);
        app().getInterceptor().removeListener(interceptListener);
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        if (page == SETTINGS_TAB && proxySummary != null) refreshSystemProxy();
    }

    @Override protected void onDestroy() { if (siteMap != null) siteMap.destroy(); if (payloadRunner != null) payloadRunner.cancel(); main.removeCallbacksAndMessages(null); work.shutdownNow(); historyWork.shutdownNow();payloadWork.shutdownNow(); super.onDestroy(); }

    @Override protected void onSaveInstanceState(@NonNull Bundle out) {
        retainDraft();
        out.putInt("page", page); out.putInt("proxy_tab", proxyTab); out.putString("query", query.substring(0, Math.min(query.length(), 200))); out.putString("filter", trafficFilter);
        if (siteMap != null) siteMap.save(out);
        super.onSaveInstanceState(out);
    }

    private View buildHeader() {
        LinearLayout header = row(); header.setGravity(Gravity.CENTER_VERTICAL); header.setPadding(dp(20), dp(8), dp(rail ? 20 : 8), dp(8)); header.setMinimumHeight(dp(64));
        TextView mark = text("", 20, PRIMARY); mark.setCompoundDrawablesWithIntrinsicBounds(icon(GlyphDrawable.Kind.SHIELD, PRIMARY), null, null, null);
        mark.setGravity(Gravity.CENTER); mark.setPadding(dp(10), dp(10), dp(10), dp(10)); mark.setBackground(round(PRIMARY_DARK, 15)); mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(mark, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout wordmark = column(); LinearLayout.LayoutParams words = new LinearLayout.LayoutParams(0, -2, 1); words.leftMargin = dp(12); header.addView(wordmark, words);
        TextView title = text("sprig", 27, TEXT); title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); title.setLetterSpacing(-0.025f); wordmark.addView(title);
        TextView caption = text(UiText.get(R.string.ui_network_workspace_90fef), 9, MUTED); caption.setLetterSpacing(0.17f); wordmark.addView(caption);
        topStatus = label(getString(R.string.capture_offline), MUTED); topStatus.setPadding(dp(10), dp(6), dp(10), dp(6)); topStatus.setBackground(round(SURFACE_HIGH, 30));
        header.addView(topStatus);
        if (!rail) {
            // Settings sits in the top bar on phones: the bottom bar keeps five task destinations.
            settingsAction = iconButton(GlyphDrawable.Kind.SETTINGS, getString(R.string.nav_settings)); settingsAction.setId(R.id.sprig_navigation_settings);
            settingsAction.setOnClickListener(v -> showPage(SETTINGS_TAB));
            LinearLayout.LayoutParams gear = new LinearLayout.LayoutParams(dp(48), dp(48)); gear.leftMargin = dp(4); header.addView(settingsAction, gear);
        }
        return header;
    }

    private boolean showPage(int next) {
        if(!captureRepeater())return false; page = next;
        clearPageViews();
        content.removeAllViews();
        switch (next) {
            case PROXY: content.addView(buildProxy()); break;
            case TARGET: content.addView(buildTarget()); break;
            case REPEATER: content.addView(buildRepeater()); break;
            case TOOLS: content.addView(buildTools()); break;
            case SETTINGS_TAB: content.addView(buildSettings()); break;
            default: page = OVERVIEW; content.addView(buildOverview());
        }
        if (content.getChildCount() != 0) content.getChildAt(0).setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        SprigNavigation.select(navigation, page);
        if (settingsAction != null) { boolean settings = page == SETTINGS_TAB; settingsAction.setIconTint(ColorStateList.valueOf(settings ? PRIMARY : MUTED)); settingsAction.setBackgroundTintList(ColorStateList.valueOf(settings ? PRIMARY_DARK : Color.TRANSPARENT)); settingsAction.setSelected(settings); }
        content.setAlpha(0.35f); content.animate().alpha(1f).setDuration(150).start();
        refreshCaptureState(); refreshTraffic(); refreshIntercept();
        return true;
    }

    private void clearPageViews() {
        captureTitle = captureSubtitle = requestCount = transferCount = trafficCount = waitingCount = scopeSummary = null;
        proxySummary = proxyExplanation = null;
        trafficAdapter = null; trafficEmpty = null; captureButton = null; emptyCaptureButton = null; pendingContainer = null; interceptCount = null;
        proxyTabs = null; proxyContent = null; detailPane = null; stepRefreshers.clear();
        urlEditor = requestEditor = null; protocolEditor = null; replayResponse = replayMeta = null; replayButton = null;
        if (siteMap != null) { siteMapState = new Bundle(); siteMap.save(siteMapState); siteMap.destroy(); siteMap = null; }
    }

    /** Content width without the rail; two panes fit from about 700dp. */
    private int contentWidthDp() { return getResources().getConfiguration().screenWidthDp - (rail ? Math.round(SprigNavigation.railWidth(this) / getResources().getDisplayMetrics().density) : 0); }
    private boolean wide() { return contentWidthDp() >= 700; }

    private View buildOverview() {
        LinearLayout body = scrollColumn(); addPageTitle(body, getString(R.string.nav_overview), getString(R.string.page_overview_subtitle));
        View capture = captureCard(), metrics = metricsRow(), steps = stepsCard();
        if (wide()) {
            LinearLayout columns = row(); columns.setBaselineAligned(false);
            LinearLayout left = column(); left.addView(capture); left.addView(metrics);
            columns.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -2, 1); right.leftMargin = dp(16); columns.addView(steps, right);
            body.addView(columns);
        } else { body.addView(capture); body.addView(metrics); body.addView(steps); }
        return asScroll(body);
    }

    private View captureCard() {
        MaterialCardView capture = card(PRIMARY_DARK, 24);
        LinearLayout box = column(); box.setPadding(dp(18), dp(17), dp(18), dp(15));
        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = column(); captureTitle = text(getString(R.string.capture_ready), 20, PRIMARY); captureTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); labels.addView(captureTitle);
        captureSubtitle = text(getString(R.string.capture_no_root), 12, Color.rgb(171, 203, 179)); addMargin(labels, captureSubtitle, 5);
        top.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        TextView shield = text("", 24, PRIMARY); shield.setCompoundDrawablesWithIntrinsicBounds(icon(GlyphDrawable.Kind.SHIELD, PRIMARY), null, null, null); shield.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); top.addView(shield);
        box.addView(top);
        Set<String> selected = new HashSet<>(app().getPreferences().getStringSet("selected_apps", Collections.emptySet()));
        selected.remove(getPackageName());
        String apps = selected.isEmpty() ? getString(R.string.ui_all_apps_except_sprig_itself_0f56e)
                : getString(R.string.selected_apps_count, selected.size());
        TextView captureApps = text(getString(R.string.capture_apps_summary, apps), 12, PRIMARY);
        addMargin(box, captureApps, 10);
        TextView selectionHint = text(getString(R.string.capture_apps_hint), 11, Color.rgb(171, 203, 179));
        selectionHint.setLineSpacing(dp(2), 1); addMargin(box, selectionHint, 4);
        captureButton = button(getString(R.string.capture_start), GlyphDrawable.Kind.PLAY, true); captureButton.setOnClickListener(v -> toggleCapture());
        addMargin(box, captureButton, 12); capture.addView(box); return capture;
    }

    private View metricsRow() {
        LinearLayout metrics = row(); metrics.setPadding(dp(3), dp(15), dp(3), dp(12)); metrics.setGravity(Gravity.CENTER_VERTICAL);
        requestCount = text("0", 19, TEXT); transferCount = text("0 B", 19, TEXT); waitingCount = text("0", 19, TEXT);
        metrics.addView(metric(requestCount, UiText.get(R.string.ui_requests_59a5e)), new LinearLayout.LayoutParams(0, -2, 1));
        metrics.addView(divider());
        metrics.addView(metric(transferCount, UiText.get(R.string.ui_transferred_e9afe)), new LinearLayout.LayoutParams(0, -2, 1));
        metrics.addView(divider());
        metrics.addView(metric(waitingCount, getString(R.string.overview_waiting)), new LinearLayout.LayoutParams(0, -2, 1));
        return metrics;
    }

    private View divider() { View divider = new View(this); divider.setBackgroundColor(OUTLINE); LinearLayout.LayoutParams div = new LinearLayout.LayoutParams(dp(1), dp(30)); div.leftMargin = dp(12); div.rightMargin = dp(16); divider.setLayoutParams(div); return divider; }

    private interface Check { boolean done(); }

    /** Beginner checklist. Each mark reads real state (capture, history, Repeater, scope) and refreshes with the status ticker. */
    private View stepsCard() {
        MaterialCardView card = card(SURFACE, 22); LinearLayout box = column(); box.setPadding(dp(18), dp(18), dp(18), dp(8));
        TextView title = text(getString(R.string.overview_steps_title), 18, TEXT); title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); box.addView(title);
        TextView hint = text(getString(R.string.overview_steps_detail), 12, MUTED); hint.setLineSpacing(dp(2), 1); addMargin(box, hint, 5);
        addStep(box, 1, R.string.step_capture_title, R.string.step_capture_detail, R.string.tools_browser_open, () -> BrowserActivity.open(this, null), () -> CaptureVpnService.isRunning() || app().getStore().size() > 0);
        addStep(box, 2, R.string.step_https_title, R.string.step_https_detail, R.string.ui_certificate_setup_5b9f5, this::showCertificateSetup, null);
        addStep(box, 3, R.string.step_history_title, R.string.step_history_detail, R.string.step_history_action, () -> { proxyTab = HISTORY_TAB; showPage(PROXY); }, () -> app().getStore().size() > 0);
        addStep(box, 4, R.string.step_repeater_title, R.string.step_repeater_detail, R.string.step_repeater_action, () -> showPage(REPEATER), this::repeaterHasResponse);
        addStep(box, 5, R.string.step_scope_title, R.string.step_scope_detail, R.string.step_scope_action, () -> showPage(TARGET), () -> !app().getPreferences().getString("scope", "").trim().isEmpty());
        card.addView(box); card.setLayoutParams(spaced(-1, -2, wide() ? 0 : 8)); return card;
    }

    private void addStep(LinearLayout parent, int number, int title, int detail, int action, Runnable open, Check check) {
        LinearLayout step = row(); step.setGravity(Gravity.TOP); step.setPadding(0, dp(14), 0, 0);
        TextView mark = text(String.valueOf(number), 13, MUTED); mark.setGravity(Gravity.CENTER); mark.setBackground(round(SURFACE_HIGH, 16));
        step.addView(mark, new LinearLayout.LayoutParams(dp(32), dp(32)));
        LinearLayout words = column(); LinearLayout.LayoutParams wordsParams = new LinearLayout.LayoutParams(0, -2, 1); wordsParams.leftMargin = dp(14); step.addView(words, wordsParams);
        words.addView(text(getString(title), 15, TEXT));
        TextView description = text(getString(detail), 12, MUTED); description.setLineSpacing(dp(2), 1); addMargin(words, description, 4);
        MaterialButton go = textButton(getString(action)); go.setTextColor(PRIMARY); go.setOnClickListener(v -> open.run());
        words.addView(go, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(step);
        Runnable refresh = () -> {
            boolean done = check != null && check.done();
            mark.setText(done ? "" : String.valueOf(number)); mark.setTextColor(done ? PRIMARY : MUTED);
            mark.setCompoundDrawablesWithIntrinsicBounds(done ? icon(GlyphDrawable.Kind.CHECK, PRIMARY) : null, null, null, null);
            mark.setPadding(done ? dp(4) : 0, 0, 0, 0);
            mark.setBackground(round(done ? PRIMARY_DARK : SURFACE_HIGH, 16));
            mark.setContentDescription(getString(check == null ? R.string.step_state_optional : done ? R.string.step_state_done : R.string.step_state_todo, number));
        };
        refresh.run(); stepRefreshers.add(refresh);
    }

    private boolean repeaterHasResponse() { for (RepeaterWorkspace.Tab tab : REPEATER_WORKSPACE.tabs()) if (!tab.response.isEmpty()) return true; return false; }

    /** Proxy: HTTP history, interception, WebSockets and match-and-replace as sub-pages, as in desktop proxy tools. */
    private View buildProxy() {
        LinearLayout body = column(); body.setPadding(dp(20), dp(6), dp(20), 0);
        addCompactTitle(body, getString(R.string.nav_proxy), getString(R.string.page_proxy_subtitle));
        proxyTabs = new TabLayout(this); proxyTabs.setTabMode(TabLayout.MODE_SCROLLABLE); proxyTabs.setTabGravity(TabLayout.GRAVITY_START);
        proxyTabs.setBackgroundColor(BACKGROUND); proxyTabs.setSelectedTabIndicatorColor(PRIMARY); proxyTabs.setTabTextColors(MUTED, PRIMARY);
        proxyTabs.setTabIndicatorFullWidth(false);
        for (String name : new String[]{getString(R.string.proxy_tab_history), getString(R.string.nav_intercept), getString(R.string.ws_title), getString(R.string.proxy_tab_rules)})
            proxyTabs.addTab(proxyTabs.newTab().setText(name), false);
        addMargin(body, proxyTabs, 6);
        proxyContent = new FrameLayout(this);
        body.addView(proxyContent, new LinearLayout.LayoutParams(-1, 0, 1));
        int initial = Math.max(HISTORY_TAB, Math.min(RULES_TAB, proxyTab));
        TabLayout.Tab selected = proxyTabs.getTabAt(initial); if (selected != null) selected.select();
        proxyTabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) { showProxyTab(tab.getPosition()); }
            @Override public void onTabUnselected(TabLayout.Tab tab) { }
            @Override public void onTabReselected(TabLayout.Tab tab) { }
        });
        showProxyTab(initial);
        return body;
    }

    private void showProxyTab(int tab) {
        if (proxyContent == null) return;
        proxyTab = Math.max(HISTORY_TAB, Math.min(RULES_TAB, tab));
        trafficAdapter = null; trafficEmpty = null; trafficCount = null; emptyCaptureButton = null; pendingContainer = null; interceptCount = null; detailPane = null;
        proxyContent.removeAllViews();
        View view = proxyTab == INTERCEPT_TAB ? buildIntercept() : proxyTab == WEBSOCKETS_TAB ? toolPage(ToolCatalog.WEBSOCKETS)
                : proxyTab == RULES_TAB ? toolPage(ToolCatalog.RULES) : buildHistory();
        proxyContent.addView(view, new FrameLayout.LayoutParams(-1, -1));
        refreshCaptureState(); refreshTraffic(); refreshIntercept();
    }

    private View buildHistory() {
        LinearLayout list = column(); list.setPadding(0, dp(10), 0, 0);
        LinearLayout title = row(); title.setGravity(Gravity.CENTER_VERTICAL);
        // The tab already names the list; this line says how many requests the current filter shows.
        trafficCount = text(getResources().getQuantityString(R.plurals.history_shown, 0, "0"), 14, MUTED); title.addView(trafficCount, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton export = iconButton(GlyphDrawable.Kind.EXPORT, UiText.get(R.string.ui_export_har_f7172)); export.setOnClickListener(v -> exportHar()); title.addView(export, new LinearLayout.LayoutParams(dp(48), dp(48)));
        MaterialButton clear = iconButton(GlyphDrawable.Kind.TRASH, UiText.get(R.string.ui_clear_history_53b51)); clear.setOnClickListener(v -> confirmClear()); title.addView(clear, new LinearLayout.LayoutParams(dp(48), dp(48)));
        list.addView(title);
        TextInputLayout search = field(getString(R.string.workflow_search_history), false, 1);
        search.setHintEnabled(false); search.getEditText().setHint(getString(R.string.workflow_search_history)); search.getEditText().setTextSize(13);
        search.setStartIconDrawable(icon(GlyphDrawable.Kind.SEARCH, MUTED)); search.setStartIconTintList(ColorStateList.valueOf(MUTED));
        search.getEditText().setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});search.getEditText().setText(query); watch(search.getEditText(), value -> { query = value; refreshTraffic(); });
        addMargin(list, search, 4);
        HorizontalScrollView filters = new HorizontalScrollView(this); filters.setHorizontalScrollBarEnabled(false);
        ChipGroup group = new ChipGroup(this); group.setSingleSelection(true); group.setSelectionRequired(true);
        for (String name : new String[]{"All", "HTTPS", "Errors"}) {
            Chip chip = chip("All".equals(name) ? getString(R.string.filter_all) : "Errors".equals(name) ? getString(R.string.filter_errors) : name); chip.setChecked(name.equals(trafficFilter)); group.addView(chip);
            chip.setOnCheckedChangeListener((b, checked) -> { if (checked) { trafficFilter = name; refreshTraffic(); } });
        }
        filters.addView(group); LinearLayout.LayoutParams f = new LinearLayout.LayoutParams(-1, -2); f.topMargin = dp(2); list.addView(filters, f);
        FrameLayout history = new FrameLayout(this);
        RecyclerView recycler = new RecyclerView(this); recycler.setLayoutManager(new LinearLayoutManager(this)); recycler.setClipToPadding(false); recycler.setPadding(0, 0, 0, dp(12));
        trafficAdapter = new TrafficAdapter(); recycler.setAdapter(trafficAdapter); recycler.setItemAnimator(null); history.addView(recycler, new FrameLayout.LayoutParams(-1, -1));
        MaterialButton browse = button(getString(R.string.tools_browser_open), GlyphDrawable.Kind.GLOBE, true); browse.setOnClickListener(v -> BrowserActivity.open(this, null));
        emptyCaptureButton = button(getString(R.string.capture_start), GlyphDrawable.Kind.PLAY, false); emptyCaptureButton.setOnClickListener(v -> { if (!CaptureVpnService.isRunning()) toggleCapture(); });
        ScrollView emptyScroll = new ScrollView(this); emptyScroll.setFillViewport(true);
        emptyScroll.addView(empty(GlyphDrawable.Kind.TRAFFIC, UiText.get(R.string.ui_a_clear_view_of_every_request_b3742), getString(R.string.history_empty_detail), browse, emptyCaptureButton));
        trafficEmpty = emptyScroll;
        history.addView(trafficEmpty, new FrameLayout.LayoutParams(-1, -1)); list.addView(history, new LinearLayout.LayoutParams(-1, 0, 1));
        selectedExchangeId = 0;
        if (!wide()) return list;
        // Tablet: the list and the selected request/response sit side by side instead of a dialog.
        LinearLayout split = row(); split.setBaselineAligned(false);
        split.addView(list, new LinearLayout.LayoutParams(0, -1, 1));
        MaterialCardView paneCard = card(SURFACE, 20); detailPane = new FrameLayout(this); paneCard.addView(detailPane, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams pane = new LinearLayout.LayoutParams(0, -1, 1.25f); pane.leftMargin = dp(16); pane.topMargin = dp(10); pane.bottomMargin = dp(12);
        split.addView(paneCard, pane);
        TextView hint = text(getString(R.string.history_detail_empty), 13, MUTED); hint.setGravity(Gravity.CENTER); hint.setPadding(dp(24), dp(24), dp(24), dp(24));
        detailPane.addView(hint, new FrameLayout.LayoutParams(-1, -1));
        return split;
    }

    /** Target: the passive site map built from history and the hosts in scope. */
    private View buildTarget() {
        LinearLayout body = column(); body.setPadding(dp(20), dp(6), dp(20), 0);
        addCompactTitle(body, getString(R.string.nav_target), getString(R.string.page_target_subtitle));
        siteMap = new SiteMapPanel(this, siteMapState, this::refreshScopeSummary);
        if (resumed) siteMap.start();
        if (wide()) {
            LinearLayout split = row(); split.setBaselineAligned(false);
            split.addView(siteMap.view(), new LinearLayout.LayoutParams(0, -1, 3));
            ScrollView side = new ScrollView(this); LinearLayout sideBody = column(); sideBody.setPadding(0, 0, 0, dp(24)); sideBody.addView(scopeEditor(null)); side.addView(sideBody);
            LinearLayout.LayoutParams sideParams = new LinearLayout.LayoutParams(0, -1, 2); sideParams.leftMargin = dp(16); split.addView(side, sideParams);
            LinearLayout.LayoutParams splitParams = new LinearLayout.LayoutParams(-1, 0, 1); splitParams.topMargin = dp(12); body.addView(split, splitParams);
        } else {
            LinearLayout scopeRow = row(); scopeRow.setGravity(Gravity.CENTER_VERTICAL);
            scopeSummary = text("", 13, PRIMARY); scopeRow.addView(scopeSummary, new LinearLayout.LayoutParams(0, -2, 1));
            MaterialButton edit = textButton(getString(R.string.target_edit_scope)); edit.setTextColor(PRIMARY); edit.setOnClickListener(v -> editScope()); scopeRow.addView(edit);
            addMargin(body, scopeRow, 6);
            LinearLayout.LayoutParams mapParams = new LinearLayout.LayoutParams(-1, 0, 1); mapParams.topMargin = dp(6); body.addView(siteMap.view(), mapParams);
        }
        refreshScopeSummary();
        return body;
    }

    /** Scope editor (moved here from Settings). {@code saved} runs after a valid save, for example to close a dialog. */
    private View scopeEditor(Runnable saved) {
        MaterialCardView scope = card(SURFACE, 20); LinearLayout scopeBody = column(); scopeBody.setPadding(dp(18), dp(17), dp(18), dp(17)); scopeBody.addView(text(UiText.get(R.string.ui_https_host_scope_a60b1), 16, TEXT));
        if (saved == null) { scopeSummary = text("", 12, PRIMARY); addMargin(scopeBody, scopeSummary, 6); }
        TextView explanation = text(UiText.get(R.string.ui_one_host_or_domain_per_line_leave_empty_to_inspect_ever_a71b5), 12, MUTED); explanation.setLineSpacing(dp(2), 1); addMargin(scopeBody, explanation, 7);
        TextInputLayout hosts = field("example.com\napi.example.org", false, 4); hosts.getEditText().setText(app().getPreferences().getString("scope", "")); addMargin(scopeBody, hosts, 12);
        MaterialButton save = textButton(UiText.get(R.string.ui_save_scope_c39b7)); save.setOnClickListener(v -> {
            String value = hosts.getEditText().getText().toString().trim();
            try {
                for (String host : value.split("[\\s,]+")) { if (host.isEmpty()) continue; CertificateAuthority.normalizeHost(host.startsWith("*.") ? host.substring(2) : host); }
                app().getPreferences().edit().putString("scope", value).apply(); app().applySettings(); hosts.setError(null); toast(UiText.get(R.string.ui_host_scope_saved_1d731));
                refreshScopeSummary(); for (Runnable step : stepRefreshers) step.run();
                if (saved != null) saved.run();
            } catch (Exception error) { hosts.setError(message(error)); }
        }); scopeBody.addView(save);
        TextView restart = text(UiText.get(R.string.ui_app_selection_and_quic_changes_apply_to_the_next_captur_b22ab), 11, MUTED); restart.setLineSpacing(dp(2), 1); addMargin(scopeBody, restart, 6);
        scope.addView(scopeBody); return scope;
    }

    private void editScope() {
        final androidx.appcompat.app.AlertDialog[] dialog = new androidx.appcompat.app.AlertDialog[1];
        LinearLayout box = column(); box.setPadding(dp(16), dp(8), dp(16), 0); box.addView(scopeEditor(() -> { if (dialog[0] != null) dialog[0].dismiss(); }));
        ScrollView scroll = new ScrollView(this); scroll.addView(box);
        dialog[0] = new MaterialAlertDialogBuilder(this).setView(scroll).setNegativeButton(getString(R.string.common_close), null).show();
    }

    /** Counts scope entries with a single pass, without splitting the stored text. */
    private void refreshScopeSummary() {
        if (scopeSummary == null) return;
        String scope = app().getPreferences().getString("scope", "");
        int count = 0; boolean inside = false;
        for (int i = 0; i < scope.length(); i++) { char c = scope.charAt(i); boolean separator = Character.isWhitespace(c) || c == ','; if (!separator && !inside) count++; inside = !separator; }
        scopeSummary.setText(count == 0 ? getString(R.string.target_scope_all) : getResources().getQuantityString(R.plurals.target_scope_hosts, count, count));
    }

    /** One tool explained and opened from a Proxy sub-page. */
    private View toolPage(ToolCatalog.Tool tool) {
        LinearLayout body = column(); body.setPadding(0, dp(14), 0, dp(30));
        body.addView(toolCard(tool));
        return asScroll(body);
    }

    private LinearLayout metric(TextView value, String title) {
        LinearLayout metric = column(); metric.addView(value); TextView description = label(title, MUTED); description.setTextSize(9); description.setLetterSpacing(0.12f); addMargin(metric, description, 3); return metric;
    }

    private void refreshTraffic() {
        if(isDestroyed())return;
        if(trafficAdapter==null){if(requestCount!=null)requestCount.setText(java.text.NumberFormat.getIntegerInstance().format(app().getStore().size()));return;}
        historyGeneration++;historySearchDirty=true;if(historySearchTask!=null)return;
        historySearchTask=()->{
            historySearchTask=null;
            if(historySearchBusy||trafficAdapter==null)return;
            historySearchBusy=true;historySearchDirty=false;int generation=historyGeneration;String needle=query,filter=trafficFilter;TrafficAdapter adapter=trafficAdapter;List<Exchange> before=adapter.items;
            if(!UiWorkQueue.submit(historyWork,()->{
                List<Exchange> all=app().getStore().snapshot();List<Exchange> filtered=HistorySearch.filter(all,needle,filter);
                androidx.recyclerview.widget.DiffUtil.DiffResult diff=androidx.recyclerview.widget.DiffUtil.calculateDiff(new HistoryDiff(before,filtered),false);
                onMain(()->{historySearchBusy=false;if(generation==historyGeneration&&trafficAdapter==adapter){adapter.submit(filtered,diff);if(requestCount!=null)requestCount.setText(java.text.NumberFormat.getIntegerInstance().format(all.size()));if(trafficCount!=null)trafficCount.setText(getResources().getQuantityString(R.plurals.history_shown,filtered.size(),java.text.NumberFormat.getIntegerInstance().format(filtered.size())));if(trafficEmpty!=null)trafficEmpty.setVisibility(filtered.isEmpty()?View.VISIBLE:View.GONE);}if(historySearchDirty)refreshTraffic();});
            },()->{historySearchBusy=false;historySearchDirty=true;}))return;
        };main.postDelayed(historySearchTask,160);
    }

    private void refreshCaptureState() {
        if (isDestroyed()) return;
        boolean running = CaptureVpnService.isRunning();
        topStatus.setText(running ? getString(R.string.capture_live) : getString(R.string.capture_offline)); topStatus.setTextColor(running ? PRIMARY : MUTED);
        if (emptyCaptureButton != null) emptyCaptureButton.setVisibility(running ? View.GONE : View.VISIBLE);
        for (Runnable step : stepRefreshers) step.run();
        if (captureTitle == null) return;
        captureTitle.setText(running ? getString(R.string.capture_running) : getString(R.string.capture_ready));
        String error = CaptureVpnService.lastError();
        captureSubtitle.setText(running ? getString(R.string.capture_local) : (error == null || error.isEmpty() ? getString(R.string.capture_no_root) : trim(error, 100)));
        captureButton.setText(running ? getString(R.string.capture_stop) : getString(R.string.capture_start)); captureButton.setIcon(icon(running ? GlyphDrawable.Kind.STOP : GlyphDrawable.Kind.PLAY, PRIMARY_DARK));
        if (transferCount != null) transferCount.setText(bytes(CaptureVpnService.bytesUp() + CaptureVpnService.bytesDown()));
    }

    private void toggleCapture() {
        if (CaptureVpnService.isRunning()) {
            startService(new Intent(this, CaptureVpnService.class).setAction(CaptureVpnService.ACTION_STOP));
            main.postDelayed(this::refreshCaptureState, 250); return;
        }
        if (getSupportFragmentManager().findFragmentByTag(CaptureDisclosureDialog.TAG) == null)
            new CaptureDisclosureDialog().show(getSupportFragmentManager(), CaptureDisclosureDialog.TAG);
    }

    void requestCapturePermissions() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
            return;
        }
        requestVpnPermission();
    }

    private void requestVpnPermission() {
        Intent permission = VpnService.prepare(this);
        if (permission != null) startActivityForResult(permission, VPN_PERMISSION); else startCapture();
    }

    @Override public void onRequestPermissionsResult(int request, @NonNull String[] permissions, @NonNull int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == NOTIFICATIONS) requestVpnPermission();
    }

    private void startCapture() {
        app().applySettings();
        ContextCompat.startForegroundService(this, new Intent(this, CaptureVpnService.class).setAction(CaptureVpnService.ACTION_START));
        toast(UiText.get(R.string.ui_starting_local_vpn_b2c4a)); main.postDelayed(this::refreshCaptureState, 700);
    }

    private View buildIntercept() {
        LinearLayout body = column(); body.setPadding(0, dp(12), 0, dp(30));
        TextView lead = text(UiText.get(R.string.ui_pause_inspect_decide_f05cc), 13, MUTED); body.addView(lead); body.addView(new View(this), new LinearLayout.LayoutParams(1, dp(12)));
        MaterialCardView card = card(SURFACE, 22); LinearLayout inner = column(); inner.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout toggleRow = row(); toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = column(); labels.addView(text(UiText.get(R.string.ui_request_interception_617fc), 17, TEXT)); addMargin(labels, text(UiText.get(R.string.ui_review_requests_before_they_leave_e5134), 12, MUTED), 5);
        toggleRow.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialSwitch toggle = new MaterialSwitch(this); toggle.setContentDescription(UiText.get(R.string.ui_enable_request_interception_11261)); toggle.setChecked(app().getInterceptor().isEnabled());
        toggle.setOnCheckedChangeListener((v, enabled) -> { app().getInterceptor().setEnabled(enabled); refreshIntercept(); }); toggleRow.addView(toggle); inner.addView(toggleRow);
        TextView note = text(UiText.get(R.string.ui_turn_on_while_capturing_to_hold_http_requests_forward_a_3f394), 12, MUTED); note.setLineSpacing(dp(3), 1); addMargin(inner, note, 14);
        card.addView(inner); body.addView(card);
        LinearLayout heading = row(); heading.setGravity(Gravity.CENTER_VERTICAL); TextView queue = text(UiText.get(R.string.ui_waiting_for_a_decision_aa2ee), 18, TEXT); heading.addView(queue, new LinearLayout.LayoutParams(0, -2, 1)); interceptCount = label(getResources().getQuantityString(R.plurals.pending_requests, 0, 0), PRIMARY); heading.addView(interceptCount); addMargin(body, heading, 24);
        pendingContainer = column(); addMargin(body, pendingContainer, 12); return asScroll(body);
    }

    private void refreshIntercept() {
        if (navigation == null || isDestroyed()) return;
        List<InterceptController.Pending> pending = app().getInterceptor().pending();
        if (pending.isEmpty()) navigation.removeBadge(PROXY);
        else { com.google.android.material.badge.BadgeDrawable badge = navigation.getOrCreateBadge(PROXY); badge.setNumber(pending.size()); badge.setBackgroundColor(PRIMARY); badge.setBadgeTextColor(PRIMARY_DARK); }
        TabLayout.Tab interceptTab = proxyTabs == null ? null : proxyTabs.getTabAt(INTERCEPT_TAB);
        if (interceptTab != null) { if (pending.isEmpty()) interceptTab.removeBadge(); else { com.google.android.material.badge.BadgeDrawable badge = interceptTab.getOrCreateBadge(); badge.setNumber(pending.size()); badge.setBackgroundColor(PRIMARY); badge.setBadgeTextColor(PRIMARY_DARK); } }
        if (waitingCount != null) waitingCount.setText(java.text.NumberFormat.getIntegerInstance().format(pending.size()));
        if (pendingContainer == null) return;
        pendingContainer.removeAllViews(); interceptCount.setText(getResources().getQuantityString(R.plurals.pending_requests,pending.size(),pending.size()));
        if (pending.isEmpty()) {
            View empty = empty(GlyphDrawable.Kind.PAUSE, app().getInterceptor().isEnabled() ? UiText.get(R.string.ui_listening_for_the_next_request_f194a) : UiText.get(R.string.ui_let_requests_flow_or_pause_them_941e3), app().getInterceptor().isEnabled() ? UiText.get(R.string.ui_keep_your_session_running_new_http_requests_nwill_wait_293ce) : UiText.get(R.string.ui_enable_interception_above_when_you_want_nto_inspect_and_0527f));
            pendingContainer.addView(empty, new LinearLayout.LayoutParams(-1, dp(280))); return;
        }
        for (InterceptController.Pending p : pending) {
            MaterialCardView card = card(SURFACE, 18); LinearLayout line = column(); line.setPadding(dp(16), dp(15), dp(16), dp(15));
            line.addView(label(safe(p.exchange.method) + "   ·   REQUEST " + p.id, PRIMARY));
            TextView url = text(safe(p.exchange.url), 14, TEXT); url.setMaxLines(2); addMargin(line, url, 8);
            TextView action = text(UiText.get(R.string.ui_review_request_65fbe), 12, MUTED); addMargin(line, action, 12); card.addView(line);
            card.setOnClickListener(v -> reviewPending(p)); addMargin(pendingContainer, card, 9);
        }
    }

    private void reviewPending(InterceptController.Pending pending) {
        LinearLayout body = column(); body.setPadding(dp(20), dp(2), dp(20), 0);
        TextView target = text(safe(pending.exchange.url), 12, MUTED); target.setMaxLines(2); body.addView(target);
        if (pending.rawRequest.length > EDIT_LIMIT) {
            TextView note = text(UiText.get(R.string.ui_this_request_is_larger_than_the_1_mib_editor_limit_forw_2546a), 12, AMBER); note.setLineSpacing(dp(3), 1); addMargin(body, note, 12);
            ScrollView preview = new ScrollView(this); preview.addView(code(new String(pending.rawRequest, 0, Math.min(32768, pending.rawRequest.length), StandardCharsets.ISO_8859_1) + UiText.get(R.string.ui_n_read_only_preview_a66b6))); addMargin(body, preview, 12); preview.setLayoutParams(spaced(-1, dp(280), 12));
            new MaterialAlertDialogBuilder(this).setTitle(UiText.get(R.string.ui_review_request_1077a) + pending.id).setView(body).setPositiveButton(UiText.get(R.string.ui_forward_original_6d0ff), (dialog, which) -> app().getInterceptor().forward(pending.id, pending.rawRequest)).setNegativeButton(UiText.get(R.string.ui_drop_0a088), (dialog, which) -> app().getInterceptor().drop(pending.id)).setNeutralButton(UiText.get(R.string.ui_keep_waiting_9be1a), null).show(); return;
        }
        EditText editor = rawEditor(new String(pending.rawRequest, StandardCharsets.ISO_8859_1), 15); addMargin(body, editor, 12);
        new MaterialAlertDialogBuilder(this).setTitle(UiText.get(R.string.ui_review_request_1077a) + pending.id).setView(body)
                .setPositiveButton(UiText.get(R.string.ui_forward_ba4e7), (dialog, which) -> { app().getInterceptor().forward(pending.id, canonicalRaw(editor.getText().toString())); refreshIntercept(); })
                .setNegativeButton(UiText.get(R.string.ui_drop_0a088), (dialog, which) -> { app().getInterceptor().drop(pending.id); refreshIntercept(); })
                .setNeutralButton(UiText.get(R.string.ui_keep_waiting_9be1a), null).show();
    }

    private View buildRepeater() {
        loadRepeaterTab();
        LinearLayout request = column();
        LinearLayout tabs=row();MaterialButton choose=textButton(getString(R.string.workflow_tabs)+" · "+REPEATER_WORKSPACE.tabs().size());choose.setOnClickListener(v->showRepeaterTabs());tabs.addView(choose);
        MaterialButton add=textButton(getString(R.string.workflow_new_tab));add.setOnClickListener(v->{try{addRepeaterTab("https://example.com/","GET / HTTP/1.1\r\nHost: example.com\r\n\r\n","AUTO");}catch(IllegalArgumentException e){showError(getString(R.string.workflow_limit),e);}});tabs.addView(add);
        MaterialButton actions=textButton(getString(R.string.workflow_tab_actions));actions.setOnClickListener(v->showRepeaterActions());tabs.addView(actions);request.addView(wrapRow(tabs));
        LinearLayout tools=row();MaterialButton history=textButton(getString(R.string.workflow_history));history.setOnClickListener(v->showRepeaterHistory());tools.addView(history);MaterialButton importer=textButton(getString(R.string.workflow_import));importer.setOnClickListener(v->showImportDialog());tools.addView(importer);request.addView(wrapRow(tools));
        TextInputLayout url = field(UiText.get(R.string.ui_target_url_b7d8a), false, 1); urlEditor = (TextInputEditText)url.getEditText(); urlEditor.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI); urlEditor.setText(repeaterUrl); addMargin(request, url, 6);
        LinearLayout protocolRow=row();protocolRow.setGravity(Gravity.CENTER_VERTICAL);protocolRow.addView(label(UiText.get(R.string.ui_protocol_5cdd2),MUTED),new LinearLayout.LayoutParams(0,-2,1));
        protocolEditor=new Spinner(this);protocolEditor.setMinimumHeight(dp(48));protocolEditor.setContentDescription(UiText.get(R.string.ui_protocol_5cdd2));String[] protocols={"AUTO","HTTP/1.1","HTTP/2","HTTP/3"};protocolEditor.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,protocols));
        for(int i=0;i<protocols.length;i++)if(protocols[i].equals(repeaterProtocol))protocolEditor.setSelection(i);protocolRow.addView(protocolEditor);addMargin(request,protocolRow,12);
        addMargin(request, repeaterToggle(getString(R.string.repeater_preserve_host), getString(R.string.repeater_preserve_host_note), repeaterPreserveHost, value -> repeaterPreserveHost = value), 10);
        addMargin(request, repeaterToggle(getString(R.string.repeater_raw_mode), getString(R.string.repeater_raw_note), repeaterRawMode, value -> repeaterRawMode = value), 8);
        LinearLayout requestLabel = row(); requestLabel.setGravity(Gravity.CENTER_VERTICAL); requestLabel.addView(label(UiText.get(R.string.ui_raw_request_d4e1c), MUTED), new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton template = textButton(UiText.get(R.string.ui_from_url_82fa7)); template.setOnClickListener(v -> templateFromUrl()); requestLabel.addView(template); addMargin(request, requestLabel, 10);
        TextInputLayout raw = field(UiText.get(R.string.ui_http_1_1_request_36ff1), true, 12); raw.setHintEnabled(false); requestEditor = (TextInputEditText)raw.getEditText(); requestEditor.setText(repeaterRaw); requestEditor.setHorizontallyScrolling(true); requestEditor.setContentDescription(UiText.get(R.string.ui_raw_request_d4e1c)); request.addView(raw);
        TextView note = text(UiText.get(R.string.ui_the_target_url_selects_the_server_and_tls_host_edit_mes_eeef3), 11, MUTED); note.setLineSpacing(dp(2), 1); addMargin(request, note, 9);
        replayButton = button(replayBusy ? getString(R.string.sending) : getString(R.string.send_request), GlyphDrawable.Kind.SEND, true); replayButton.setEnabled(!replayBusy); replayButton.setOnClickListener(v -> sendReplay()); addMargin(request, replayButton, 16);
        MaterialButton group = button(getString(R.string.repeater_group_send), GlyphDrawable.Kind.SEND, false);
        group.setOnClickListener(v -> showGroupDialog()); addMargin(request, group, 6);
        MaterialButton intruder=button(UiText.get(R.string.ui_send_to_intruder_59271),GlyphDrawable.Kind.INTRUDER,false);
        intruder.setOnClickListener(v->{try{captureRepeater();IntruderActivity.prepareDraft(repeaterUrl,canonicalRaw(repeaterRaw),repeaterProtocol);SprigNavigation.start(this,new Intent(this,IntruderActivity.class));}catch(IllegalArgumentException error){showError(UiText.get(R.string.ui_cannot_open_intruder_draft_15f60),error);}});addMargin(request,intruder,6);
        LinearLayout response = column();
        LinearLayout responseLabel = row(); responseLabel.setGravity(Gravity.CENTER_VERTICAL); replayMeta = label(lastReplayMeta, MUTED); replayMeta.setMaxLines(3); responseLabel.addView(replayMeta, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton copy = iconButton(GlyphDrawable.Kind.COPY, UiText.get(R.string.ui_copy_response_fab0f)); copy.setOnClickListener(v -> copy(UiText.get(R.string.ui_http_response_8c986), lastReplayResponse)); responseLabel.addView(copy, new LinearLayout.LayoutParams(dp(48), dp(48))); addMargin(response, responseLabel, 4);
        TextInputLayout responseSearch=field(getString(R.string.workflow_find_response),false,1);responseSearch.getEditText().setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});response.addView(responseSearch);watch(responseSearch.getEditText(),this::searchRepeaterResponse);
        replayResponse = code(lastReplayResponse); MaterialCardView output = card(SURFACE, 18); output.addView(replayResponse); addMargin(response, output, 8);
        if (wide()) {
            // Tablet: request on the start side, response beside it, each scrolling on its own.
            LinearLayout page = column(); page.setPadding(dp(20), dp(6), dp(20), 0);
            addCompactTitle(page, getString(R.string.nav_repeater), UiText.get(R.string.ui_make_one_change_see_what_happens_7d50d));
            TextView requestHeading = text(UiText.get(R.string.ui_request_4aed0), 17, TEXT); requestHeading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); ViewCompat.setAccessibilityHeading(requestHeading, true); request.addView(requestHeading, 0);
            TextView responseHeading = text(UiText.get(R.string.ui_response_6e617), 17, TEXT); responseHeading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); ViewCompat.setAccessibilityHeading(responseHeading, true); response.addView(responseHeading, 0);
            LinearLayout split = row(); split.setBaselineAligned(false);
            split.addView(paneScroll(request), new LinearLayout.LayoutParams(0, -1, 1));
            LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -1, 1); right.leftMargin = dp(20); split.addView(paneScroll(response), right);
            LinearLayout.LayoutParams splitParams = new LinearLayout.LayoutParams(-1, 0, 1); splitParams.topMargin = dp(12); page.addView(split, splitParams);
            return page;
        }
        LinearLayout body = scrollColumn(); addPageTitle(body, getString(R.string.nav_repeater), UiText.get(R.string.ui_make_one_change_see_what_happens_7d50d));
        body.addView(request); addMargin(body, response, 22);
        return asScroll(body);
    }

    /** Buttons that no longer fit (large fonts, narrow panes) scroll sideways instead of being clipped. */
    private View wrapRow(LinearLayout buttons) { HorizontalScrollView scroll = new HorizontalScrollView(this); scroll.setHorizontalScrollBarEnabled(false); scroll.addView(buttons); return scroll; }

    private ScrollView paneScroll(View pane) { ScrollView scroll = new ScrollView(this); scroll.setClipToPadding(false); scroll.setPadding(0, 0, 0, dp(30)); scroll.addView(pane, new ScrollView.LayoutParams(-1, -2)); return scroll; }

    private boolean captureRepeater() {
        if (protocolEditor != null) repeaterProtocol=protocolEditor.getSelectedItem().toString();
        if (urlEditor != null) repeaterUrl = urlEditor.getText().toString();
        if (requestEditor != null) repeaterRaw = requestEditor.getText().toString();
        if(repeaterTabId!=0)try{REPEATER_WORKSPACE.update(repeaterTabId,repeaterUrl,repeaterRaw,repeaterProtocol);}catch(IllegalArgumentException e){toast(getString(R.string.workflow_limit));return false;}
        return true;
    }

    private void searchRepeaterResponse(String needle) {
        int generation=++responseSearchGeneration;long tabId=repeaterTabId;String response=lastReplayResponse;
        if(responseSearchTask!=null)main.removeCallbacks(responseSearchTask);
        responseSearchTask=()->submitWork(()->{List<Integer> positions=new ArrayList<>();if(!needle.isEmpty())for(int index=0;positions.size()<1000&&(index=response.indexOf(needle,index))>=0;index+=needle.length())positions.add(index);onMain(()->{if(generation!=responseSearchGeneration||tabId!=repeaterTabId||replayResponse==null||!lastReplayResponse.equals(response))return;android.text.SpannableString styled=new android.text.SpannableString(response);for(int index:positions)styled.setSpan(new android.text.style.BackgroundColorSpan(AMBER),index,index+needle.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);replayResponse.setText(styled);});});main.postDelayed(responseSearchTask,180);
    }
    private void loadRepeaterTab() {
        RepeaterWorkspace.Tab tab=REPEATER_WORKSPACE.current();
        if(tab==null){REPEATER_WORKSPACE.add("Request",repeaterUrl,repeaterRaw,repeaterProtocol);tab=REPEATER_WORKSPACE.current();}
        repeaterTabId=tab.id;repeaterUrl=tab.url;repeaterRaw=tab.raw;repeaterProtocol=tab.protocol;
        lastReplayResponse=tab.response.isEmpty()?getString(R.string.ui_send_a_request_to_inspect_the_response_here_f2e06):tab.response;
        lastReplayMeta=tab.meta.isEmpty()?getString(R.string.ui_response_c4c92):tab.meta;
    }
    private void reloadRepeater() { urlEditor=requestEditor=null;protocolEditor=null;loadRepeaterTab();showPage(REPEATER); }
    private void addRepeaterTab(String url,String raw,String protocol) {
        if(!captureRepeater())return;REPEATER_WORKSPACE.add("Request",url,raw,protocol);reloadRepeater();
    }
    private void showRepeaterTabs() {
        if(!captureRepeater())return;List<RepeaterWorkspace.Tab> tabs=REPEATER_WORKSPACE.tabs();String[] names=new String[tabs.size()];
        for(int i=0;i<names.length;i++){RepeaterWorkspace.Tab t=tabs.get(i);names[i]=(t.bookmarked?"★ ":"")+t.name+" · "+t.url.substring(0,Math.min(t.url.length(),90));}
        new MaterialAlertDialogBuilder(this).setTitle(R.string.workflow_tabs).setItems(names,(d,index)->{REPEATER_WORKSPACE.select(tabs.get(index).id);reloadRepeater();}).setNegativeButton(R.string.common_cancel,null).show();
    }
    private void showRepeaterHistory() {
        if(!captureRepeater())return;RepeaterWorkspace.Tab tab=REPEATER_WORKSPACE.current();if(tab==null)return;
        String[] names=new String[tab.revisions.size()];for(int i=0;i<names.length;i++)names[i]=(i+1)+" · "+tab.revisions.get(i).url;
        new MaterialAlertDialogBuilder(this).setTitle(R.string.workflow_history).setItems(names,(d,index)->{RepeaterWorkspace.Revision r=tab.revisions.get(index);REPEATER_WORKSPACE.update(tab.id,r.url,r.raw,r.protocol);reloadRepeater();}).setPositiveButton(R.string.workflow_save_revision,(d,w)->{try{REPEATER_WORKSPACE.checkpoint(tab.id);}catch(IllegalArgumentException e){showError(getString(R.string.workflow_limit),e);}}).setNegativeButton(R.string.common_cancel,null).show();
    }
    private void showRepeaterActions() {
        if(!captureRepeater())return;RepeaterWorkspace.Tab tab=REPEATER_WORKSPACE.current();
        new MaterialAlertDialogBuilder(this).setTitle(R.string.workflow_tab_actions).setItems(new String[]{getString(R.string.workflow_rename),getString(R.string.workflow_bookmark),getString(R.string.workflow_close_tab),getString(R.string.workflow_copy_redacted)},(d,index)->{
            if(index==0){TextInputLayout name=field(getString(R.string.workflow_name),false,1);name.getEditText().setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});name.getEditText().setText(tab.name);new MaterialAlertDialogBuilder(this).setTitle(R.string.workflow_rename).setView(name).setPositiveButton(R.string.common_save,(a,b)->{REPEATER_WORKSPACE.rename(tab.id,name.getEditText().getText().toString());reloadRepeater();}).setNegativeButton(R.string.common_cancel,null).show();}
            else if(index==1){REPEATER_WORKSPACE.bookmark(tab.id);reloadRepeater();}
            else if(index==2){REPEATER_WORKSPACE.close(tab.id);repeaterUrl="https://example.com/";repeaterRaw="GET / HTTP/1.1\r\nHost: example.com\r\n\r\n";repeaterProtocol="AUTO";reloadRepeater();}
            else{String raw=repeaterRaw;submitWork(()->{try{String redacted=com.ccs.sprig.core.importer.RequestRedactor.redact(raw);onMain(()->new MaterialAlertDialogBuilder(this).setTitle(R.string.workflow_copy_redacted).setMessage(R.string.workflow_redaction_notice).setPositiveButton(R.string.workflow_copy,(a,b)->copy("HTTP request",redacted)).setNegativeButton(R.string.common_cancel,null).show());}catch(Exception e){onMain(()->showError(getString(R.string.workflow_limit),e));}});}
        }).show();
    }
    private void showImportDialog() {
        LinearLayout box=column();box.setPadding(dp(16),0,dp(16),0);TextInputLayout source=field(getString(R.string.workflow_import_hint),true,8);box.addView(source);
        new MaterialAlertDialogBuilder(this).setTitle(R.string.workflow_import).setView(box).setNeutralButton(R.string.workflow_open_file,(d,w)->{try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),IMPORT_REQUEST);}catch(Exception e){showError(getString(R.string.workflow_import_failed),e);}}).setPositiveButton(R.string.workflow_import,(d,w)->parseImportedRequest(source.getEditText().getText().toString())).setNegativeButton(R.string.common_cancel,null).show();
    }
    private void parseImportedRequest(String source) {
        captureRepeater();submitWork(()->{try{List<com.ccs.sprig.core.importer.RequestImporter.Request> requests=com.ccs.sprig.core.importer.RequestImporter.parse(source);onMain(()->{try{REPEATER_WORKSPACE.addImported(requests);reloadRepeater();}catch(Exception e){showError(getString(R.string.workflow_import_failed),e);}});}catch(Exception e){onMain(()->showError(getString(R.string.workflow_import_failed),e));}});
    }
    private void importRequestDocument(Uri uri) {
        submitWork(()->{try(java.io.InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new java.io.IOException("No document");java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){if(out.size()+n>com.ccs.sprig.core.importer.RequestImporter.MAX_INPUT)throw new java.io.IOException("Import exceeds 2 MiB");out.write(buffer,0,n);}String source=out.toString(StandardCharsets.UTF_8.name());onMain(()->parseImportedRequest(source));}catch(Exception e){onMain(()->showError(getString(R.string.workflow_import_failed),e));}});
    }
    public static List<com.ccs.sprig.projects.ProjectSnapshot.Draft> snapshotProjectDrafts() {
        List<com.ccs.sprig.projects.ProjectSnapshot.Draft> result=new ArrayList<>();for(RepeaterWorkspace.Tab t:REPEATER_WORKSPACE.tabs())result.add(new com.ccs.sprig.projects.ProjectSnapshot.Draft((t.bookmarked?"★ ":"")+t.name,t.url,t.raw,t.protocol));return result;
    }
    public static void restoreProjectDrafts(List<com.ccs.sprig.projects.ProjectSnapshot.Draft> drafts) {
        RepeaterWorkspace checked=new RepeaterWorkspace();for(com.ccs.sprig.projects.ProjectSnapshot.Draft d:drafts)checked.add(d.name,d.url,d.raw,d.protocol);
        REPEATER_WORKSPACE.clear();for(com.ccs.sprig.projects.ProjectSnapshot.Draft d:drafts)REPEATER_WORKSPACE.add(d.name,d.url,d.raw,d.protocol);projectDraftsRestored=true;
    }

    private void retainDraft() {
        captureRepeater(); DRAFT.initialized = true; DRAFT.url = repeaterUrl; DRAFT.request = repeaterRaw;
        DRAFT.decoder = decoderInput; DRAFT.decoderMode = decoderMode;
        DRAFT.protocol = repeaterProtocol;
    }

    private void templateFromUrl() {
        try {
            Uri uri = Uri.parse(urlEditor.getText().toString().trim());
            if (uri.getHost() == null || (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))) throw new IllegalArgumentException(UiText.get(R.string.ui_enter_an_http_or_https_url_f1d37));
            String path = uri.getEncodedPath(); if (path == null || path.isEmpty()) path = "/";
            if (uri.getEncodedQuery() != null) path += "?" + uri.getEncodedQuery();
            String host = uri.getHost(); if (uri.getPort() != -1) host += ":" + uri.getPort();
            String wireTemplate="GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nAccept: */*\r\nConnection: close\r\n\r\n";
            requestEditor.setText(wireTemplate);
        } catch (Exception e) { showError(UiText.get(R.string.ui_cannot_create_request_e3804), e); }
    }

    private void sendReplay() {
        if(!captureRepeater()||replayBusy)return;
        String url = repeaterUrl.trim();
        if (!(url.startsWith("http://") || url.startsWith("https://"))) { toast(UiText.get(R.string.ui_use_an_http_or_https_target_url_f25e5)); return; }
        if (repeaterRaw.trim().isEmpty()) { toast(UiText.get(R.string.ui_enter_a_raw_http_request_f7b64)); return; }
        replayBusy = true; replayButton.setEnabled(false); replayButton.setText(getString(R.string.sending));
        final boolean rawMode = repeaterRawMode, preserveHost = repeaterPreserveHost;
        if (rawMode && !("HTTP/1.1".equals(repeaterProtocol) || "HTTP/2".equals(repeaterProtocol))) { finishReplay(); toast(getString(R.string.repeater_raw_protocol)); return; }
        final byte[] raw = rawMode ? exactRaw(repeaterRaw) : canonicalRaw(repeaterRaw);
        final String selectedProtocol = repeaterProtocol;
        final long requestTabId=repeaterTabId;
        try{REPEATER_WORKSPACE.checkpoint(requestTabId);}catch(IllegalArgumentException e){finishReplay();showError(getString(R.string.workflow_limit),e);return;}
        if(!submitWork(() -> {
            try {
                com.ccs.sprig.core.proxy.ProxyServer.RawReply rawReply = rawMode ? app().getProxy().replayRaw(url, raw, selectedProtocol) : null;
                // Raw mode sends bytes exactly as typed; only parsed Repeater sends go through session handling rules.
                Exchange exchange = rawReply != null ? rawReply.exchange : app().sendTool(com.ccs.sprig.core.session.SessionRule.Tool.REPEATER, url, raw, selectedProtocol, preserveHost);
                String response = rawResponse(exchange); String summary = exchange.protocol + "  ·  " + exchange.status + "  ·  " + exchange.durationMillis + " ms  ·  " + bytes(exchange.responseBody == null ? 0 : exchange.responseBody.length);
                if (exchange.error != null && !exchange.error.isEmpty()) response += "\n\n" + exchange.error;
                if (rawReply == null) {
                    // Session rules may replace cookies the user typed; say so instead of changing the request silently.
                    try {
                        String typed = com.ccs.sprig.core.session.RawEdit.parse(raw).header("Cookie");
                        java.util.Set<String> replaced = com.ccs.sprig.core.session.RawEdit.changedCookies(typed, com.ccs.sprig.core.session.RawEdit.cookieHeader(exchange.requestHeaders));
                        replaced.retainAll(com.ccs.sprig.core.session.RawEdit.cookieValues(typed).keySet());
                        if (!replaced.isEmpty()) summary += "  ·  " + getString(R.string.repeater_session_cookies, String.join(", ", replaced));
                    } catch (java.io.IOException unparsable) { /* the request was sent as typed; nothing to compare */ }
                }
                if (rawReply != null) {
                    summary += "  ·  " + getString(R.string.repeater_raw_sent, rawReply.sentBytes);
                    if (rawReply.surplus.length > 0) response += "\n\n" + getString(R.string.repeater_raw_surplus) + "\n" + bodyText(rawReply.surplus);
                }
                final String result = response, metadata = summary;
                onMain(() -> { REPEATER_WORKSPACE.response(requestTabId,result,metadata);if(repeaterTabId==requestTabId){loadRepeaterTab();if(replayResponse!=null)replayResponse.setText(lastReplayResponse);if(replayMeta!=null)replayMeta.setText(lastReplayMeta);}finishReplay(); });
            } catch (Exception e) { onMain(() -> {REPEATER_WORKSPACE.response(requestTabId,message(e),getString(R.string.ui_request_failed_8bd1e));if(repeaterTabId==requestTabId){loadRepeaterTab();if(replayResponse!=null)replayResponse.setText(lastReplayResponse);if(replayMeta!=null)replayMeta.setText(lastReplayMeta);}finishReplay(); }); }
        })) finishReplay();
    }

    private interface ToggleListener { void changed(boolean value); }

    private View repeaterToggle(String title, String subtitle, boolean checked, ToggleListener listener) {
        LinearLayout row = row(); row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = column(); words.addView(text(title, 14, TEXT));
        TextView description = text(subtitle, 11, MUTED); description.setLineSpacing(dp(2), 1); addMargin(words, description, 3);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialSwitch toggle = new MaterialSwitch(this); toggle.setContentDescription(title); toggle.setChecked(checked);
        toggle.setOnCheckedChangeListener((button, value) -> listener.changed(value)); row.addView(toggle);
        return row;
    }

    private void showGroupDialog() {
        if (!captureRepeater() || replayBusy) return;
        LinearLayout form = column(); form.setPadding(dp(24), dp(8), dp(24), 0);
        TextView note = text(getString(R.string.repeater_group_note, com.ccs.sprig.core.raw.Http2Burst.MAX_REQUESTS, com.ccs.sprig.core.proxy.ProxyServer.HTTP1_GROUP_LIMIT), 12, MUTED); note.setLineSpacing(dp(2), 1); form.addView(note);
        TextInputLayout copies = field(getString(R.string.repeater_group_copies), false, 1);
        copies.getEditText().setInputType(android.text.InputType.TYPE_CLASS_NUMBER); copies.getEditText().setFilters(new InputFilter[]{new InputFilter.LengthFilter(2)}); copies.getEditText().setText(String.format(Locale.US, "%d", 20));
        addMargin(form, copies, 12);
        TextInputLayout payloads = field(getString(R.string.repeater_group_payloads), true, 3);
        payloads.getEditText().setFilters(new InputFilter[]{new InputFilter.LengthFilter(64 * 1024)});
        addMargin(form, payloads, 10);
        final boolean[] allTabs = {false};
        addMargin(form, repeaterToggle(getString(R.string.repeater_group_all_tabs), getString(R.string.repeater_group_all_tabs_note), false, value -> { allTabs[0] = value; copies.setEnabled(!value); payloads.setEnabled(!value); }), 12);
        new MaterialAlertDialogBuilder(this).setTitle(R.string.repeater_group_send).setView(form)
                .setPositiveButton(R.string.send_request, (dialog, which) -> {
                    int count; try { count = Integer.parseInt(copies.getEditText().getText().toString().trim()); } catch (NumberFormatException invalid) { count = 0; }
                    sendGroup(count, allTabs[0], payloads.getEditText().getText().toString());
                }).setNegativeButton(R.string.common_cancel, null).show();
    }

    /** Sends the current tab several times, or every open tab of the same origin once, as one synchronized group. */
    private void sendGroup(int copies, boolean allTabs, String payloadText) {
        if (!captureRepeater() || replayBusy) return;
        final String url = repeaterUrl.trim(), protocol = repeaterProtocol; final boolean rawMode = repeaterRawMode, preserveHost = repeaterPreserveHost; final long requestTabId = repeaterTabId;
        if (!(url.startsWith("http://") || url.startsWith("https://"))) { toast(UiText.get(R.string.ui_use_an_http_or_https_target_url_f25e5)); return; }
        if ("HTTP/3".equals(protocol) || (rawMode && "AUTO".equals(protocol))) { toast(getString(rawMode ? R.string.repeater_raw_protocol : R.string.repeater_group_protocol)); return; }
        final List<String> drafts = new ArrayList<>();
        if (allTabs) { String origin = originOf(url); for (RepeaterWorkspace.Tab tab : REPEATER_WORKSPACE.tabs()) if (origin != null && origin.equals(originOf(tab.url.trim())) && !tab.raw.trim().isEmpty()) drafts.add(tab.raw); }
        else if (!payloadText.trim().isEmpty()) {
            List<String> payloads = new ArrayList<>();
            for (String line : payloadText.split("\n")) if (!line.isEmpty() && payloads.size() <= com.ccs.sprig.core.raw.Http2Burst.MAX_REQUESTS) payloads.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
            if (payloads.isEmpty() || payloads.size() > com.ccs.sprig.core.raw.Http2Burst.MAX_REQUESTS) { toast(getString(R.string.repeater_group_invalid, com.ccs.sprig.core.raw.Http2Burst.MAX_REQUESTS)); return; }
            try { drafts.addAll(com.ccs.sprig.core.raw.RawRequests.expand(repeaterRaw, payloads)); }
            catch (IllegalArgumentException invalid) { toast(getString(R.string.repeater_group_marker)); return; }
        }
        else if (!repeaterRaw.trim().isEmpty()) for (int i = 0; i < copies; i++) drafts.add(repeaterRaw);
        if (drafts.isEmpty() || drafts.size() > com.ccs.sprig.core.raw.Http2Burst.MAX_REQUESTS) { toast(getString(R.string.repeater_group_invalid, com.ccs.sprig.core.raw.Http2Burst.MAX_REQUESTS)); return; }
        replayBusy = true; if (replayButton != null) { replayButton.setEnabled(false); replayButton.setText(getString(R.string.sending)); }
        if (!submitWork(() -> {
            try {
                List<byte[]> requests = new ArrayList<>(drafts.size());
                for (String draft : drafts) requests.add(rawMode ? exactRaw(draft) : canonicalRaw(draft));
                List<Exchange> exchanges = app().getProxy().replayGroup(url, requests, protocol, rawMode, preserveHost);
                final String result = groupReport(exchanges), metadata = groupMeta(exchanges);
                onMain(() -> showGroupResult(requestTabId, result, metadata));
            } catch (Exception e) { onMain(() -> showGroupResult(requestTabId, message(e), getString(R.string.ui_request_failed_8bd1e))); }
        })) finishReplay();
    }

    private void showGroupResult(long tabId, String result, String metadata) {
        REPEATER_WORKSPACE.response(tabId, result, metadata);
        if (repeaterTabId == tabId) { loadRepeaterTab(); if (replayResponse != null) replayResponse.setText(lastReplayResponse); if (replayMeta != null) replayMeta.setText(lastReplayMeta); }
        finishReplay();
    }

    private String groupMeta(List<Exchange> exchanges) {
        java.util.Map<String, Integer> statuses = new java.util.TreeMap<>();
        for (Exchange exchange : exchanges) statuses.merge(exchange.status == 0 ? getString(R.string.repeater_group_failed) : Integer.toString(exchange.status), 1, Integer::sum);
        StringBuilder summary = new StringBuilder();
        for (java.util.Map.Entry<String, Integer> entry : statuses.entrySet()) summary.append(summary.length() == 0 ? "" : ", ").append(entry.getKey()).append(" × ").append(entry.getValue());
        Exchange first = exchanges.get(0);
        return (first.upstreamProtocol.isEmpty() ? first.protocol : first.upstreamProtocol) + "  ·  " + getString(R.string.repeater_group_count, exchanges.size()) + "  ·  " + summary;
    }

    private String groupReport(List<Exchange> exchanges) {
        StringBuilder report = new StringBuilder();
        for (int i = 0; i < exchanges.size(); i++) {
            Exchange exchange = exchanges.get(i);
            report.append('#').append(i + 1).append("  ").append(exchange.status == 0 ? "---" : Integer.toString(exchange.status)).append("  ")
                    .append(bytes(exchange.responseBody == null ? 0 : exchange.responseBody.length)).append("  ").append(exchange.durationMillis).append(" ms");
            if (exchange.error != null && !exchange.error.isEmpty()) report.append("  ").append(exchange.error);
            report.append('\n');
        }
        report.append('\n').append(getString(R.string.repeater_group_history)).append("\n\n").append(getString(R.string.repeater_group_first)).append('\n').append(rawResponse(exchanges.get(0)));
        return report.toString();
    }

    private static String originOf(String url) {
        try { java.net.URI uri = new java.net.URI(url); if (uri.getScheme() == null || uri.getHost() == null) return null; int port = uri.getPort() < 0 ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80) : uri.getPort(); return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port; }
        catch (java.net.URISyntaxException invalid) { return null; }
    }

    /** Raw mode: the text is sent as written; only editor line breaks become CRLF, in the head and the body alike. */
    static byte[] exactRaw(String raw) { return raw.replace("\r\n", "\n").replace("\n", "\r\n").getBytes(StandardCharsets.ISO_8859_1); }

    private boolean submitWork(Runnable task){return UiWorkQueue.submit(work,task,()->toast(getString(R.string.workspace_busy)));}

    private void finishReplay() { replayBusy = false; if (replayButton != null) { replayButton.setEnabled(true); replayButton.setText(getString(R.string.send_request)); } }

    /** Tools grouped by task, each with what it does, when to use it and whether it sends requests. */
    private View buildTools() {
        LinearLayout body = scrollColumn(); addPageTitle(body, getString(R.string.nav_tools), getString(R.string.page_tools_subtitle));
        int columns = contentWidthDp() >= 1000 ? 3 : contentWidthDp() >= 600 ? 2 : 1;
        boolean first = true;
        for (ToolCatalog.Group group : ToolCatalog.Group.values()) {
            List<ToolCatalog.Tool> tools = ToolCatalog.group(group);
            tools.remove(ToolCatalog.SITE_MAP); // The site map is the Target page.
            if (tools.isEmpty()) continue;
            TextView heading = text(getString(group.title), 18, TEXT); heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); ViewCompat.setAccessibilityHeading(heading, true); addMargin(body, heading, first ? 0 : 28); first = false;
            TextView detail = text(getString(group.detail), 12, MUTED); detail.setLineSpacing(dp(2), 1); addMargin(body, detail, 4);
            LinearLayout line = null;
            for (int i = 0; i < tools.size(); i++) {
                if (i % columns == 0) { line = row(); line.setBaselineAligned(false); addMargin(body, line, 12); }
                ToolCatalog.Tool tool = tools.get(i);
                LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -1, 1); if (i % columns != 0) cell.leftMargin = dp(12);
                line.addView(tool == ToolCatalog.DECODER ? decoderCard() : toolCard(tool), cell);
            }
            for (int k = tools.size() % columns; k != 0 && k < columns; k++) { LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(0, 1, 1); gap.leftMargin = dp(12); line.addView(new View(this), gap); }
        }
        return asScroll(body);
    }

    private LinearLayout toolHeader(LinearLayout box, ToolCatalog.Tool tool) {
        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(getString(tool.title), 18, PRIMARY); title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView kind = label(getString(tool.kind.label), tool.kind == ToolCatalog.Kind.ACTIVE ? AMBER : tool.kind == ToolCatalog.Kind.PASSIVE ? PRIMARY : MUTED);
        kind.setPadding(dp(8), dp(5), dp(8), dp(5)); kind.setBackground(round(SURFACE_HIGH, 10)); LinearLayout.LayoutParams kindParams = new LinearLayout.LayoutParams(-2, -2); kindParams.leftMargin = dp(8); top.addView(kind, kindParams);
        box.addView(top);
        TextView what = text(getString(tool.what), 13, TEXT); what.setLineSpacing(dp(2), 1); addMargin(box, what, 8);
        TextView when = text(getString(R.string.tools_when_prefix, getString(tool.when)), 12, MUTED); when.setLineSpacing(dp(2), 1); addMargin(box, when, 6);
        return box;
    }

    private View toolCard(ToolCatalog.Tool tool) {
        MaterialCardView panel = card(SURFACE, 20); LinearLayout box = column(); box.setPadding(dp(18), dp(16), dp(18), dp(14));
        toolHeader(box, tool);
        View space = new View(this); box.addView(space, new LinearLayout.LayoutParams(1, 0, 1));
        MaterialButton open = button(getString(tool.open), GlyphDrawable.Kind.ARROW, false);
        open.setOnClickListener(v -> openTool(tool)); box.addView(open, spaced(-2, -2, 12));
        panel.addView(box, new FrameLayout.LayoutParams(-1, -1)); return panel;
    }

    private void openTool(ToolCatalog.Tool tool) {
        if (tool == ToolCatalog.PAYLOAD_RUNNER) { showPayloadRunner(); return; }
        if (tool.screen == null) return;
        if (tool == ToolCatalog.BROWSER) { BrowserActivity.open(this, null); return; }
        captureRepeater(); startActivity(new Intent(this, tool.screen).putExtra("seed_url", repeaterUrl));
    }

    private View decoderCard() {
        MaterialCardView decoder = card(SURFACE, 20); LinearLayout inner = column(); inner.setPadding(dp(18), dp(16), dp(18), dp(14));
        toolHeader(inner, ToolCatalog.DECODER);
        Spinner mode = new Spinner(this); mode.setMinimumHeight(dp(48)); mode.setContentDescription(getString(R.string.decoder_mode)); ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"Base64", UiText.get(R.string.ui_url_encoding_df1d6), UiText.get(R.string.ui_hexadecimal_54b1a), "SHA-256"}); mode.setAdapter(adapter); mode.setSelection(decoderMode); addMargin(inner, mode, 10);
        TextInputLayout input = field(UiText.get(R.string.ui_input_b568d), true, 4); input.getEditText().setText(decoderInput); watch(input.getEditText(), value -> decoderInput = value); addMargin(inner, input, 10);
        TextView result = code(UiText.get(R.string.ui_output_appears_here_a4dc1)); result.setTextColor(MUTED); result.setMinHeight(dp(80));
        LinearLayout actions = row(); MaterialButton encode = button(UiText.get(R.string.ui_encode_782e8), null, false), decode = button(UiText.get(R.string.ui_decode_df50d), null, false);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -2, 1); actions.addView(encode, half); LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, -2, 1); half2.leftMargin = dp(10); actions.addView(decode, half2); addMargin(inner, actions, 12);
        encode.setOnClickListener(v -> decodeText(mode.getSelectedItemPosition(), input.getEditText().getText().toString(), false, result));
        decode.setOnClickListener(v -> decodeText(mode.getSelectedItemPosition(), input.getEditText().getText().toString(), true, result));
        MaterialCardView output = card(BACKGROUND, 14); output.addView(result); addMargin(inner, output, 12);
        MaterialButton copyResult = textButton(UiText.get(R.string.ui_copy_output_944a2)); copyResult.setOnClickListener(v -> copy(UiText.get(R.string.ui_decoder_output_3dcae), result.getText().toString())); inner.addView(copyResult); decoder.addView(inner);
        return decoder;
    }

    private void decodeText(int mode, String input, boolean decode, TextView output) {
        decoderMode = mode;
        try {
            String result;
            switch (mode) {
                case 1: result = decode ? URLDecoder.decode(input, "UTF-8") : URLEncoder.encode(input, "UTF-8"); break;
                case 2: result = decode ? new String(fromHex(input), StandardCharsets.UTF_8) : toHex(input.getBytes(StandardCharsets.UTF_8)); break;
                case 3: if (decode) throw new IllegalArgumentException(UiText.get(R.string.ui_sha_256_is_a_digest_and_cannot_be_decoded_568b8)); result = toHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); break;
                default: result = decode ? new String(Base64.getMimeDecoder().decode(input), StandardCharsets.UTF_8) : Base64.getEncoder().encodeToString(input.getBytes(StandardCharsets.UTF_8));
            }
            output.setTextColor(TEXT); output.setText(result);
        } catch (Exception e) { output.setTextColor(ERROR); output.setText(message(e)); }
    }

    private View buildSettings() {
        LinearLayout body = scrollColumn(); addPageTitle(body, getString(R.string.nav_settings), UiText.get(R.string.ui_your_session_your_rules_90cdf));
        MaterialCardView proxy = card(SURFACE, 20);
        LinearLayout proxyBody = column(); proxyBody.setPadding(dp(18), dp(17), dp(18), dp(15));
        proxyBody.addView(text(getString(R.string.proxy_title), 16, TEXT));
        proxySummary = text("", 13, MUTED); addMargin(proxyBody, proxySummary, 7);
        proxyExplanation = text("", 12, MUTED); proxyExplanation.setLineSpacing(dp(2), 1); addMargin(proxyBody, proxyExplanation, 8);
        MaterialButton networkSettings = textButton(getString(R.string.proxy_open_settings));
        networkSettings.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS)); }
            catch (android.content.ActivityNotFoundException unavailable) { toast(getString(R.string.link_unavailable)); }
        });
        proxyBody.addView(networkSettings); proxy.addView(proxyBody); body.addView(proxy); refreshSystemProxy();
        MaterialCardView ca = card(PRIMARY_DARK, 22); LinearLayout certificate = column(); certificate.setPadding(dp(18), dp(18), dp(18), dp(18));
        TextView caTitle = text(UiText.get(R.string.ui_https_inspection_aa985), 20, PRIMARY); caTitle.setCompoundDrawablesWithIntrinsicBounds(icon(GlyphDrawable.Kind.CERTIFICATE, PRIMARY), null, null, null); caTitle.setCompoundDrawablePadding(dp(10)); certificate.addView(caTitle);
        TextView caText = text(UiText.get(R.string.ui_install_this_device_s_sprig_ca_certificate_in_your_test_2aff7), 12, Color.rgb(176, 207, 184)); caText.setLineSpacing(dp(3), 1); addMargin(certificate, caText, 12);
        MaterialButton export = button(UiText.get(R.string.ui_export_ca_certificate_2fbf3), GlyphDrawable.Kind.EXPORT, true); export.setOnClickListener(v -> exportCa()); addMargin(certificate, export, 15);
        MaterialButton instructions = textButton(UiText.get(R.string.ui_certificate_setup_5b9f5)); instructions.setTextColor(PRIMARY); instructions.setOnClickListener(v -> showCertificateSetup()); certificate.addView(instructions); ca.addView(certificate); addMargin(body, ca, 12);

        addMargin(body, label(UiText.get(R.string.ui_capture_e80d5), MUTED), 24);
        body.addView(settingToggle(UiText.get(R.string.ui_inspect_https_8dbb7), UiText.get(R.string.ui_issue_local_certificates_for_hosts_in_scope_9f0e4), "mitm", true), spaced(-1, -2, 10));
        body.addView(settingToggle(UiText.get(R.string.ui_inspect_http_3_22803), UiText.get(R.string.ui_terminate_in_scope_quic_connections_with_the_local_ca_513d1), "http3", true), spaced(-1, -2, 10));
        body.addView(settingToggle(UiText.get(R.string.ui_prefer_inspectable_https_86ee4), UiText.get(R.string.ui_block_quic_when_http_3_inspection_cannot_handle_the_flo_8cf6c), "blocked_quic", true), spaced(-1, -2, 10));

        MaterialCardView apps = card(SURFACE, 20); LinearLayout appsBody = column(); appsBody.setPadding(dp(18), dp(17), dp(18), dp(15)); appsBody.addView(text(UiText.get(R.string.ui_apps_to_capture_e979a), 16, TEXT));
        Set<String> selected = app().getPreferences().getStringSet("selected_apps", Collections.emptySet());
        addMargin(appsBody, text(selected.isEmpty() ? UiText.get(R.string.ui_all_apps_except_sprig_itself_0f56e) : getString(R.string.selected_apps_count, selected.size()), 12, MUTED), 6);
        addMargin(appsBody, text(getString(R.string.app_picker_privacy), 12, MUTED), 8);
        MaterialButton choose = textButton(UiText.get(R.string.ui_choose_apps_59367)); choose.setOnClickListener(v -> chooseApps()); appsBody.addView(choose); apps.addView(appsBody); addMargin(body, apps, 10);

        MaterialCardView scopeLink = card(SURFACE, 20); LinearLayout scopeRow = row(); scopeRow.setGravity(Gravity.CENTER_VERTICAL); scopeRow.setPadding(dp(18), dp(10), dp(8), dp(10));
        TextView moved = text(getString(R.string.settings_scope_moved), 13, MUTED); moved.setLineSpacing(dp(2), 1); scopeRow.addView(moved, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton openTarget = textButton(getString(R.string.nav_target)); openTarget.setTextColor(PRIMARY); openTarget.setOnClickListener(v -> showPage(TARGET)); scopeRow.addView(openTarget);
        scopeLink.addView(scopeRow); addMargin(body, scopeLink, 10);
        TextView restart = text(UiText.get(R.string.ui_app_selection_and_quic_changes_apply_to_the_next_captur_b22ab), 11, MUTED); restart.setLineSpacing(dp(2), 1); addMargin(body, restart, 12);

        addMargin(body, label(UiText.get(R.string.ui_session_c1085), MUTED), 24);
        MaterialButton diagnostics = button(getString(R.string.diagnostics_title), GlyphDrawable.Kind.EXPORT, false);
        diagnostics.setOnClickListener(v -> startActivity(new Intent(this, DiagnosticsActivity.class))); addMargin(body, diagnostics, 12);
        MaterialButton projects = button(getString(R.string.projects_title), GlyphDrawable.Kind.EXPORT, false);
        projects.setOnClickListener(v -> startActivity(new Intent(this, ProjectsActivity.class))); addMargin(body, projects, 12);
        MaterialButton har = button(UiText.get(R.string.ui_export_traffic_as_har_39edf), GlyphDrawable.Kind.EXPORT, false); har.setOnClickListener(v -> exportHar()); addMargin(body, har, 12);
        MaterialButton clear = button(UiText.get(R.string.ui_clear_http_history_6b4aa), GlyphDrawable.Kind.TRASH, false); clear.setOnClickListener(v -> confirmClear()); addMargin(body, clear, 8);
        MaterialCardView about = card(SURFACE, 20);
        LinearLayout info = column(); info.setPadding(dp(18), dp(17), dp(18), dp(17));
        info.addView(text(getString(R.string.about_title), 18, TEXT));
        android.content.pm.PackageInfo installed = AppInformation.installed(this);
        TextView identity = text(getString(R.string.about_package, getPackageName()) + "\n"
                + getString(R.string.about_version, installed.versionName) + "\n"
                + getString(R.string.about_version_code, AppInformation.versionCode(installed)), 13, MUTED);
        identity.setTextIsSelectable(true); addMargin(info, identity, 10);
        TextView beta = text(getString(R.string.about_beta), 12, MUTED); beta.setTextIsSelectable(true); addMargin(info, beta, 10);
        MaterialButton source = textButton(getString(R.string.about_source));
        source.setOnClickListener(v -> AppInformation.openSource(this)); info.addView(source);
        MaterialButton privacy = textButton(getString(R.string.privacy_policy));
        privacy.setOnClickListener(v -> AppInformation.openPrivacy(this)); info.addView(privacy);
        TextView sourceUrl = text(getString(R.string.source_code_url), 11, MUTED); sourceUrl.setTextIsSelectable(true); info.addView(sourceUrl);
        MaterialButton language = textButton(getString(R.string.language_settings));
        language.setOnClickListener(v -> AppInformation.openLanguageSettings(this)); info.addView(language);
        info.addView(text(getString(R.string.language_settings_hint), 11, MUTED));
        MaterialButton feedback = textButton(getString(R.string.send_feedback));
        feedback.setOnClickListener(v -> AppInformation.sendFeedback(this)); info.addView(feedback);
        MaterialButton notice = textButton(getString(R.string.show_beta_notice));
        notice.setOnClickListener(v -> {
            if (getSupportFragmentManager().findFragmentByTag(BetaNoticeDialog.TAG) == null)
                new BetaNoticeDialog().show(getSupportFragmentManager(), BetaNoticeDialog.TAG);
        }); info.addView(notice); about.addView(info); addMargin(body, about, 20);
        TextView foot = text(UiText.get(R.string.ui_sprig_java_edition_nlocal_inspection_workspace_no_cloud_a2bfd), 10, MUTED); foot.setLineSpacing(dp(5), 1); foot.setGravity(Gravity.CENTER); addMargin(body, foot, 30);
        return asScroll(body);
    }

    private void refreshSystemProxy() {
        SystemProxyStatus status = SystemProxyStatus.read(this);
        proxySummary.setText(status.summary(this));
        proxySummary.setTextColor(status.kind == SystemProxyStatus.Kind.LOOPBACK ? AMBER : MUTED);
        proxyExplanation.setText(status.explanationResource());
    }

    private View settingToggle(String title, String subtitle, String key, boolean fallback) {
        MaterialCardView card = card(SURFACE, 20); LinearLayout row = row(); row.setPadding(dp(18), dp(14), dp(12), dp(14)); row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = column(); words.addView(text(title, 16, TEXT)); TextView description = text(subtitle, 11, MUTED); description.setLineSpacing(dp(2), 1); addMargin(words, description, 6); row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialSwitch toggle = new MaterialSwitch(this); toggle.setContentDescription(title); toggle.setChecked(app().getPreferences().getBoolean(key, fallback)); toggle.setOnCheckedChangeListener((b, value) -> { app().getPreferences().edit().putBoolean(key, value).apply(); app().applySettings(); }); row.addView(toggle); card.addView(row); return card;
    }

    private void chooseApps() {
        toast(UiText.get(R.string.ui_loading_available_apps_69044));
        submitWork(() -> {
            List<CaptureAppCatalog.Entry> choices = CaptureAppCatalog.load(getPackageManager(), getPackageName());
            onMain(() -> {
                Set<String> selected = new HashSet<>(app().getPreferences().getStringSet("selected_apps", Collections.emptySet()));
                String[] names = new String[choices.size()]; boolean[] checked = new boolean[choices.size()];
                for (int i = 0; i < choices.size(); i++) { names[i] = choices.get(i).name + "\n" + choices.get(i).packageName; checked[i] = selected.contains(choices.get(i).packageName); }
                new MaterialAlertDialogBuilder(this).setTitle(UiText.get(R.string.ui_apps_to_capture_e979a)).setMultiChoiceItems(names, checked, (dialog, which, isChecked) -> { String packageName = choices.get(which).packageName; if (isChecked) selected.add(packageName); else selected.remove(packageName); })
                        .setPositiveButton(getString(R.string.common_save), (dialog, which) -> { app().getPreferences().edit().putStringSet("selected_apps", new HashSet<>(selected)).apply(); showPage(SETTINGS_TAB); toast(UiText.get(R.string.ui_app_selection_saved_for_the_next_capture_a9e40)); })
                        .setNeutralButton(UiText.get(R.string.ui_all_apps_6f334), (dialog, which) -> { app().getPreferences().edit().putStringSet("selected_apps", Collections.emptySet()).apply(); showPage(SETTINGS_TAB); })
                        .setNegativeButton(getString(R.string.common_cancel), null).show();
            });
        });
    }

    private void showCertificateSetup() {
        LinearLayout body = column(); body.setPadding(dp(24), dp(4), dp(24), dp(4));
        TextView instructions = text(UiText.get(R.string.ui_1_export_the_ca_certificate_to_a_location_on_this_devic_a89be), 13, TEXT); instructions.setLineSpacing(dp(3), 1); body.addView(instructions);
        TextView fingerprint = text(UiText.get(R.string.ui_loading_ca_fingerprint_7bce3), 10, MUTED); fingerprint.setTypeface(Typeface.MONOSPACE); fingerprint.setTextIsSelectable(true); addMargin(body, fingerprint, 18);
        new MaterialAlertDialogBuilder(this).setTitle(UiText.get(R.string.ui_trust_the_sprig_ca_225c8)).setView(body).setPositiveButton(UiText.get(R.string.ui_open_security_settings_2fbbf), (dialog, which) -> {
            try { startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); } catch (Exception e) { showError(UiText.get(R.string.ui_cannot_open_settings_e51a9), e); }
        }).setNegativeButton(getString(R.string.common_close), null).show();
        if(!submitWork(() -> { try { String value = app().getProxy().getAuthority().fingerprint(); onMain(() -> fingerprint.setText(getString(R.string.fingerprint,value))); } catch (Exception e) { onMain(() -> fingerprint.setText(message(e))); } })) fingerprint.setText(R.string.workspace_busy);
    }

    private void exportHar() { createDocument(EXPORT_HAR, "application/json", "sprig-session-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".har"); }
    private void exportCa() { createDocument(EXPORT_CA, "application/x-x509-ca-cert", "sprig-ca.cer"); }
    private void createDocument(int code, String type, String name) {
        try { startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE, name), code); }
        catch (Exception e) { showError(UiText.get(R.string.ui_cannot_open_document_picker_2a345), e); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if(request==IMPORT_REQUEST){if(result==Activity.RESULT_OK&&data!=null&&data.getData()!=null)importRequestDocument(data.getData());return;}
        if (request == VPN_PERMISSION) { if (result == Activity.RESULT_OK) startCapture(); else toast(UiText.get(R.string.ui_vpn_permission_was_not_granted_411c8)); return; }
        if (result != Activity.RESULT_OK || data == null || data.getData() == null || (request != EXPORT_HAR && request != EXPORT_CA)) return;
        Uri destination = data.getData();
        submitWork(() -> {
            try (OutputStream stream = getContentResolver().openOutputStream(destination, "wt")) {
                if (stream == null) throw new IllegalStateException(UiText.get(R.string.ui_the_selected_document_could_not_be_opened_76329));
                if (request == EXPORT_HAR) app().exportHar(stream); else stream.write(app().getProxy().getAuthority().certificateDer());
                onMain(() -> toast(request == EXPORT_HAR ? UiText.get(R.string.ui_har_file_exported_7da5c) : UiText.get(R.string.ui_ca_certificate_exported_3de0a)));
            } catch (Exception e) { onMain(() -> showError(UiText.get(R.string.ui_export_failed_d6c17), e)); }
        });
    }

    private void confirmClear() {
        new MaterialAlertDialogBuilder(this).setTitle(UiText.get(R.string.ui_clear_http_history_119e1)).setMessage(UiText.get(R.string.ui_this_removes_the_current_session_s_captured_requests_an_7ac91)).setPositiveButton(UiText.get(R.string.ui_clear_history_53b51), (dialog, which) -> { app().getStore().clear(); refreshTraffic(); toast(UiText.get(R.string.ui_http_history_cleared_7f5fa)); }).setNegativeButton(getString(R.string.common_cancel), null).show();
    }

    private void showPayloadRunner() {
        if (payloadRunner != null && !payloadRunner.isCancelled()) { toast(UiText.get(R.string.ui_a_payload_replay_is_already_running_db571)); return; }
        captureRepeater();
        LinearLayout body = column(); body.setPadding(dp(20), 0, dp(20), 0);
        TextInputLayout target = field(UiText.get(R.string.ui_target_url_b7d8a), false, 1); target.getEditText().setText(repeaterUrl); body.addView(target);
        TextView guide = text(UiText.get(R.string.ui_place_payload_in_the_request_where_each_value_should_go_40f4a), 12, MUTED); guide.setLineSpacing(dp(2), 1); addMargin(body, guide, 12);
        TextInputLayout template = field(UiText.get(R.string.ui_raw_request_template_25248), true, 7); template.getEditText().setText(repeaterRaw); addMargin(body, template, 12);
        TextInputLayout values = field(UiText.get(R.string.ui_payloads_one_per_line_99b83), true, 4); addMargin(body, values, 12);
        TextInputLayout delay = field(UiText.get(R.string.ui_delay_between_requests_ms_b6cd7), false, 1); delay.getEditText().setInputType(android.text.InputType.TYPE_CLASS_NUMBER); delay.getEditText().setText(R.string.payload_default_delay); addMargin(body, delay, 12);
        ScrollView scroll = new ScrollView(this); scroll.addView(body); final androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this).setTitle(UiText.get(R.string.ui_payload_replay_85484)).setView(scroll).setPositiveButton(UiText.get(R.string.ui_run_payloads_377c8), null).setNegativeButton(getString(R.string.common_cancel), null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String url = target.getEditText().getText().toString().trim(), raw = template.getEditText().getText().toString();
            String list = values.getEditText().getText().toString(); long pause;
            try { pause = Long.parseLong(delay.getEditText().getText().toString()); } catch (NumberFormatException e) { delay.setError(UiText.get(R.string.ui_enter_a_delay_in_milliseconds_442ab)); return; }
            if (!(url.startsWith("http://") || url.startsWith("https://"))) { target.setError(UiText.get(R.string.ui_use_an_http_or_https_target_url_f25e5)); return; }
            if (!raw.contains("{{payload}}")) { template.setError(UiText.get(R.string.ui_add_a_payload_replacement_marker_2c098)); return; }
            if (pause < 100 || pause > 60000) { delay.setError(UiText.get(R.string.ui_use_a_delay_from_100_to_60000_ms_a1fda)); return; }
            if (list.isEmpty()) { values.setError(UiText.get(R.string.ui_enter_at_least_one_payload_61ce4)); return; }
            List<String> payloads = java.util.Arrays.asList(list.split("\\r?\\n", -1));
            if (payloads.size() > 500) { values.setError(UiText.get(R.string.ui_use_no_more_than_500_payloads_1b9a2)); return; }
            dialog.dismiss(); runPayloads(url, new String(canonicalRaw(raw), StandardCharsets.ISO_8859_1), payloads, pause);
        })); dialog.show();
    }

    private void runPayloads(String url, String template, List<String> payloads, long pause) {
        PayloadRunner runner = new PayloadRunner(); payloadRunner = runner;
        LinearLayout body = column(); body.setPadding(dp(20), 0, dp(20), 0); TextView progress = text(getString(R.string.payload_start_progress, payloads.size()), 13, MUTED); body.addView(progress);
        ScrollView scroll = new ScrollView(this); TextView results = code(""); results.setTextSize(10); scroll.addView(results); body.addView(scroll, new LinearLayout.LayoutParams(-1, dp(320)));
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this).setTitle(UiText.get(R.string.ui_payload_replay_85484)).setView(body).setNegativeButton(UiText.get(R.string.ui_stop_9e253), (d, which) -> runner.cancel()).setPositiveButton(UiText.get(R.string.ui_keep_in_background_eef84), null).create(); dialog.setCanceledOnTouchOutside(false); dialog.setOnCancelListener(d -> runner.cancel()); dialog.show();
        StringBuilder log = new StringBuilder();
        if(!UiWorkQueue.submit(payloadWork,() -> {
            try {
                runner.run(app().getProxy(), url, template, payloads, pause, (index, payload, exchange, error) -> {
                    String line = (index + 1) + "  " + (exchange == null ? "ERR" : exchange.status) + "  " + (exchange == null ? safe(error) : exchange.durationMillis + " ms · " + bytes(exchange.responseBody == null ? 0 : exchange.responseBody.length)) + "  " + trim(payload, 70) + "\n";
                    onMain(() -> { log.append(line); results.setText(log.toString()); progress.setText(getString(R.string.completed_progress,index+1,payloads.size())); });
                });
                onMain(() -> { progress.setText(runner.isCancelled() ? getString(R.string.replay_stopped) : getResources().getQuantityString(R.plurals.completed_requests,payloads.size(),payloads.size())); dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).setText(getString(R.string.common_close)); toast(runner.isCancelled() ? UiText.get(R.string.ui_payload_replay_stopped_88229) : UiText.get(R.string.ui_payload_replay_complete_374b5)); });
            } catch (Exception e) { onMain(() -> { progress.setText(getString(R.string.replay_failed)); results.setText(message(e)); dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).setText(getString(R.string.common_close)); }); }
            finally { runner.cancel(); }
        },()->{runner.cancel();progress.setText(R.string.workspace_busy);dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).setText(R.string.common_close);})) runner.cancel();
    }

    private void showExchange(Exchange exchange) {
        if (detailPane != null) {
            long previous = selectedExchangeId; selectedExchangeId = exchange.id; if (trafficAdapter != null) { trafficAdapter.refreshRow(previous); trafficAdapter.refreshRow(exchange.id); }
            detailPane.removeAllViews(); detailPane.addView(exchangeDetail(exchange, null), new FrameLayout.LayoutParams(-1, -1));
            detailPane.announceForAccessibility(safe(exchange.method) + " " + getString(R.string.request_number, exchange.id));
            return;
        }
        final androidx.appcompat.app.AlertDialog[] dialog = new androidx.appcompat.app.AlertDialog[1];
        View body = exchangeDetail(exchange, () -> { if (dialog[0] != null) dialog[0].dismiss(); });
        dialog[0] = new MaterialAlertDialogBuilder(this).setTitle(safe(exchange.method) + "  ·  " + getString(R.string.request_number, exchange.id)).setView(body)
                .setNegativeButton(getString(R.string.common_close), null).show();
    }

    /**
     * Request and response of one exchange with direct send actions. {@code dismiss} closes the phone dialog after an
     * action; it is null in the tablet detail pane.
     */
    private View exchangeDetail(Exchange exchange, Runnable dismiss) {
        boolean pane = dismiss == null;
        LinearLayout body = column(); body.setPadding(dp(pane ? 18 : 20), dp(pane ? 16 : 0), dp(pane ? 18 : 20), dp(pane ? 10 : 0));
        if (pane) { TextView heading = text(safe(exchange.method) + "  ·  " + getString(R.string.request_number, exchange.id), 16, TEXT); heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); body.addView(heading); }
        TextView target = text(safe(exchange.url), 12, MUTED); target.setMaxLines(3); target.setTextIsSelectable(true); addMargin(body, target, pane ? 6 : 0);
        boolean tunnel = isTunnel(exchange), httpRequest = hasHttpRequest(exchange);
        String status = tunnel && !hasError(exchange) ? UiText.get(R.string.ui_tcp_pass_through_880c8) : exchange.status == 0 ? UiText.get(R.string.ui_no_response_d2516) : exchange.status + "";
        String protocolPath=connectionLabel(exchange);if(!safe(exchange.upstreamProtocol).isEmpty()&&!safe(exchange.protocol).equals(exchange.upstreamProtocol))protocolPath+=" → "+exchange.upstreamProtocol;
        TextView meta = label(status + "  ·  " + exchange.durationMillis + " ms  ·  " + protocolPath, hasError(exchange) ? ERROR : tunnel ? MUTED : PRIMARY); addMargin(body, meta, 10);
        ChipGroup tabs = new ChipGroup(this); tabs.setSingleSelection(true); tabs.setSelectionRequired(true); Chip request = chip(UiText.get(R.string.ui_request_4aed0)), response = chip(UiText.get(R.string.ui_response_6e617)); request.setEnsureMinTouchTargetSize(true); response.setEnsureMinTouchTargetSize(true); tabs.addView(request); tabs.addView(response); request.setChecked(true); addMargin(body, tabs, 6);
        // Index 0 is the request, 1 the response. A worker may replace either with a decoded display view.
        final String[] full = {httpRequest ? rawRequest(exchange) : tunnel ? UiText.get(R.string.ui_tcp_pass_through_n_nthis_connection_was_forwarded_witho_f3825) : UiText.get(R.string.ui_no_complete_http_request_was_captured_22f2f),
                httpRequest ? rawResponse(exchange) : UiText.get(R.string.ui_no_http_response_content_was_inspected_01e0b)};
        final String[] decodedNote = {"", ""};
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(false); TextView raw = code(full[0]); raw.setTextSize(11); raw.setHorizontallyScrolling(true); scroll.addView(raw);
        int dialogHeight = Math.min(dp(330), getResources().getDisplayMetrics().heightPixels * 2 / 5);
        body.addView(scroll, pane ? new LinearLayout.LayoutParams(-1, 0, 1) : new LinearLayout.LayoutParams(-1, dialogHeight));
        TextView previewNote = text(UiText.get(R.string.ui_the_display_shows_a_shortened_preview_copy_includes_the_93da0), 11, MUTED); previewNote.setVisibility(full[0].length() > 256 * 1024 ? View.VISIBLE : View.GONE); addMargin(body, previewNote, 6);
        TextView encodingNote = text("", 11, AMBER); encodingNote.setVisibility(View.GONE); addMargin(body, encodingNote, 6);
        Runnable showSelected = () -> { int side = response.isChecked() ? 1 : 0; raw.setText(trim(full[side], 256 * 1024)); previewNote.setVisibility(full[side].length() > 256 * 1024 ? View.VISIBLE : View.GONE); encodingNote.setText(decodedNote[side]); encodingNote.setVisibility(decodedNote[side].isEmpty() ? View.GONE : View.VISIBLE); };
        request.setOnCheckedChangeListener((v, checked) -> { if (checked) showSelected.run(); });
        response.setOnCheckedChangeListener((v, checked) -> { if (checked) showSelected.run(); });
        if (httpRequest) submitWork(() -> {
            String[] views = new String[2], notes = new String[2];
            views[0] = decodedView(exchange.requestHeaders, exchange.requestBody, notes, 0); views[1] = decodedView(exchange.responseHeaders, exchange.responseBody, notes, 1);
            if (views[0] == null && views[1] == null) return;
            onMain(() -> { for (int side = 0; side < 2; side++) if (views[side] != null) { full[side] = views[side]; decodedNote[side] = notes[side]; } showSelected.run(); });
        });
        if (exchange.error != null && !exchange.error.isEmpty()) { TextView error = text(exchange.error, 11, ERROR); addMargin(body, error, 10); }
        if (exchange.truncated) addMargin(body, text(UiText.get(R.string.ui_the_capture_limit_omitted_part_of_this_exchange_copy_in_a6d97), 11, AMBER), 8);
        List<PassiveAnalyzer.Finding> findings = PassiveAnalyzer.analyze(exchange);
        if (!findings.isEmpty()) {
            MaterialButton observations = textButton(getString(R.string.observations_count, findings.size()));
            observations.setOnClickListener(v -> showFindings(findings)); addMargin(body, observations, 6);
        }
        boolean requestMayBeIncomplete = exchange.truncated && exchange.requestBody != null && exchange.requestBody.length >= 512 * 1024;
        if (requestMayBeIncomplete) addMargin(body, text(UiText.get(R.string.ui_this_captured_request_body_may_be_incomplete_replay_fro_e6e09), 11, AMBER), 6);
        ChipGroup actions = new ChipGroup(this); actions.setChipSpacingHorizontal(dp(8));
        boolean sendable = httpRequest && !requestMayBeIncomplete;
        Chip toRepeater = actionChip(getString(R.string.action_send_repeater), GlyphDrawable.Kind.SEND, sendable), toIntruder = actionChip(UiText.get(R.string.ui_send_to_intruder_59271), GlyphDrawable.Kind.INTRUDER, sendable),
                toScanner = actionChip(getString(R.string.action_send_scanner), GlyphDrawable.Kind.SCANNER, sendable), copy = actionChip(UiText.get(R.string.ui_copy_af74f), GlyphDrawable.Kind.COPY, httpRequest);
        toRepeater.setOnClickListener(v -> { try { addRepeaterTab(safe(exchange.url), rawRequest(exchange), exchange.protocol); if (dismiss != null) dismiss.run(); showPage(REPEATER); } catch (IllegalArgumentException e) { showError(getString(R.string.workflow_limit), e); } });
        toIntruder.setOnClickListener(v -> { SprigNavigation.start(this, new Intent(this, IntruderActivity.class).putExtra("seed_url", exchange.url).putExtra("exchange_id", exchange.id)); if (dismiss != null) dismiss.run(); });
        toScanner.setOnClickListener(v -> { SprigNavigation.start(this, new Intent(this, ScannerActivity.class).putExtra("seed_url", exchange.url).putExtra("exchange_id", exchange.id)); if (dismiss != null) dismiss.run(); });
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = (ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText(UiText.get(R.string.ui_captured_http_message_f6634), full[request.isChecked() ? 0 : 1]));
            toast(exchange.truncated ? UiText.get(R.string.ui_copied_captured_bytes_omitted_content_is_unavailable_e3f41) : UiText.get(R.string.ui_complete_captured_message_copied_743e9));
        });
        actions.addView(toRepeater); actions.addView(toIntruder); actions.addView(toScanner); actions.addView(copy);
        addMargin(body, actions, 8);
        return body;
    }

    private Chip actionChip(String title, GlyphDrawable.Kind kind, boolean enabled) {
        Chip chip = new Chip(this); chip.setText(title); chip.setTextSize(12); chip.setCheckable(false); chip.setEnsureMinTouchTargetSize(true);
        chip.setChipIcon(icon(kind, PRIMARY)); chip.setChipIconSize(dp(18)); chip.setChipIconVisible(true);
        chip.setChipBackgroundColor(ColorStateList.valueOf(SURFACE_HIGH)); chip.setTextColor(enabled ? PRIMARY : MUTED); chip.setChipStrokeWidth(0); chip.setChipCornerRadius(dp(12));
        chip.setEnabled(enabled); chip.setAlpha(enabled ? 1f : 0.5f); return chip;
    }

    /** Same size as the per-side capture limit, so a decoded view is never larger to show or copy than a raw capture could be. */
    private static final int DECODED_VIEW_LIMIT = 512 * 1024;
    /** Worker-side display decoding. Returns null when the wire bytes are already the readable representation. */
    private String decodedView(String head, byte[] wire, String[] notes, int side) {
        com.ccs.sprig.core.codec.ContentDecoder.Result view = com.ccs.sprig.core.codec.ContentDecoder.decodeMessage(head, wire == null ? new byte[0] : wire, DECODED_VIEW_LIMIT);
        if (view.encoding.isEmpty() || wire == null || wire.length == 0) return null;
        if (!view.decoded) { notes[side] = getString(R.string.decoded_unavailable, view.encoding, view.note); return safe(head).trim() + "\r\n\r\n" + bodyText(wire); }
        notes[side] = view.complete ? getString(R.string.decoded_body_note, view.encoding) : getString(R.string.decoded_body_partial, view.encoding, view.note);
        return safe(head).trim() + "\r\n\r\n" + bodyText(view.body);
    }

    private void showFindings(List<PassiveAnalyzer.Finding> findings) {
        LinearLayout body = column(); body.setPadding(dp(22), 0, dp(22), dp(10));
        for (PassiveAnalyzer.Finding finding : findings) { TextView severity = label(finding.severity.toUpperCase(Locale.ROOT), finding.severity.equalsIgnoreCase("Medium") ? AMBER : MUTED); addMargin(body, severity, 16); addMargin(body, text(finding.title, 15, TEXT), 7); TextView detail = text(finding.detail, 12, MUTED); detail.setLineSpacing(dp(3), 1); addMargin(body, detail, 7); }
        new MaterialAlertDialogBuilder(this).setTitle(UiText.get(R.string.ui_passive_observations_6c902)).setView(asScroll(body)).setPositiveButton(getString(R.string.common_close), null).show();
    }

    private final class TrafficAdapter extends RecyclerView.Adapter<TrafficHolder> {
        private List<Exchange> items = Collections.emptyList();
        TrafficAdapter() { setHasStableIds(true); }
        void submit(List<Exchange> next,androidx.recyclerview.widget.DiffUtil.DiffResult diff) { items = next; diff.dispatchUpdatesTo(this); }
        @Override public long getItemId(int position) { return items.get(position).id; }
        /** Redraws one row, for example to move the selection outline. */
        void refreshRow(long id) { for (int i = 0; i < items.size(); i++) if (items.get(i).id == id) { notifyItemChanged(i); return; } }
        @NonNull @Override public TrafficHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            MaterialCardView card = card(SURFACE, 17); RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2); params.bottomMargin = dp(8); card.setLayoutParams(params);
            LinearLayout body = column(); body.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout first = row(); first.setGravity(Gravity.CENTER_VERTICAL);
            TextView method = label("GET", PRIMARY); method.setTextSize(10); method.setMinWidth(dp(42)); first.addView(method);
            TextView path = text("/", 14, TEXT); path.setSingleLine(true); path.setEllipsize(android.text.TextUtils.TruncateAt.END); first.addView(path, new LinearLayout.LayoutParams(0, -2, 1));
            TextView status = text("200", 13, PRIMARY); status.setTypeface(Typeface.MONOSPACE); LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2); sp.leftMargin = dp(10); first.addView(status, sp); body.addView(first);
            LinearLayout second = row(); second.setGravity(Gravity.CENTER_VERTICAL); TextView host = text("", 11, MUTED); host.setSingleLine(true); host.setEllipsize(android.text.TextUtils.TruncateAt.END); second.addView(host, new LinearLayout.LayoutParams(0, -2, 1));
            TextView timing = text("", 10, MUTED); LinearLayout.LayoutParams timingParams = new LinearLayout.LayoutParams(-2, -2); timingParams.leftMargin = dp(10); second.addView(timing, timingParams); addMargin(body, second, 7); card.addView(body);
            return new TrafficHolder(card, method, path, status, host, timing);
        }
        @Override public void onBindViewHolder(@NonNull TrafficHolder h, int position) {
            Exchange e = items.get(position); boolean tunnel = isTunnel(e); Uri uri = Uri.parse(safe(e.url)); String path = uri.getEncodedPath(); if (path == null || path.isEmpty()) path = "/"; if (uri.getEncodedQuery() != null) path += "?" + uri.getEncodedQuery();
            h.method.setText(safe(e.method)); h.method.setTextColor(tunnel ? MUTED : PRIMARY); h.path.setText(tunnel ? UiText.get(R.string.ui_pass_through_connection_c9475) : path);
            h.status.setText(tunnel && !hasError(e) ? "TCP" : e.status == 0 ? "ERR" : e.status + ""); h.status.setTextColor(hasError(e) ? ERROR : tunnel ? MUTED : (e.status >= 300 ? AMBER : PRIMARY));
            String host = uri.getHost() == null ? safe(e.url) : uri.getHost(); if (tunnel && uri.getPort() != -1) host += ":" + uri.getPort();
            h.host.setText(getString(R.string.raw_pair,connectionLabel(e),host)); h.timing.setText(tunnel?getString(R.string.duration_ms,e.durationMillis):getString(R.string.duration_and_bytes,e.durationMillis,bytes(e.responseBody==null?0:e.responseBody.length)));
            boolean selected = detailPane != null && e.id == selectedExchangeId; MaterialCardView card = (MaterialCardView) h.itemView;
            card.setStrokeColor(PRIMARY); card.setStrokeWidth(selected ? dp(2) : 0); card.setActivated(selected);
            h.itemView.setOnClickListener(v -> showExchange(e));
        }
        @Override public int getItemCount() { return items.size(); }
    }

    private static final class TrafficHolder extends RecyclerView.ViewHolder {
        final TextView method, path, status, host, timing;
        TrafficHolder(View view, TextView method, TextView path, TextView status, TextView host, TextView timing) { super(view); this.method = method; this.path = path; this.status = status; this.host = host; this.timing = timing; }
    }
    private static final class EditorDraft { boolean initialized; int decoderMode; String url, request, decoder, protocol; }

    private void addCompactTitle(LinearLayout body, String title, String subtitle) { TextView heading = text(title, 22, TEXT); heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); ViewCompat.setAccessibilityHeading(heading, true); body.addView(heading); TextView sub = text(subtitle, 12, MUTED); sub.setLineSpacing(dp(2), 1); addMargin(body, sub, 5); }
    private void addPageTitle(LinearLayout body, String title, String subtitle) { TextView heading = text(title, 29, TEXT); heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); ViewCompat.setAccessibilityHeading(heading, true); body.addView(heading); TextView sub = text(subtitle, 13, MUTED); sub.setLineSpacing(dp(2), 1); addMargin(body, sub, 7); View gap = new View(this); body.addView(gap, new LinearLayout.LayoutParams(1, dp(24))); }
    private LinearLayout scrollColumn() { LinearLayout body = column(); body.setPadding(dp(20), dp(6), dp(20), dp(30)); return body; }
    private View asScroll(LinearLayout body) { ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setClipToPadding(false); scroll.addView(body, new ScrollView.LayoutParams(-1, -2)); return scroll; }
    private LinearLayout column() { LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL); return layout; }
    private LinearLayout row() { LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.HORIZONTAL); return layout; }
    private TextView text(String value, float size, int color) { TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color); view.setFontFeatureSettings("kern"); view.setIncludeFontPadding(false); view.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL)); return view; }
    private TextView label(String value, int color) { TextView view = text(value, 10, color); view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); view.setLetterSpacing(0.08f); return view; }
    private TextView code(String value) { TextView view = text(trim(value, 256 * 1024), 12, TEXT); view.setTypeface(Typeface.MONOSPACE); view.setTextIsSelectable(true); view.setSaveEnabled(false); view.setPadding(dp(14), dp(14), dp(14), dp(14)); view.setLineSpacing(dp(3), 1); return view; }
    private MaterialCardView card(int color, int radius) { MaterialCardView card = new MaterialCardView(this); card.setCardBackgroundColor(color); card.setRadius(dp(radius)); card.setCardElevation(0); card.setStrokeWidth(0); card.setUseCompatPadding(false); return card; }
    private GradientDrawable round(int color, int radius) { GradientDrawable drawable = new GradientDrawable(); drawable.setColor(color); drawable.setCornerRadius(dp(radius)); return drawable; }
    private GlyphDrawable icon(GlyphDrawable.Kind kind, int color) { return new GlyphDrawable(kind, color, dp(23)); }
    private MaterialButton button(String title, GlyphDrawable.Kind kind, boolean primary) {
        MaterialButton button = new MaterialButton(this); button.setText(title); button.setTextSize(13); button.setAllCaps(false); button.setCornerRadius(dp(15)); button.setMinHeight(dp(48)); button.setMinimumHeight(dp(48)); button.setInsetTop(0); button.setInsetBottom(0); button.setPadding(dp(16), dp(10), dp(16), dp(10));
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? PRIMARY : SURFACE_HIGH)); button.setTextColor(primary ? PRIMARY_DARK : PRIMARY); button.setIconTint(ColorStateList.valueOf(primary ? PRIMARY_DARK : PRIMARY)); button.setElevation(0);
        if (kind != null) { button.setIcon(icon(kind, primary ? PRIMARY_DARK : PRIMARY)); button.setIconSize(dp(18)); button.setIconPadding(dp(9)); button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START); }
        return button;
    }
    private MaterialButton textButton(String title) { MaterialButton button = button(title, null, false); button.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT)); button.setMinHeight(dp(44)); button.setMinimumHeight(dp(44)); button.setPadding(dp(6), dp(5), dp(6), dp(5)); return button; }
    private MaterialButton iconButton(GlyphDrawable.Kind kind, String description) { MaterialButton button = textButton(""); button.setContentDescription(description); button.setIcon(icon(kind, MUTED)); button.setIconTint(ColorStateList.valueOf(MUTED)); button.setIconSize(dp(20)); button.setIconPadding(0); button.setPadding(dp(10), dp(10), dp(10), dp(10)); button.setMinWidth(0); button.setMinimumWidth(0); button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START); return button; }
    private Chip chip(String title) { Chip chip = new Chip(this); chip.setText(title); chip.setTextSize(11); chip.setCheckable(true); chip.setCheckedIconVisible(false); chip.setChipBackgroundColor(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{PRIMARY_DARK, SURFACE})); chip.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{PRIMARY, MUTED})); chip.setChipStrokeWidth(0); chip.setEnsureMinTouchTargetSize(false); chip.setChipMinHeight(dp(30)); chip.setChipCornerRadius(dp(10)); chip.setId(View.generateViewId()); return chip; }
    private TextInputLayout field(String hint, boolean mono, int lines) {
        TextInputLayout wrap = new TextInputLayout(this); wrap.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE); wrap.setBoxCornerRadii(dp(13), dp(13), dp(13), dp(13)); wrap.setBoxStrokeColor(OUTLINE); wrap.setBoxBackgroundColor(SURFACE); wrap.setDefaultHintTextColor(ColorStateList.valueOf(MUTED)); wrap.setHintTextColor(ColorStateList.valueOf(PRIMARY)); wrap.setHint(hint); wrap.setBoxStrokeWidth(dp(1)); wrap.setBoxStrokeWidthFocused(dp(1));
        TextInputEditText edit = new TextInputEditText(wrap.getContext()); edit.setTextColor(TEXT); edit.setHintTextColor(MUTED); edit.setTextSize(mono ? 12 : 14); edit.setMinLines(lines); edit.setMaxLines(lines == 1 ? 1 : Math.max(lines, 20)); edit.setGravity(Gravity.TOP | Gravity.START); edit.setPadding(dp(14), dp(14), dp(14), dp(14)); edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(EDIT_LIMIT)});
        edit.setSaveEnabled(false);
        edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT | (lines == 1 ? 0 : android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (mono) edit.setTypeface(Typeface.MONOSPACE);
        wrap.addView(edit, new LinearLayout.LayoutParams(-1, -2)); return wrap;
    }
    private EditText rawEditor(String value, int lines) { EditText edit = new EditText(this); edit.setSaveEnabled(false); edit.setTextColor(TEXT); edit.setBackground(round(SURFACE_HIGH, 14)); edit.setTextSize(11); edit.setTypeface(Typeface.MONOSPACE); edit.setMinLines(lines); edit.setMaxLines(lines); edit.setGravity(Gravity.TOP); edit.setPadding(dp(12), dp(12), dp(12), dp(12)); edit.setHorizontallyScrolling(true); edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(EDIT_LIMIT)}); edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS); edit.setTypeface(Typeface.MONOSPACE); edit.setText(value); return edit; }
    private View empty(GlyphDrawable.Kind kind, String title, String subtitle, View... actions) { LinearLayout panel = column(); panel.setGravity(Gravity.CENTER); panel.setPadding(dp(12), dp(20), dp(12), dp(20)); TextView mark = text("", 24, PRIMARY); mark.setGravity(Gravity.CENTER); mark.setPadding(dp(17), dp(17), dp(17), dp(17)); mark.setCompoundDrawablesWithIntrinsicBounds(icon(kind, PRIMARY), null, null, null); mark.setBackground(round(SURFACE_HIGH, 22)); mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); panel.addView(mark, new LinearLayout.LayoutParams(dp(59), dp(59))); TextView headline = text(title, 16, TEXT); headline.setGravity(Gravity.CENTER); addMargin(panel, headline, 16); TextView description = text(subtitle, 12, MUTED); description.setGravity(Gravity.CENTER); description.setLineSpacing(dp(5), 1); addMargin(panel, description, 9); for (int i = 0; i < actions.length; i++) panel.addView(actions[i], spaced(-2, -2, i == 0 ? 16 : 8)); return panel; }
    private void addMargin(LinearLayout parent, View child, int top) { parent.addView(child, spaced(-1, -2, top)); }
    private LinearLayout.LayoutParams spaced(int width, int height, int top) { LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height); params.topMargin = dp(top); return params; }
    private ColorStateList navColors() { return new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{PRIMARY, MUTED}); }
    private int dp(float value) { return (int)(value * getResources().getDisplayMetrics().density + 0.5f); }
    private interface TextChange { void changed(String value); }
    private void watch(EditText edit, TextChange callback) { edit.addTextChangedListener(new TextWatcher() { @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {} @Override public void onTextChanged(CharSequence s, int start, int before, int count) { callback.changed(s.toString()); } @Override public void afterTextChanged(Editable s) {} }); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private void copy(String title, String value) { ClipboardManager clipboard = (ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE); clipboard.setPrimaryClip(ClipData.newPlainText(title, value)); toast(UiText.get(R.string.ui_copied_to_clipboard_0e738)); }
    private void onMain(Runnable action) { main.post(() -> { if (!isDestroyed()) action.run(); }); }
    private void showError(String title, Exception error) { new MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message(error)).setPositiveButton(getString(R.string.common_close), null).show(); }
    private static String safe(String value) { return value == null ? "" : value; }
    private static boolean hasError(Exchange e) { return e.status >= 400 || (e.error != null && !e.error.isEmpty()); }
    private static boolean isTunnel(Exchange e) { return "TUNNEL".equals(e.method) || "TCP".equals(e.protocol); }
    private static boolean hasHttpRequest(Exchange e) { return !isTunnel(e) && !"ERROR".equals(e.method) && (safe(e.url).startsWith("http://") || safe(e.url).startsWith("https://")) && safe(e.requestHeaders).startsWith(safe(e.method) + " "); }
    private static String connectionLabel(Exchange e) { if(isTunnel(e))return e.tls||safe(e.url).startsWith("tls://")?"TLS":"TCP";String protocol=safe(e.protocol);return protocol.startsWith("HTTP/")?protocol+(e.tls?" · TLS":""):protocol; }
    private static String message(Throwable error) { return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(); }
    private static String trim(String value, int limit) { if (value == null) return ""; return value.length() <= limit ? value : value.substring(0, limit) + UiText.get(R.string.ui_n_preview_truncated_c57fc); }
    private static String bytes(long value) { if (value < 1024) return value + " B"; if (value < 1024 * 1024) return String.format(Locale.US, "%.1f KB", value / 1024.0); if (value < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", value / (1024.0 * 1024)); return String.format(Locale.US, "%.1f GB", value / (1024.0 * 1024 * 1024)); }
    private static byte[] canonicalRaw(String raw) { int split = raw.indexOf("\r\n\r\n"), separator = 4; if (split < 0) { split = raw.indexOf("\n\n"); separator = 2; } String headers = split < 0 ? raw : raw.substring(0, split), body = split < 0 ? "" : raw.substring(split + separator); return (headers.replace("\r\n", "\n").replace("\n", "\r\n") + "\r\n\r\n" + body).getBytes(StandardCharsets.ISO_8859_1); }
    private static String rawRequest(Exchange e) { String headers = safe(e.requestHeaders).trim(); if (!headers.startsWith(safe(e.method) + " ")) { Uri uri = Uri.parse(safe(e.url)); String path = uri.getEncodedPath(); if (path == null || path.isEmpty()) path = "/"; if (uri.getEncodedQuery() != null) path += "?" + uri.getEncodedQuery(); headers = safe(e.method) + " " + path + " HTTP/1.1\r\n" + headers; } return headers + "\r\n\r\n" + bodyText(e.requestBody); }
    private static String rawResponse(Exchange e) { String headers = safe(e.responseHeaders).trim(); if (!headers.startsWith("HTTP/")) headers = (e.status == 0 ? "" : "HTTP/1.1 " + e.status + "\r\n") + headers; return headers + "\r\n\r\n" + bodyText(e.responseBody); }
    private static String bodyText(byte[] body) { if (body == null || body.length == 0) return ""; return new String(body, StandardCharsets.ISO_8859_1); }
    private static String toHex(byte[] bytes) { char[] hex = "0123456789abcdef".toCharArray(), out = new char[bytes.length * 2]; for (int i = 0; i < bytes.length; i++) { out[i * 2] = hex[(bytes[i] & 0xff) >>> 4]; out[i * 2 + 1] = hex[bytes[i] & 15]; } return new String(out); }
    private static byte[] fromHex(String input) { String value = input.replaceAll("\\s", ""); if ((value.length() & 1) != 0) throw new IllegalArgumentException(UiText.get(R.string.ui_hex_input_must_have_an_even_number_of_characters_f751d)); byte[] out = new byte[value.length() / 2]; for (int i = 0; i < out.length; i++) { int high = Character.digit(value.charAt(i * 2), 16), low = Character.digit(value.charAt(i * 2 + 1), 16); if (high < 0 || low < 0) throw new IllegalArgumentException(UiText.get(R.string.ui_invalid_hexadecimal_character_af330)); out[i] = (byte)((high << 4) | low); } return out; }
}
