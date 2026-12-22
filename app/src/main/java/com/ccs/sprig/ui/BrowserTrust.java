package com.ccs.sprig.ui;

import android.net.Uri;
import android.net.http.SslCertificate;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import com.ccs.sprig.core.proxy.CertificateAuthority;
import java.io.ByteArrayInputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

/**
 * Certificate decision for the in-app browser. The browser's WebView trusts only the system store; the single
 * exception made here is a leaf that this device's own Sprig CA issued for exactly the requested host, which is
 * what the local proxy presents after it has verified the real origin. Everything else stays an error.
 */
final class BrowserTrust {
    private BrowserTrust() { }

    static boolean shouldProceed(SslError error, CertificateAuthority authority) {
        if (error == null) return false;
        boolean other = error.hasError(SslError.SSL_EXPIRED) || error.hasError(SslError.SSL_NOTYETVALID) || error.hasError(SslError.SSL_IDMISMATCH)
                || error.hasError(SslError.SSL_DATE_INVALID) || error.hasError(SslError.SSL_INVALID);
        return decide(error.hasError(SslError.SSL_UNTRUSTED), other, error.getUrl(), x509(error.getCertificate()), authority);
    }

    /**
     * @param untrusted the platform reported an unknown issuer
     * @param otherErrors the platform also reported a date, name or structural problem; these are never overridden
     */
    static boolean decide(boolean untrusted, boolean otherErrors, String url, X509Certificate leaf, CertificateAuthority authority) {
        if (!untrusted || otherErrors || url == null || leaf == null || authority == null) return false;
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("wss"))) return false;
        return authority.issuedFor(leaf, uri.getHost());
    }

    static X509Certificate x509(SslCertificate certificate) {
        if (certificate == null) return null;
        try {
            if (Build.VERSION.SDK_INT >= 29) return certificate.getX509Certificate();
            // API 26-28 expose the DER encoding only through the saved-state bundle.
            Bundle state = SslCertificate.saveState(certificate);
            byte[] der = state == null ? null : state.getByteArray("x509-certificate");
            if (der == null) return null;
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
        } catch (Exception unreadable) {
            return null;
        }
    }
}
