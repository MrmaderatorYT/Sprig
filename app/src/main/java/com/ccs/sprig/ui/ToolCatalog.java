package com.ccs.sprig.ui;

import android.app.Activity;
import androidx.annotation.StringRes;
import com.ccs.sprig.R;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Beginner-facing description of every tool: what it does, when to use it and whether it contacts the target.
 * The Tools page, the Proxy sub-pages and the help button of tool screens read from this one list.
 */
final class ToolCatalog {
    enum Group {
        ATTACK(R.string.tools_group_attack, R.string.tools_group_attack_detail),
        CAPTURE(R.string.tools_group_capture, R.string.tools_group_capture_detail),
        ANALYZE(R.string.tools_group_analyze, R.string.tools_group_analyze_detail),
        DISCOVER(R.string.tools_group_discover, R.string.tools_group_discover_detail),
        AUTOMATE(R.string.tools_group_automate, R.string.tools_group_automate_detail),
        REPORT(R.string.tools_group_report, R.string.tools_group_report_detail);
        @StringRes final int title, detail;
        Group(int title, int detail) { this.title = title; this.detail = detail; }
    }

    /** How a tool touches the network. ACTIVE tools send requests and need explicit permission to test the target. */
    enum Kind {
        PASSIVE(R.string.tools_kind_passive), ACTIVE(R.string.tools_kind_active), LOCAL(R.string.tools_kind_local);
        @StringRes final int label;
        Kind(int label) { this.label = label; }
    }

    static final class Tool {
        final Group group; final Kind kind;
        @StringRes final int title, what, when, open;
        /** Null for tools built into the Tools page itself (Decoder, payload runner). */
        final Class<? extends Activity> screen;
        Tool(Group group, Kind kind, int title, int what, int when, int open, Class<? extends Activity> screen) {
            this.group = group; this.kind = kind; this.title = title; this.what = what; this.when = when; this.open = open; this.screen = screen;
        }
    }

    static final Tool INTRUDER = new Tool(Group.ATTACK, Kind.ACTIVE, R.string.nav_intruder, R.string.ui_run_position_based_payload_attacks_with_controlled_conc_16c7a, R.string.tools_when_intruder, R.string.ui_open_intruder_79218, IntruderActivity.class);
    static final Tool SCANNER = new Tool(Group.ATTACK, Kind.ACTIVE, R.string.nav_scanner, R.string.ui_crawl_a_scoped_target_run_bounded_active_checks_and_rev_281f3, R.string.tools_when_scanner, R.string.ui_open_scanner_3ce9a, ScannerActivity.class);
    static final Tool COLLABORATOR = new Tool(Group.ATTACK, Kind.ACTIVE, R.string.tools_collaborator_title, R.string.ui_generate_private_callback_addresses_and_collect_dns_htt_55902, R.string.tools_when_collaborator, R.string.ui_open_collaborator_5fbbd, CollaboratorActivity.class);
    static final Tool BROWSER = new Tool(Group.CAPTURE, Kind.ACTIVE, R.string.tools_browser_title, R.string.tools_browser_detail, R.string.tools_when_browser, R.string.tools_browser_open, BrowserActivity.class);
    static final Tool WEBSOCKETS = new Tool(Group.CAPTURE, Kind.ACTIVE, R.string.ws_title, R.string.ui_inspect_live_ws_wss_messages_edit_held_traffic_and_repl_78b22, R.string.tools_when_websockets, R.string.ui_open_websocket_24620, WebSocketActivity.class);
    static final Tool RULES = new Tool(Group.CAPTURE, Kind.LOCAL, R.string.tools_rules_title, R.string.tools_rules_detail, R.string.tools_when_rules, R.string.tools_rules_open, MatchReplaceActivity.class);
    static final Tool SITE_MAP = new Tool(Group.CAPTURE, Kind.PASSIVE, R.string.tools_sitemap_title, R.string.tools_sitemap_detail, R.string.tools_when_sitemap, R.string.tools_sitemap_open, SiteMapActivity.class);
    static final Tool DECODER = new Tool(Group.ANALYZE, Kind.LOCAL, R.string.ui_decoder_7be2f, R.string.ui_transform_text_without_leaving_your_workspace_e681a, R.string.tools_when_decoder, 0, null);
    static final Tool COMPARER = new Tool(Group.ANALYZE, Kind.LOCAL, R.string.comparer_title, R.string.tools_comparer_detail, R.string.tools_when_comparer, R.string.tools_comparer_open, ComparerActivity.class);
    static final Tool SEQUENCER = new Tool(Group.ANALYZE, Kind.ACTIVE, R.string.sequencer_title, R.string.tools_sequencer_detail, R.string.tools_when_sequencer, R.string.tools_sequencer_open, SequencerActivity.class);
    static final Tool JWT = new Tool(Group.ANALYZE, Kind.LOCAL, R.string.jwt_title, R.string.tools_jwt_detail, R.string.tools_when_jwt, R.string.tools_jwt_open, JwtActivity.class);
    static final Tool DISCOVERY = new Tool(Group.DISCOVER, Kind.ACTIVE, R.string.discovery_title, R.string.tools_discovery_detail, R.string.tools_when_discovery, R.string.tools_discovery_open, DiscoveryActivity.class);
    static final Tool PARAM_MINER = new Tool(Group.DISCOVER, Kind.ACTIVE, R.string.miner_title, R.string.tools_miner_detail, R.string.tools_when_miner, R.string.tools_miner_open, ParamMinerActivity.class);
    static final Tool SMUGGLING = new Tool(Group.DISCOVER, Kind.ACTIVE, R.string.smuggle_title, R.string.tools_smuggle_detail, R.string.tools_when_smuggle, R.string.tools_smuggle_open, SmugglingActivity.class);
    static final Tool SESSION = new Tool(Group.AUTOMATE, Kind.LOCAL, R.string.session_title, R.string.tools_session_detail, R.string.tools_when_session, R.string.tools_session_open, SessionRulesActivity.class);
    static final Tool CUSTOM_CHECKS = new Tool(Group.AUTOMATE, Kind.LOCAL, R.string.custom_title, R.string.tools_custom_detail, R.string.tools_when_custom, R.string.tools_custom_open, CustomChecksActivity.class);
    static final Tool PAYLOAD_RUNNER = new Tool(Group.AUTOMATE, Kind.ACTIVE, R.string.ui_payload_runner_9d3c3, R.string.ui_replay_a_request_with_your_own_payload_list_one_marker_d0e67, R.string.tools_when_payload_runner, R.string.ui_configure_payload_replay_3217a, null);
    static final Tool POC = new Tool(Group.REPORT, Kind.LOCAL, R.string.poc_title, R.string.tools_poc_detail, R.string.tools_when_poc, R.string.tools_poc_open, PocActivity.class);

    static final List<Tool> ALL = Collections.unmodifiableList(Arrays.asList(
            INTRUDER, SCANNER, COLLABORATOR, BROWSER, WEBSOCKETS, RULES, SITE_MAP, DECODER, COMPARER, SEQUENCER, JWT,
            DISCOVERY, PARAM_MINER, SMUGGLING, SESSION, CUSTOM_CHECKS, PAYLOAD_RUNNER, POC));

    private ToolCatalog() { }

    static List<Tool> group(Group group) {
        List<Tool> result = new ArrayList<>();
        for (Tool tool : ALL) if (tool.group == group) result.add(tool);
        return result;
    }

    static Tool forScreen(Class<?> screen) {
        for (Tool tool : ALL) if (tool.screen == screen) return tool;
        return null;
    }
}
