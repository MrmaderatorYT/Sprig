package com.ccs.sprig.core.jwt;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Short list of signing secrets commonly left at their defaults in tutorials and frameworks. Written for Sprig. */
public final class JwtSecrets {
    private JwtSecrets() { }
    public static final List<String> COMMON = Collections.unmodifiableList(Arrays.asList((
            "secret secret1 secret123 secretkey secret_key secret-key mysecret my-secret my_secret mysecretkey supersecret super-secret "
            + "topsecret top-secret password password1 password123 passw0rd pass 123456 12345678 1234567890 qwerty admin administrator root "
            + "test testing test123 demo example changeme change-me changeit default key key1 privatekey private private-key jwt jwtsecret "
            + "jwt_secret jwt-secret jwtkey jwt-key jwt_key token tokensecret auth authsecret api apikey api-key api_key app appsecret "
            + "app_secret application signing signingkey signing-key signature hmac hmacsecret hs256 hs256-secret HS256 your-256-bit-secret "
            + "your-384-bit-secret your-512-bit-secret your_jwt_secret your-secret-key yoursecret yoursecretkey shhhhh shhh s3cr3t s3cret "
            + "sekret letmein welcome dev development prod production staging local localhost node nodejs express flask django rails laravel "
            + "spring springboot symfony keyboard-cat keyboardcat cat dog abc abc123 abcdef a b c x null none undefined true false 0 1 "
            + "insecure notsecret not-so-secret thisisasecret this-is-a-secret thisismysecret verysecret very-secret secretpassword "
            + "secret-password masterkey master-key master guest user login session sessionsecret cookie cookiesecret").split(" ")));
}
