package com.ccs.sprig.core.jwt;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * JSON Web Token decoding, editing and re-signing for authorized testing of token validation.
 * All cryptography is delegated to the platform JCA providers; nothing here talks to the network.
 */
public final class Jwt {
    public static final int MAX_TOKEN = 16 * 1024, MAX_CANDIDATES = 200_000;
    private static final Pattern TOKEN = Pattern.compile("eyJ[A-Za-z0-9_-]{5,}\\.eyJ[A-Za-z0-9_-]{2,}\\.[A-Za-z0-9_-]*");
    private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();

    /** Decoded header and payload JSON text, the raw signature bytes and the exact signed text. */
    public final String header, payload, signingInput;
    public final byte[] signature;

    private Jwt(String header, String payload, String signingInput, byte[] signature) {
        this.header = header; this.payload = payload; this.signingInput = signingInput; this.signature = signature;
    }

    /** First token-shaped value in a request or response, or null. */
    public static String find(String text) {
        if (text == null) return null;
        Matcher matcher = TOKEN.matcher(text);
        while (matcher.find()) {
            String candidate = matcher.group();
            if (candidate.length() > MAX_TOKEN) continue;
            try { parse(candidate); return candidate; } catch (IllegalArgumentException notJwt) { /* keep looking */ }
        }
        return null;
    }

    public static Jwt parse(String token) {
        if (token == null) throw new IllegalArgumentException("Token is empty");
        String value = token.trim();
        if (value.isEmpty() || value.length() > MAX_TOKEN) throw new IllegalArgumentException("Token must hold 1 to " + MAX_TOKEN + " characters");
        String[] parts = value.split("\\.", -1);
        if (parts.length != 3) throw new IllegalArgumentException("A signed token has three dot-separated parts (encrypted tokens are not supported)");
        try {
            String header = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            object(header);
            return new Jwt(header, payload, parts[0] + "." + parts[1], Base64.getUrlDecoder().decode(parts[2]));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Token parts are not Base64URL-encoded JSON");
        }
    }

    public String algorithm() { JsonElement alg = object(header).get("alg"); return alg == null || !alg.isJsonPrimitive() ? "" : alg.getAsString(); }

    /** Indented copy of a JSON text for editing; the text itself when it is not JSON. */
    public static String pretty(String json) {
        try { return new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create().toJson(JsonParser.parseString(json)); }
        catch (JsonParseException | IllegalStateException notJson) { return json; }
    }

    /** Sets or replaces one header member, keeping the order of the others. */
    public static String withHeader(String headerJson, String name, JsonElement value) {
        JsonObject source = object(headerJson), result = new JsonObject();
        boolean replaced = false;
        for (String key : source.keySet()) { if (key.equals(name)) { result.add(name, value); replaced = true; } else result.add(key, source.get(key)); }
        if (!replaced) result.add(name, value);
        return result.toString();
    }

    public static String withAlgorithm(String headerJson, String algorithm) { return withHeader(headerJson, "alg", new com.google.gson.JsonPrimitive(algorithm)); }

    /** Header and payload exactly as given (compacted when they are JSON), with the given signature bytes. */
    public static String assemble(String headerJson, String payloadJson, byte[] signature) {
        return signingInput(headerJson, payloadJson) + "." + URL.encodeToString(signature);
    }

    public static String signingInput(String headerJson, String payloadJson) {
        return URL.encodeToString(compact(headerJson).getBytes(StandardCharsets.UTF_8)) + "." + URL.encodeToString(compact(payloadJson).getBytes(StandardCharsets.UTF_8));
    }

    /** Unsigned token. The header keeps a "none" spelling the tester chose, otherwise alg becomes "none". */
    public static String unsigned(String headerJson, String payloadJson) {
        JsonElement alg = object(headerJson).get("alg");
        boolean none = alg != null && alg.isJsonPrimitive() && alg.getAsString().equalsIgnoreCase("none");
        return signingInput(none ? headerJson : withAlgorithm(headerJson, "none"), payloadJson) + ".";
    }

    /** HMAC signature. The header keeps HS384/HS512 when present, otherwise alg becomes HS256. */
    public static String signHmac(String headerJson, String payloadJson, byte[] secret) throws GeneralSecurityException {
        if (secret == null || secret.length == 0) throw new GeneralSecurityException("HMAC secret is empty");
        String alg = primitive(headerJson, "alg").toUpperCase(Locale.ROOT);
        if (!(alg.equals("HS256") || alg.equals("HS384") || alg.equals("HS512"))) { alg = "HS256"; headerJson = withAlgorithm(headerJson, alg); }
        String input = signingInput(headerJson, payloadJson);
        return input + "." + URL.encodeToString(hmac(alg, secret, input));
    }

    /** RSA PKCS#1 v1.5 signature. The header keeps RS384/RS512 when present, otherwise alg becomes RS256. */
    public static String signRsa(String headerJson, String payloadJson, PrivateKey key) throws GeneralSecurityException {
        String alg = primitive(headerJson, "alg").toUpperCase(Locale.ROOT);
        if (!(alg.equals("RS256") || alg.equals("RS384") || alg.equals("RS512"))) { alg = "RS256"; headerJson = withAlgorithm(headerJson, alg); }
        String input = signingInput(headerJson, payloadJson);
        Signature signer = Signature.getInstance("SHA" + alg.substring(2) + "withRSA");
        signer.initSign(key);
        signer.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + URL.encodeToString(signer.sign());
    }

    public static boolean verifyHmac(String token, byte[] secret) {
        try {
            Jwt jwt = parse(token);
            String alg = jwt.algorithm().toUpperCase(Locale.ROOT);
            if (!(alg.equals("HS256") || alg.equals("HS384") || alg.equals("HS512")) || secret.length == 0) return false;
            return MessageDigest.isEqual(hmac(alg, secret, jwt.signingInput), jwt.signature);
        } catch (IllegalArgumentException | GeneralSecurityException invalid) { return false; }
    }

    /**
     * Offline dictionary check of an HMAC-signed token the tester already holds.
     * @return the matching candidate, or null when none of the first {@link #MAX_CANDIDATES} matches
     */
    public static String findHmacSecret(String token, Iterable<String> candidates) throws GeneralSecurityException {
        Jwt jwt = parse(token);
        String alg = jwt.algorithm().toUpperCase(Locale.ROOT);
        if (!(alg.equals("HS256") || alg.equals("HS384") || alg.equals("HS512"))) throw new GeneralSecurityException("Token is not HMAC-signed (alg " + jwt.algorithm() + ")");
        Mac mac = Mac.getInstance("HmacSHA" + alg.substring(2));
        byte[] input = jwt.signingInput.getBytes(StandardCharsets.US_ASCII);
        int tried = 0;
        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            if (++tried > MAX_CANDIDATES || Thread.currentThread().isInterrupted()) return null;
            mac.init(new SecretKeySpec(candidate.getBytes(StandardCharsets.UTF_8), mac.getAlgorithm()));
            if (MessageDigest.isEqual(mac.doFinal(input), jwt.signature)) return candidate;
        }
        return null;
    }

    /** Fresh 2048-bit RSA test key. Callers keep it in process memory only. */
    public static KeyPair generateRsa() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    public static JsonObject jwk(RSAPublicKey key, String kid) {
        JsonObject jwk = new JsonObject();
        jwk.addProperty("kty", "RSA");
        jwk.addProperty("e", URL.encodeToString(unsigned(key.getPublicExponent())));
        if (kid != null && !kid.isEmpty()) jwk.addProperty("kid", kid);
        jwk.addProperty("n", URL.encodeToString(unsigned(key.getModulus())));
        return jwk;
    }

    /** Header with the public key embedded as "jwk"; an existing "kid" is kept, otherwise {@code defaultKid} is used for both. */
    public static String embedJwk(String headerJson, RSAPublicKey key, String defaultKid) {
        String kid = primitive(headerJson, "kid");
        if (kid.isEmpty()) kid = defaultKid;
        return withHeader(withHeader(headerJson, "kid", new com.google.gson.JsonPrimitive(kid)), "jwk", jwk(key, kid));
    }

    /** {"keys":[jwk]} as served from a JWK Set URL. */
    public static String jwkSet(RSAPublicKey key, String kid) {
        JsonObject set = new JsonObject();
        com.google.gson.JsonArray keys = new com.google.gson.JsonArray();
        keys.add(jwk(key, kid));
        set.add("keys", keys);
        return pretty(set.toString());
    }

    /** X.509 SubjectPublicKeyInfo PEM for an RSA JWK, or for the first RSA key of a JWK Set. */
    public static String pemFromJwk(String json) throws GeneralSecurityException {
        JsonObject jwk;
        try {
            jwk = JsonParser.parseString(json).getAsJsonObject();
            if (jwk.has("keys")) {
                JsonObject found = null;
                for (JsonElement entry : jwk.getAsJsonArray("keys")) if (found == null && entry.isJsonObject() && entry.getAsJsonObject().has("n")) found = entry.getAsJsonObject();
                if (found == null) throw new GeneralSecurityException("JWK Set holds no RSA key");
                jwk = found;
            }
            BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.get("n").getAsString()));
            BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.get("e").getAsString()));
            return pem(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent)));
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException | NullPointerException | ClassCastException invalid) {
            throw new GeneralSecurityException("Not an RSA JWK with n and e");
        }
    }

    public static String pem(PublicKey key) {
        return "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(key.getEncoded()) + "\n-----END PUBLIC KEY-----\n";
    }

    private static byte[] hmac(String alg, byte[] secret, String input) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA" + alg.substring(2));
        mac.init(new SecretKeySpec(secret, mac.getAlgorithm()));
        return mac.doFinal(input.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] unsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        return bytes.length > 1 && bytes[0] == 0 ? java.util.Arrays.copyOfRange(bytes, 1, bytes.length) : bytes;
    }

    private static String primitive(String headerJson, String name) {
        JsonElement value = object(headerJson).get(name);
        return value == null || !value.isJsonPrimitive() ? "" : value.getAsString();
    }

    private static JsonObject object(String json) {
        try { return JsonParser.parseString(json).getAsJsonObject(); }
        catch (JsonParseException | IllegalStateException invalid) { throw new IllegalArgumentException("Header is not a JSON object"); }
    }

    /** Compact JSON keeps member order and string content; text that is not JSON is used unchanged. */
    private static String compact(String json) {
        try { return new com.google.gson.GsonBuilder().disableHtmlEscaping().serializeNulls().create().toJson(JsonParser.parseString(json)); }
        catch (JsonParseException | IllegalStateException notJson) { return json; }
    }
}
