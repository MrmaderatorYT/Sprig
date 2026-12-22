package com.ccs.sprig.core.smuggle;

import com.ccs.sprig.core.model.Exchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Timing check for HTTP/1.1 request smuggling: a request that one length interpretation considers
 * complete and the other considers unfinished makes a vulnerable pair of servers wait.
 *
 * <p>This is an active check and runs only from an explicit action. It reports an indicator, not a
 * confirmed vulnerability: slow endpoints and strict front ends produce the same delay. The CL.TE
 * request runs first because the TE.CL request would leave a stray byte on a CL.TE back end; when
 * CL.TE delays, TE.CL is not sent.</p>
 */
public final class SmuggleProbe {
    public static final int PROBE_TIMEOUT_MILLIS = 10_000, MAX_BASELINE_MILLIS = 4_000;

    /** Sends raw bytes over HTTP/1.1 and returns the first response, with {@code error} set when none arrived in time. */
    @FunctionalInterface public interface Transport { Exchange send(String url, byte[] raw, int timeoutMillis) throws IOException; }

    public enum Verdict { NO_INDICATOR, CL_TE_DELAY, TE_CL_DELAY, INCONCLUSIVE }

    public static final class Result {
        public final Verdict verdict;
        public final long baselineMillis, clTeMillis, teClMillis;
        public final int baselineStatus, requests;
        public final String detail;
        Result(Verdict verdict, long baselineMillis, long clTeMillis, long teClMillis, int baselineStatus, int requests, String detail) {
            this.verdict = verdict; this.baselineMillis = baselineMillis; this.clTeMillis = clTeMillis; this.teClMillis = teClMillis;
            this.baselineStatus = baselineStatus; this.requests = requests; this.detail = detail;
        }
    }

    private SmuggleProbe() { }

    public static byte[] baseline(String host, String path) {
        return ascii("POST " + path + " HTTP/1.1\r\nHost: " + host + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 3\r\nConnection: close\r\n\r\nx=1");
    }

    /** Complete by Content-Length (4 bytes); by chunked rules another chunk is still expected. */
    public static byte[] clTe(String host, String path, String teHeader) {
        return ascii("POST " + path + " HTTP/1.1\r\nHost: " + host + "\r\nContent-Type: application/x-www-form-urlencoded\r\n" + Smuggling.crlf(teHeader)
                + "\r\nContent-Length: 4\r\nConnection: close\r\n\r\n1\r\nZ\r\nQ");
    }

    /** Complete by chunked rules (terminating chunk); by Content-Length one more byte is still expected. */
    public static byte[] teCl(String host, String path, String teHeader) {
        return ascii("POST " + path + " HTTP/1.1\r\nHost: " + host + "\r\nContent-Type: application/x-www-form-urlencoded\r\n" + Smuggling.crlf(teHeader)
                + "\r\nContent-Length: 6\r\nConnection: close\r\n\r\n0\r\n\r\nX");
    }

    /** At most six requests: two baselines, then each probe once and once more to repeat a delay. */
    public static Result run(Transport transport, String url, String host, String path, String teHeader) throws IOException {
        String te = teHeader == null || teHeader.trim().isEmpty() ? Smuggling.TE_VARIANTS.get(0) : teHeader;
        int requests = 0;
        long baseline = 0; int status = 0;
        for (int i = 0; i < 2; i++) {
            Exchange exchange = transport.send(url, baseline(host, path), PROBE_TIMEOUT_MILLIS); requests++;
            if (!exchange.error.isEmpty()) return new Result(Verdict.INCONCLUSIVE, exchange.durationMillis, 0, 0, 0, requests, "The plain request got no response: " + exchange.error);
            baseline = Math.max(baseline, exchange.durationMillis); status = exchange.status;
        }
        if (baseline > MAX_BASELINE_MILLIS) return new Result(Verdict.INCONCLUSIVE, baseline, 0, 0, status, requests, "The endpoint is too slow for a timing check");
        long clTe = 0, teCl = 0;
        Exchange first = transport.send(url, clTe(host, path, te), PROBE_TIMEOUT_MILLIS); requests++;
        clTe = first.durationMillis;
        if (delayed(first)) {
            Exchange again = transport.send(url, clTe(host, path, te), PROBE_TIMEOUT_MILLIS); requests++;
            clTe = Math.min(clTe, again.durationMillis);
            if (delayed(again)) return new Result(Verdict.CL_TE_DELAY, baseline, clTe, 0, status, requests, "The Content-Length-complete request waited twice; the TE.CL request was not sent");
            return new Result(Verdict.INCONCLUSIVE, baseline, clTe, 0, status, requests, "The CL.TE delay did not repeat");
        }
        Exchange second = transport.send(url, teCl(host, path, te), PROBE_TIMEOUT_MILLIS); requests++;
        teCl = second.durationMillis;
        if (delayed(second)) {
            Exchange again = transport.send(url, teCl(host, path, te), PROBE_TIMEOUT_MILLIS); requests++;
            teCl = Math.min(teCl, again.durationMillis);
            if (delayed(again)) return new Result(Verdict.TE_CL_DELAY, baseline, clTe, teCl, status, requests, "The chunk-complete request waited twice");
            return new Result(Verdict.INCONCLUSIVE, baseline, clTe, teCl, status, requests, "The TE.CL delay did not repeat");
        }
        return new Result(Verdict.NO_INDICATOR, baseline, clTe, teCl, status, requests, "Both requests were answered without a delay");
    }

    /** No response before the timeout. A fast rejection (400, closed connection) is not a delay. */
    private static boolean delayed(Exchange exchange) { return !exchange.error.isEmpty() && exchange.durationMillis >= PROBE_TIMEOUT_MILLIS - 500; }

    private static byte[] ascii(String text) { return text.getBytes(StandardCharsets.ISO_8859_1); }
}
