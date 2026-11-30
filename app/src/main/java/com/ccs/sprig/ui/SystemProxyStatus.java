package com.ccs.sprig.ui;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.ProxyInfo;
import android.net.Uri;
import com.ccs.sprig.R;
import java.util.Locale;

/** Read-only effective Android HTTP proxy, without DNS, probing or PAC evaluation. */
final class SystemProxyStatus {
    enum Kind { NONE, DIRECT, LOOPBACK, PAC, UNAVAILABLE }
    final Kind kind;
    // PAC URLs, exclusion lists and invalid hosts can contain secrets; never retain them.
    private final String host;
    private final int port;

    private SystemProxyStatus(Kind kind, String host, int port) {
        this.kind = kind; this.host = host; this.port = port;
    }

    static SystemProxyStatus read(Context context) {
        try {
            ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
            return connectivity == null ? unavailable() : from(connectivity.getDefaultProxy());
        } catch (RuntimeException inaccessible) { return unavailable(); }
    }

    static SystemProxyStatus from(ProxyInfo proxy) {
        if (proxy == null) return new SystemProxyStatus(Kind.NONE, "", -1);
        Uri pac = proxy.getPacFileUrl();
        if (pac != null && !Uri.EMPTY.equals(pac)) return new SystemProxyStatus(Kind.PAC, "", -1);
        String host = safeHost(proxy.getHost());
        return new SystemProxyStatus(isLoopback(host) ? Kind.LOOPBACK : Kind.DIRECT, host, proxy.getPort());
    }

    private static SystemProxyStatus unavailable() { return new SystemProxyStatus(Kind.UNAVAILABLE, "", -1); }

    String summary(Context context) {
        switch (kind) {
            case NONE: return context.getString(R.string.proxy_none);
            case PAC: return context.getString(R.string.proxy_pac);
            case UNAVAILABLE: return context.getString(R.string.proxy_unavailable);
            default:
                String endpoint = host.isEmpty() ? context.getString(R.string.proxy_host_hidden)
                        : (host.indexOf(':') >= 0 && !host.startsWith("[") ? "[" + host + "]" : host);
                return context.getString(kind == Kind.LOOPBACK ? R.string.proxy_loopback : R.string.proxy_direct, endpoint, port);
        }
    }

    int explanationResource() {
        switch (kind) {
            case LOOPBACK: return R.string.proxy_loopback_hint;
            case DIRECT: return R.string.proxy_direct_hint;
            case PAC: return R.string.proxy_pac_hint;
            default: return R.string.proxy_local_vpn_hint;
        }
    }

    private static String safeHost(String host) {
        if (host == null || host.isEmpty() || host.length() > 253) return "";
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (!(c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9'
                    || c == '.' || c == '-' || c == ':' || c == '[' || c == ']')) return "";
        }
        return host;
    }

    private static boolean isLoopback(String host) {
        String value = host.toLowerCase(Locale.ROOT);
        if (value.endsWith(".")) value = value.substring(0, value.length() - 1);
        if (value.equals("localhost") || value.endsWith(".localhost") || value.equals("::1")
                || value.equals("[::1]") || value.equals("0:0:0:0:0:0:0:1")
                || value.equals("[0:0:0:0:0:0:0:1]")) return true;
        if (!value.startsWith("127.")) return false;
        int octets = 0, number = -1;
        for (int i = 0; i <= value.length(); i++) {
            char c = i == value.length() ? '.' : value.charAt(i);
            if (c == '.') {
                if (number < 0 || number > 255) return false;
                octets++; number = -1;
            } else if (c >= '0' && c <= '9') {
                number = (number < 0 ? 0 : number) * 10 + c - '0';
                if (number > 255) return false;
            } else return false;
        }
        return octets == 4;
    }
}
