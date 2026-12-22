package com.ccs.sprig.core.raw;

import com.ccs.sprig.core.http2.Hpack;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Small HTTP/2 client for explicit Repeater experiments. It sends header lists exactly as given and
 * withholds the last frame of every request until all of them can be released in a single write, so
 * the origin receives the completing frames together (the "single-packet" timing technique).
 *
 * <p>Every request is prepared within the peer's initial flow-control windows, so no request ever
 * waits for a WINDOW_UPDATE. Responses are bounded per stream and are never retried.</p>
 */
public final class Http2Burst {
    public static final int MAX_REQUESTS = 30, MAX_BODY = 16000, MAX_TOTAL_BODY = 60000;
    public static final int RESPONSE_LIMIT = 256 * 1024, RELEASE_PAUSE_MILLIS = 100;
    private static final byte[] PREFACE = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
    private static final int DATA = 0, HEADERS = 1, RST = 3, SETTINGS = 4, PUSH = 5, PING = 6, GOAWAY = 7, WINDOW = 8, CONTINUATION = 9;
    private static final int END_STREAM = 1, ACK = 1, END_HEADERS = 4, PADDED = 8, PRIORITIZED = 32;
    private static final int FRAME_LIMIT = 16384, CANCEL = 8;

    public static final class Request {
        public final List<String[]> headers;
        public final byte[] body;
        public Request(List<String[]> headers, byte[] body) { this.headers = headers; this.body = body; }
    }

    /** One stream outcome. A failed stream carries {@link #error} instead of throwing for the group. */
    public static final class Result {
        public int status;
        public final List<String[]> headers = new ArrayList<>();
        public byte[] body = new byte[0];
        public String error = "";
        public boolean truncated;
        public long millis;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private boolean done;
    }

    private final InputStream input;
    private final OutputStream output;
    private final Hpack hpack = new Hpack();

    private Http2Burst(InputStream input, OutputStream output) { this.input = input; this.output = output; }

    /**
     * @param raw when true header names and values bypass HPACK field validation
     * @return one result per request, in request order
     * @throws IOException only when the connection cannot be prepared; later failures are per stream
     */
    public static List<Result> send(InputStream input, OutputStream output, List<Request> requests, boolean raw) throws IOException {
        if (requests.isEmpty() || requests.size() > MAX_REQUESTS) throw new IOException("A parallel HTTP/2 group holds 1 to " + MAX_REQUESTS + " requests");
        long total = 0;
        for (Request request : requests) {
            if (request.body.length > MAX_BODY) throw new IOException("Parallel HTTP/2 request body exceeds " + MAX_BODY + " bytes");
            total += request.body.length;
        }
        if (total > MAX_TOTAL_BODY) throw new IOException("Parallel HTTP/2 group bodies exceed " + MAX_TOTAL_BODY + " bytes");
        return new Http2Burst(input, output).run(requests, raw);
    }

    private List<Result> run(List<Request> requests, boolean raw) throws IOException {
        ByteArrayOutputStream opening = new ByteArrayOutputStream();
        opening.write(PREFACE);
        ByteArrayOutputStream settings = new ByteArrayOutputStream();
        setting(settings, 1, Hpack.MAX_TABLE_BYTES);
        setting(settings, 2, 0); // never accept server push
        setting(settings, 4, RESPONSE_LIMIT);
        setting(settings, 5, FRAME_LIMIT);
        setting(settings, 6, Hpack.MAX_HEADER_BYTES);
        frame(opening, SETTINGS, 0, 0, settings.toByteArray(), 0, settings.size());
        // Connection window large enough for every bounded response; stream windows stay at the limit.
        byte[] window = new byte[4];
        put32(window, 0, MAX_REQUESTS * RESPONSE_LIMIT);
        frame(opening, WINDOW, 0, 0, window, 0, 4);
        output.write(opening.toByteArray());
        output.flush();

        long peerStreams = Long.MAX_VALUE, peerWindow = 65535;
        int[] first = readHeader();
        if (first == null) throw new EOFException("Origin closed before HTTP/2 SETTINGS");
        if (first[1] != SETTINGS || (first[2] & ACK) != 0 || first[3] != 0 || first[0] % 6 != 0) throw new IOException("Origin did not start HTTP/2 with SETTINGS");
        byte[] values = readPayload(first[0]);
        for (int p = 0; p < values.length; p += 6) {
            int key = ((values[p] & 255) << 8) | (values[p + 1] & 255);
            long value = int32(values, p + 2) & 0xffffffffL;
            if (key == 1) hpack.peerTableLimit(value);
            else if (key == 3) peerStreams = value;
            else if (key == 4) { if (value > Integer.MAX_VALUE) throw new IOException("Invalid HTTP/2 initial window"); peerWindow = value; }
        }
        if (requests.size() > peerStreams) throw new IOException("Origin allows only " + peerStreams + " concurrent HTTP/2 streams");
        for (Request request : requests)
            if (request.body.length > peerWindow) throw new IOException("Request body exceeds the origin's initial HTTP/2 stream window");

        ByteArrayOutputStream prepared = new ByteArrayOutputStream(), release = new ByteArrayOutputStream();
        frame(prepared, SETTINGS, ACK, 0, new byte[0], 0, 0);
        List<Result> results = new ArrayList<>(requests.size());
        for (int i = 0; i < requests.size(); i++) {
            Request request = requests.get(i);
            int id = 2 * i + 1;
            byte[] block = raw ? hpack.encodeUnvalidated(id, request.headers) : hpack.encode(id, request.headers);
            for (int offset = 0; ; ) {
                int count = Math.min(FRAME_LIMIT, block.length - offset);
                boolean last = offset + count == block.length;
                frame(prepared, offset == 0 ? HEADERS : CONTINUATION, last ? END_HEADERS : 0, id, block, offset, count);
                offset += count;
                if (last) break;
            }
            // Everything except the final byte goes out early; an empty body keeps an empty final frame.
            int early = Math.max(0, request.body.length - 1);
            if (early > 0) frame(prepared, DATA, 0, id, request.body, 0, early);
            frame(release, DATA, END_STREAM, id, request.body, early, request.body.length - early);
            results.add(new Result());
        }
        output.write(prepared.toByteArray());
        output.flush();
        if (requests.size() > 1) {
            try { Thread.sleep(RELEASE_PAUSE_MILLIS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new InterruptedIOException("Parallel group cancelled"); }
        }
        // One write: all completing frames leave together and normally share one TLS record.
        output.write(release.toByteArray());
        output.flush();
        long released = System.nanoTime();
        try { receive(results, released); }
        catch (SocketTimeoutException timeout) { failRest(results, released, "No HTTP/2 response before the read timeout"); }
        catch (EOFException closed) { failRest(results, released, "Origin closed the HTTP/2 connection"); }
        for (Result result : results) { result.body = result.buffer.toByteArray(); result.buffer.reset(); }
        return results;
    }

    private void receive(List<Result> results, long released) throws IOException {
        int open = results.size();
        while (open > 0) {
            int[] head = readHeader();
            if (head == null) throw new EOFException();
            int length = head[0], type = head[1], flags = head[2], id = head[3];
            byte[] payload = readPayload(length);
            Result result = (id & 1) == 1 && id / 2 < results.size() ? results.get(id / 2) : null;
            boolean ended = false;
            if (type == DATA) {
                int start = 0, end = payload.length;
                if ((flags & PADDED) != 0) { if (end < 1) throw new IOException("Invalid HTTP/2 padding"); start = 1; end -= payload[0] & 255; if (end < start) throw new IOException("Invalid HTTP/2 padding"); }
                if (result != null && !result.done) {
                    int room = RESPONSE_LIMIT - result.buffer.size(), count = Math.min(room, end - start);
                    result.buffer.write(payload, start, count);
                    ended = (flags & END_STREAM) != 0;
                    if (!ended && result.buffer.size() >= RESPONSE_LIMIT) {
                        // The stream window equals the limit, so the origin cannot continue; stop it cleanly.
                        result.truncated = true; ended = true;
                        byte[] code = new byte[4]; put32(code, 0, CANCEL);
                        ByteArrayOutputStream reset = new ByteArrayOutputStream(); frame(reset, RST, 0, id, code, 0, 4);
                        output.write(reset.toByteArray()); output.flush();
                    }
                }
            } else if (type == HEADERS) {
                int start = 0, end = payload.length;
                if ((flags & PADDED) != 0) { if (end < 1) throw new IOException("Invalid HTTP/2 padding"); start = 1; end -= payload[0] & 255; }
                if ((flags & PRIORITIZED) != 0) start += 5;
                if (end < start) throw new IOException("Invalid HTTP/2 header frame");
                ByteArrayOutputStream block = new ByteArrayOutputStream();
                block.write(payload, start, end - start);
                boolean complete = (flags & END_HEADERS) != 0;
                while (!complete) {
                    int[] next = readHeader();
                    if (next == null) throw new EOFException();
                    if (next[1] != CONTINUATION || next[3] != id) throw new IOException("Interrupted HTTP/2 header block");
                    if (block.size() + next[0] > Hpack.MAX_HEADER_BYTES) throw new IOException("Compressed HTTP/2 headers exceed 64 KiB");
                    block.write(readPayload(next[0]));
                    complete = (next[2] & END_HEADERS) != 0;
                }
                // Always decode: the HPACK dynamic table is shared by every stream of the connection.
                List<String[]> decoded = hpack.decode(id, block.toByteArray());
                if (result != null && !result.done) {
                    if (result.status == 0) {
                        int status = 0;
                        for (String[] header : decoded) if (header[0].equals(":status")) { try { status = Integer.parseInt(header[1]); } catch (NumberFormatException invalid) { status = 0; } }
                        if (status < 100 || status > 999) { result.error = "Origin sent an invalid HTTP/2 status"; ended = true; }
                        else if (status >= 200) { result.status = status; for (String[] header : decoded) if (!header[0].startsWith(":")) result.headers.add(header); }
                    }
                    ended |= (flags & END_STREAM) != 0;
                }
            } else if (type == RST) {
                if (result != null && !result.done) { result.error = "Origin reset the HTTP/2 stream (code " + (payload.length == 4 ? int32(payload, 0) : -1) + ")"; ended = true; }
            } else if (type == SETTINGS) {
                if ((flags & ACK) == 0) { ByteArrayOutputStream ack = new ByteArrayOutputStream(); frame(ack, SETTINGS, ACK, 0, payload, 0, 0); output.write(ack.toByteArray()); output.flush(); }
            } else if (type == PING) {
                if ((flags & ACK) == 0 && payload.length == 8) { ByteArrayOutputStream pong = new ByteArrayOutputStream(); frame(pong, PING, ACK, 0, payload, 0, 8); output.write(pong.toByteArray()); output.flush(); }
            } else if (type == GOAWAY) {
                if (payload.length < 8) throw new IOException("Invalid HTTP/2 GOAWAY");
                int lastStream = int32(payload, 0) & 0x7fffffff, code = int32(payload, 4);
                for (int i = 0; i < results.size(); i++) {
                    Result pending = results.get(i);
                    if (!pending.done && 2 * i + 1 > lastStream) { pending.error = "Origin sent HTTP/2 GOAWAY (code " + code + ")"; finish(pending, released); open--; }
                }
            } else if (type == PUSH) throw new IOException("Origin sent a forbidden HTTP/2 push");
            if (ended) { finish(result, released); open--; }
        }
    }

    private static void finish(Result result, long released) { result.done = true; result.millis = (System.nanoTime() - released) / 1_000_000L; }

    private static void failRest(List<Result> results, long released, String error) {
        for (Result result : results) if (!result.done) { result.error = error; finish(result, released); }
    }

    private int[] readHeader() throws IOException {
        byte[] head = new byte[9];
        int first = input.read();
        if (first < 0) return null;
        head[0] = (byte) first;
        readFully(head, 1, 8);
        int length = ((head[0] & 255) << 16) | ((head[1] & 255) << 8) | (head[2] & 255);
        if (length > FRAME_LIMIT) throw new IOException("HTTP/2 frame exceeds the advertised limit");
        return new int[]{length, head[3] & 255, head[4] & 255, int32(head, 5) & 0x7fffffff};
    }

    private byte[] readPayload(int length) throws IOException { byte[] payload = new byte[length]; readFully(payload, 0, length); return payload; }

    private void readFully(byte[] bytes, int offset, int length) throws IOException {
        while (length > 0) { int count = input.read(bytes, offset, length); if (count < 0) throw new EOFException(); offset += count; length -= count; }
    }

    private static void frame(ByteArrayOutputStream out, int type, int flags, int stream, byte[] payload, int offset, int length) {
        out.write(length >>> 16); out.write(length >>> 8); out.write(length); out.write(type); out.write(flags);
        out.write(stream >>> 24); out.write(stream >>> 16); out.write(stream >>> 8); out.write(stream);
        out.write(payload, offset, length);
    }

    private static void setting(ByteArrayOutputStream out, int key, int value) {
        out.write(key >>> 8); out.write(key); out.write(value >>> 24); out.write(value >>> 16); out.write(value >>> 8); out.write(value);
    }

    private static int int32(byte[] bytes, int p) { return ((bytes[p] & 255) << 24) | ((bytes[p + 1] & 255) << 16) | ((bytes[p + 2] & 255) << 8) | (bytes[p + 3] & 255); }
    private static void put32(byte[] bytes, int p, int value) { bytes[p] = (byte) (value >>> 24); bytes[p + 1] = (byte) (value >>> 16); bytes[p + 2] = (byte) (value >>> 8); bytes[p + 3] = (byte) value; }
}
