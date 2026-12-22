package com.ccs.sprig.ui;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Opt-in DOM instrumentation for the inspection browser. A script injected at document start reports when a
 * marker string (the canary) reaches a dangerous DOM sink, where the canary is present in page sources, and
 * which web messages the page receives or listens for.
 *
 * <p>Reports come from the page itself, so they are untrusted data: bounded in size and count, never executed,
 * and a page can forge or suppress them. A report is a lead for manual testing, not a confirmed vulnerability.
 * Findings stay in process memory and are never sent anywhere.</p>
 */
final class DomMonitor {
    static final int MAX_FINDINGS = 200, MAX_MESSAGE = 6000, MAX_FIELD = 1200;
    static final String BRIDGE = "sprigDomMonitor";

    static final class Finding {
        final String kind, sink, value, url, stack;
        Finding(String kind, String sink, String value, String url, String stack) { this.kind = kind; this.sink = sink; this.value = value; this.url = url; this.stack = stack; }
        String text() { return kind + ": " + sink + "\n" + url + "\n\n" + value + (stack.isEmpty() ? "" : "\n\n" + stack); }
    }

    private static final List<Finding> FINDINGS = new ArrayList<>();
    private static final Set<String> SEEN = new HashSet<>();
    private static String canary;
    static volatile boolean enabled;

    private DomMonitor() { }

    /** Random per process, letters and digits only so that it survives URL, HTML and JavaScript contexts unchanged. */
    static synchronized String canary() {
        if (canary == null) {
            String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
            SecureRandom random = new SecureRandom();
            StringBuilder value = new StringBuilder("sprig");
            for (int i = 0; i < 7; i++) value.append(alphabet.charAt(random.nextInt(alphabet.length())));
            canary = value.toString();
        }
        return canary;
    }

    static String script() { return SCRIPT.replace("__CANARY__", canary()).replace("__BRIDGE__", BRIDGE); }

    /** Adds the canary as a query parameter and as the fragment, keeping the rest of the URL. */
    static String withCanary(String url) {
        String base = url, fragment = "";
        int hash = base.indexOf('#');
        if (hash >= 0) { fragment = base.substring(hash + 1); base = base.substring(0, hash); }
        if (!base.contains(canary())) base += (base.indexOf('?') >= 0 ? "&" : "?") + "sprigcanary=" + canary();
        return base + "#" + (fragment.contains(canary()) ? fragment : fragment + canary());
    }

    /** @return true when the report was well formed, new and stored */
    static boolean accept(String message) {
        if (message == null || message.length() > MAX_MESSAGE) return false;
        try {
            JSONObject json = new JSONObject(message);
            String kind = clip(json.optString("k"), 16), sink = clip(json.optString("s"), 160), value = clip(json.optString("v"), MAX_FIELD);
            if (!(kind.equals("sink") || kind.equals("source") || kind.equals("message") || kind.equals("listener") || kind.equals("dom")) || sink.isEmpty()) return false;
            Finding finding = new Finding(kind, sink, value, clip(json.optString("u"), 600), clip(json.optString("t"), MAX_FIELD));
            synchronized (FINDINGS) {
                if (FINDINGS.size() >= MAX_FINDINGS || !SEEN.add(kind + "\n" + sink + "\n" + value + "\n" + finding.url)) return false;
                FINDINGS.add(finding);
            }
            return true;
        } catch (JSONException malformed) { return false; }
    }

    static List<Finding> snapshot() { synchronized (FINDINGS) { return new ArrayList<>(FINDINGS); } }
    static int count() { synchronized (FINDINGS) { return FINDINGS.size(); } }
    static void clear() { synchronized (FINDINGS) { FINDINGS.clear(); SEEN.clear(); } }

    private static String clip(String text, int limit) { return text == null ? "" : text.length() > limit ? text.substring(0, limit) : text; }

    /**
     * Wraps property setters and functions without changing their results. eval and the Function constructor are
     * deliberately not wrapped (a wrapper would turn direct eval into indirect eval and break pages), and
     * location assignments cannot be wrapped because Location properties are unforgeable.
     */
    private static final String SCRIPT = """
            (function () {
              'use strict';
              if (window.__sprigDomMonitor) return;
              try { Object.defineProperty(window, '__sprigDomMonitor', { value: true }); } catch (e) { return; }
              var C = '__CANARY__', bridge = window['__BRIDGE__'], sent = 0, LIMIT = 150;
              if (!bridge || typeof bridge.postMessage !== 'function') return;
              function text(v) { try { return typeof v === 'string' ? v : (v === null || v === undefined) ? '' : String(v); } catch (e) { return ''; } }
              function has(v) { return text(v).indexOf(C) >= 0; }
              function report(kind, sink, value) {
                if (sent >= LIMIT) return;
                sent++;
                try {
                  var v = text(value), i = v.indexOf(C);
                  var snippet = i < 0 ? v.slice(0, 400) : v.slice(Math.max(0, i - 160), i + C.length + 160);
                  var stack = '';
                  if (kind === 'sink') { try { stack = String(new Error().stack || '').split('\\n').slice(3, 8).join('\\n'); } catch (e) {} }
                  bridge.postMessage(JSON.stringify({ k: kind, s: String(sink).slice(0, 150), v: snippet, u: String(location.href).slice(0, 500), t: stack.slice(0, 1000) }));
                } catch (e) {}
              }
              function setter(proto, prop, name) {
                try {
                  var d = Object.getOwnPropertyDescriptor(proto, prop);
                  if (!d || !d.set || !d.configurable) return;
                  Object.defineProperty(proto, prop, { configurable: true, enumerable: d.enumerable, get: d.get,
                    set: function (v) { if (has(v)) report('sink', name, v); return d.set.call(this, v); } });
                } catch (e) {}
              }
              function method(owner, prop, name, pick) {
                try {
                  var f = owner[prop];
                  if (typeof f !== 'function') return;
                  owner[prop] = function () {
                    try { var v = pick ? pick(arguments) : arguments[0]; if (has(v)) report('sink', name, v); } catch (e) {}
                    return f.apply(this, arguments);
                  };
                } catch (e) {}
              }
              function joined(args) { return Array.prototype.join.call(args, ''); }
              setter(Element.prototype, 'innerHTML', 'element.innerHTML');
              setter(Element.prototype, 'outerHTML', 'element.outerHTML');
              setter(HTMLScriptElement.prototype, 'src', 'script.src');
              setter(HTMLScriptElement.prototype, 'text', 'script.text');
              setter(HTMLIFrameElement.prototype, 'src', 'iframe.src');
              setter(HTMLIFrameElement.prototype, 'srcdoc', 'iframe.srcdoc');
              setter(HTMLAnchorElement.prototype, 'href', 'a.href');
              setter(HTMLFormElement.prototype, 'action', 'form.action');
              setter(HTMLImageElement.prototype, 'src', 'img.src');
              setter(Document.prototype, 'cookie', 'document.cookie');
              setter(Document.prototype, 'domain', 'document.domain');
              method(Element.prototype, 'insertAdjacentHTML', 'element.insertAdjacentHTML', function (a) { return a[1]; });
              method(Element.prototype, 'setAttribute', 'element.setAttribute', function (a) { return /^(on|href$|src$|srcdoc$|action$|formaction$|data$)/i.test(text(a[0])) ? a[1] : ''; });
              method(Document.prototype, 'write', 'document.write', joined);
              method(Document.prototype, 'writeln', 'document.writeln', joined);
              method(window, 'setTimeout', 'setTimeout(string)', function (a) { return typeof a[0] === 'string' ? a[0] : ''; });
              method(window, 'setInterval', 'setInterval(string)', function (a) { return typeof a[0] === 'string' ? a[0] : ''; });
              method(window, 'open', 'window.open');
              method(Range.prototype, 'createContextualFragment', 'range.createContextualFragment');
              if (window.DOMParser) method(DOMParser.prototype, 'parseFromString', 'DOMParser.parseFromString');
              try {
                var listen = EventTarget.prototype.addEventListener;
                EventTarget.prototype.addEventListener = function (type, handler) {
                  try { if (type === 'message' && (this === window || this === undefined || this === null) && handler) report('listener', 'window message listener', text(handler)); } catch (e) {}
                  return listen.apply(this, arguments);
                };
                listen.call(window, 'message', function (event) {
                  var data = '';
                  try { data = typeof event.data === 'string' ? event.data : JSON.stringify(event.data); } catch (e) { data = text(event.data); }
                  report('message', 'web message from ' + event.origin, data);
                }, true);
              } catch (e) {}
              var jq = 0;
              function jquery() {
                var $ = window.jQuery;
                if (!$ || !$.fn || $.fn.__sprigDomMonitor) return !!$;
                try {
                  $.fn.__sprigDomMonitor = true;
                  ['html', 'append', 'prepend', 'after', 'before', 'replaceWith', 'wrap'].forEach(function (name) { method($.fn, name, 'jQuery.' + name + '()'); });
                  method($.fn, 'attr', 'jQuery.attr()', function (a) { return /^(on|href$|src$|action$)/i.test(text(a[0])) ? a[1] : ''; });
                  method($, 'parseHTML', 'jQuery.parseHTML()');
                  var init = $.fn.init;
                  var wrapped = function (selector, context, root) { if (typeof selector === 'string' && has(selector)) report('sink', 'jQuery() selector', selector); return new init(selector, context, root); };
                  wrapped.prototype = init.prototype;
                  $.fn.init = wrapped;
                } catch (e) {}
                return true;
              }
              var poll = setInterval(function () { if (jquery() || ++jq > 40) clearInterval(poll); }, 250);
              function sources() {
                try {
                  if (has(location.search)) report('source', 'location.search', location.search);
                  if (has(location.hash)) report('source', 'location.hash', location.hash);
                  if (has(location.pathname)) report('source', 'location.pathname', location.pathname);
                  if (has(document.referrer)) report('source', 'document.referrer', document.referrer);
                  if (has(window.name)) report('source', 'window.name', window.name);
                  if (has(document.cookie)) report('source', 'document.cookie', document.cookie);
                } catch (e) {}
                try {
                  var html = document.documentElement ? document.documentElement.outerHTML : '', at = html.indexOf(C), n = 0;
                  while (at >= 0 && n < 5) { report('dom', 'canary in rendered DOM #' + (++n), html.slice(Math.max(0, at - 160), at + C.length + 160)); at = html.indexOf(C, at + C.length); }
                } catch (e) {}
              }
              try { if (document.readyState === 'complete') sources(); else window.addEventListener('load', sources); } catch (e) {}
            })();
            """;
}
