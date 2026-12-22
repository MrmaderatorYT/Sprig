package com.ccs.sprig.core.websocket;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * RFC 7692 permessage-deflate for one leg of a proxied WebSocket, using the platform's
 * {@link Deflater}/{@link Inflater} (raw DEFLATE, 32 KiB window). The proxy negotiates each leg on its
 * own: towards the origin it offers the plain extension (never {@code client_max_window_bits}, because
 * the platform deflater cannot shrink its window), and towards the browser it accepts only offers that
 * do not limit the server window below 15 bits. Inflated messages are capped at the frame limit.
 */
public final class PerMessageDeflate implements Closeable {
    public static final String NAME = "permessage-deflate";
    public static final int MIN_COMPRESS_BYTES = 32;
    private static final byte[] TAIL = {0, 0, (byte) 0xff, (byte) 0xff};

    /** The browser's first acceptable offer. */
    public static final class Offer {
        public final boolean serverNoContextTakeover;
        Offer(boolean serverNoContextTakeover) { this.serverNoContextTakeover = serverNoContextTakeover; }
    }

    /** What the origin accepted in its 101 response. */
    public static final class Agreement {
        public final boolean serverNoContextTakeover, clientNoContextTakeover;
        public final int serverMaxWindowBits;
        Agreement(boolean server, boolean client, int bits) { serverNoContextTakeover = server; clientNoContextTakeover = client; serverMaxWindowBits = bits; }
    }

    private final Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
    private final Inflater inflater = new Inflater(true);
    private final Object compressLock = new Object(), inflateLock = new Object();
    private final boolean resetCompressor, resetInflater;
    private boolean closed;

    private PerMessageDeflate(boolean resetCompressor, boolean resetInflater) { this.resetCompressor = resetCompressor; this.resetInflater = resetInflater; }

    /** Codec for the browser leg, where the proxy acts as the server. */
    public static PerMessageDeflate forClient(Offer offer) { return new PerMessageDeflate(offer.serverNoContextTakeover, false); }

    /** Codec for the origin leg, where the proxy acts as the client. */
    public static PerMessageDeflate forOrigin(Agreement agreement) { return new PerMessageDeflate(agreement.clientNoContextTakeover, agreement.serverNoContextTakeover); }

    /** First offer in the browser's Sec-WebSocket-Extensions values that the proxy can honour, or null. */
    public static Offer acceptableOffer(List<String> headerValues) {
        if (headerValues == null) return null;
        for (String value : headerValues) for (String extension : value.split(",")) {
            List<String[]> params = params(extension);
            if (params == null || !params.get(0)[0].equals(NAME)) continue;
            Set<String> seen = new HashSet<>();
            boolean ok = true, serverNoContext = false;
            for (int i = 1; i < params.size() && ok; i++) {
                String name = params.get(i)[0], v = params.get(i)[1];
                if (!seen.add(name)) { ok = false; break; }
                switch (name) {
                    case "server_no_context_takeover": ok = v == null; serverNoContext = true; break;
                    case "client_no_context_takeover": ok = v == null; break;
                    case "server_max_window_bits": ok = "15".equals(v); break;
                    case "client_max_window_bits": ok = v == null || bits(v) > 0; break;
                    default: ok = false;
                }
            }
            if (ok) return new Offer(serverNoContext);
        }
        return null;
    }

    /** The 101 response value for the browser leg. */
    public static String clientResponse(Offer offer) { return offer.serverNoContextTakeover ? NAME + "; server_no_context_takeover" : NAME; }

    /** Strict validation of the origin's answer to the proxy's plain offer. */
    public static Agreement parseResponse(String value) throws IOException {
        if (value == null || value.indexOf(',') >= 0) throw new IOException("Origin negotiated more than one WebSocket extension");
        List<String[]> params = params(value);
        if (params == null || !params.get(0)[0].equals(NAME)) throw new IOException("Origin negotiated an unoffered WebSocket extension");
        Set<String> seen = new HashSet<>();
        boolean server = false, client = false;
        int window = 15;
        for (int i = 1; i < params.size(); i++) {
            String name = params.get(i)[0], v = params.get(i)[1];
            if (!seen.add(name)) throw new IOException("Duplicate permessage-deflate parameter " + name);
            switch (name) {
                case "server_no_context_takeover": if (v != null) throw new IOException("Invalid permessage-deflate parameter"); server = true; break;
                case "client_no_context_takeover": if (v != null) throw new IOException("Invalid permessage-deflate parameter"); client = true; break;
                case "server_max_window_bits": window = bits(v); if (window < 0) throw new IOException("Invalid server_max_window_bits"); break;
                default: throw new IOException("Origin used unoffered permessage-deflate parameter " + name);
            }
        }
        return new Agreement(server, client, window);
    }

    private static int bits(String v) {
        if (v == null || !v.matches("[0-9]{1,2}")) return -1;
        int bits = Integer.parseInt(v);
        return bits >= 8 && bits <= 15 ? bits : -1;
    }

    /** Parses "name; a; b=1" into {name,null},{a,null},{b,"1"}; null when malformed. */
    private static List<String[]> params(String extension) {
        List<String[]> out = new ArrayList<>();
        for (String part : extension.split(";")) {
            String p = part.trim();
            if (p.isEmpty()) return null;
            int eq = p.indexOf('=');
            String name = (eq < 0 ? p : p.substring(0, eq)).trim().toLowerCase(Locale.ROOT), value = eq < 0 ? null : p.substring(eq + 1).trim();
            if (value != null && value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) value = value.substring(1, value.length() - 1);
            if (!name.matches("[a-z0-9_-]+") || (value != null && !value.matches("[A-Za-z0-9_.-]+"))) return null;
            out.add(new String[]{name, value});
        }
        return out.isEmpty() ? null : out;
    }

    /** Compresses one message; callers set RSV1 on its first frame. */
    public byte[] compress(byte[] message) throws IOException {
        synchronized (compressLock) {
            if (closed) throw new IOException("WebSocket compressor closed");
            deflater.setInput(message);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, message.length / 2));
            byte[] buffer = new byte[16384];
            int n;
            do { n = deflater.deflate(buffer, 0, buffer.length, Deflater.SYNC_FLUSH); out.write(buffer, 0, n); } while (n == buffer.length);
            byte[] result = out.toByteArray();
            if (resetCompressor) deflater.reset();
            if (result.length >= 4 && result[result.length - 4] == 0 && result[result.length - 3] == 0 && result[result.length - 2] == (byte) 0xff && result[result.length - 1] == (byte) 0xff)
                return java.util.Arrays.copyOf(result, result.length - 4);
            return result;
        }
    }

    /** Inflates one compressed message, refusing output above {@code limit} bytes. */
    public byte[] decompress(byte[] payload, int limit) throws WebSocketFrames.ProtocolException {
        synchronized (inflateLock) {
            if (closed) throw new WebSocketFrames.ProtocolException(1011, "WebSocket decompressor closed");
            byte[] input = java.util.Arrays.copyOf(payload, payload.length + 4);
            System.arraycopy(TAIL, 0, input, payload.length, 4);
            inflater.setInput(input);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, Math.max(256, payload.length * 3)));
            byte[] buffer = new byte[16384];
            try {
                while (true) {
                    int n = inflater.inflate(buffer);
                    if (n > 0) {
                        if (out.size() + n > limit) throw new WebSocketFrames.ProtocolException(1009, "Decompressed WebSocket message exceeds 1 MiB");
                        out.write(buffer, 0, n);
                        continue;
                    }
                    if (inflater.finished()) { inflater.reset(); break; }
                    if (inflater.needsDictionary()) throw new WebSocketFrames.ProtocolException(1002, "Compressed WebSocket message needs a preset dictionary");
                    if (inflater.needsInput()) break;
                }
            } catch (DataFormatException invalid) {
                throw new WebSocketFrames.ProtocolException(1002, "Invalid compressed WebSocket message");
            }
            if (resetInflater) inflater.reset();
            return out.toByteArray();
        }
    }

    @Override public void close() {
        synchronized (compressLock) { synchronized (inflateLock) { if (closed) return; closed = true; deflater.end(); inflater.end(); } }
    }
}
