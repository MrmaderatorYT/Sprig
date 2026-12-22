package com.ccs.sprig.core.jwt;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import org.junit.Test;
import static org.junit.Assert.*;

public class JwtTest {
    /** Published example from RFC 7515 appendix A.1 (HS256). */
    private static final String RFC_TOKEN = "eyJ0eXAiOiJKV1QiLA0KICJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJqb2UiLA0KICJleHAiOjEzMDA4MTkzODAsDQogImh0dHA6Ly9leGFtcGxlLmNvbS9pc19yb290Ijp0cnVlfQ.dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final byte[] RFC_KEY = Base64.getUrlDecoder().decode("AyM1SysPpbyDfgZld3umj1qzKObwVMkoqQ-EstJQLr_T-1qS0gZH75aKtMN3Yj0iPS4hcgUuTwjAzZr1Z9CAow");

    @Test public void parsesAndVerifiesThePublishedRfc7515Example() {
        Jwt jwt = Jwt.parse(RFC_TOKEN);
        assertEquals("HS256", jwt.algorithm());
        assertTrue(jwt.payload.contains("\"iss\":\"joe\""));
        assertTrue(Jwt.verifyHmac(RFC_TOKEN, RFC_KEY));
        assertFalse(Jwt.verifyHmac(RFC_TOKEN, "wrong".getBytes(StandardCharsets.UTF_8)));
        assertEquals(RFC_TOKEN, Jwt.find("Cookie: session=" + RFC_TOKEN + "; other=1"));
        assertNull(Jwt.find("Authorization: Bearer eyJub3QuYS50b2tlbg"));
    }

    @Test public void resignedHmacTokenVerifiesAndKeepsEditedClaims() throws Exception {
        byte[] secret = "secret1".getBytes(StandardCharsets.UTF_8);
        String token = Jwt.signHmac("{\"kid\":\"a\",\"alg\":\"RS256\"}", "{\n  \"sub\": \"administrator\"\n}", secret);
        Jwt jwt = Jwt.parse(token);
        assertEquals("{\"kid\":\"a\",\"alg\":\"HS256\"}", jwt.header);
        assertEquals("{\"sub\":\"administrator\"}", jwt.payload);
        assertTrue(Jwt.verifyHmac(token, secret));
        assertEquals("HS512", Jwt.parse(Jwt.signHmac("{\"alg\":\"HS512\"}", "{}", secret)).algorithm());
        assertEquals("secret1", Jwt.findHmacSecret(token, JwtSecrets.COMMON));
        assertNull(Jwt.findHmacSecret(token, Arrays.asList("a", "b", "")));
    }

    @Test public void unsignedTokenHasAnEmptySignatureAndKeepsAChosenNoneSpelling() {
        assertEquals("none", Jwt.parse(Jwt.unsigned("{\"alg\":\"HS256\",\"typ\":\"JWT\"}", "{\"a\":1}")).algorithm());
        String token = Jwt.unsigned("{\"alg\":\"NoNe\"}", "{\"a\":1}");
        assertTrue(token.endsWith("."));
        assertEquals("NoNe", Jwt.parse(token).algorithm());
        assertEquals(0, Jwt.parse(token).signature.length);
    }

    @Test public void keepingTheOriginalSignatureChangesOnlyTheClaims() {
        Jwt original = Jwt.parse(RFC_TOKEN);
        Jwt edited = Jwt.parse(Jwt.assemble(original.header, "{\"iss\":\"admin\"}", original.signature));
        assertArrayEquals(original.signature, edited.signature);
        assertEquals("{\"iss\":\"admin\"}", edited.payload);
    }

    @Test public void rsaTokenWithEmbeddedJwkVerifiesWithTheKeyRebuiltFromThatJwk() throws Exception {
        KeyPair pair = Jwt.generateRsa();
        RSAPublicKey publicKey = (RSAPublicKey) pair.getPublic();
        String header = Jwt.embedJwk("{\"alg\":\"HS256\",\"kid\":\"old\"}", publicKey, "sprig");
        assertTrue(header.contains("\"kid\":\"old\"") && header.contains("\"jwk\":{\"kty\":\"RSA\",\"e\":\"AQAB\",\"kid\":\"old\""));
        assertTrue(Jwt.embedJwk("{\"alg\":\"none\"}", publicKey, "sprig").contains("\"kid\":\"sprig\""));
        String token = Jwt.signRsa(header, "{\"sub\":\"administrator\"}", pair.getPrivate());
        Jwt jwt = Jwt.parse(token);
        assertEquals("RS256", jwt.algorithm());
        assertTrue(jwt.header.contains("\"jwk\":{\"kty\":\"RSA\""));
        String pem = Jwt.pemFromJwk(Jwt.jwkSet(publicKey, "sprig"));
        assertEquals(Jwt.pem(publicKey), pem);
        assertTrue(pem.endsWith("-----END PUBLIC KEY-----\n"));
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(publicKey);
        verifier.update(jwt.signingInput.getBytes(StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(jwt.signature));
    }

    @Test public void malformedInputIsRejectedWithoutThrowingUncheckedParserErrors() throws Exception {
        for (String bad : new String[]{"", "a.b", "a.b.c.d.e", "!!!.eyJhIjoxfQ.", "W10.e30."}) {
            try { Jwt.parse(bad); fail(bad); } catch (IllegalArgumentException expected) { }
        }
        try { Jwt.pemFromJwk("{\"kty\":\"oct\"}"); fail(); } catch (java.security.GeneralSecurityException expected) { }
        try { Jwt.signHmac("{\"alg\":\"HS256\"}", "{}", new byte[0]); fail(); } catch (java.security.GeneralSecurityException expected) { }
        assertEquals("not json", Jwt.pretty("not json"));
    }
}
