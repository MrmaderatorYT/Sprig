package com.ccs.sprig.core.proxy;

import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** The in-app browser trusts interception certificates only through this check. */
public class CertificateAuthorityTrustTest {
    @ClassRule public static TemporaryFolder folder = new TemporaryFolder();

    private static X509Certificate leaf(CertificateAuthority authority, String host) throws Exception {
        KeyStore store = authority.serverKeyStore(host);
        return (X509Certificate) store.getCertificateChain("leaf")[0];
    }

    @Test public void acceptsOnlyOwnLeafForTheExactHost() throws Exception {
        CertificateAuthority own = new CertificateAuthority(folder.newFolder("own"));
        X509Certificate dns = leaf(own, "shop.example.test");
        assertTrue(own.issuedFor(dns, "shop.example.test"));
        assertTrue(own.issuedFor(dns, "SHOP.Example.TEST"));
        assertFalse(own.issuedFor(dns, "example.test"));
        assertFalse(own.issuedFor(dns, "evil.shop.example.test"));
        assertFalse(own.issuedFor(dns, "shop.example.test.attacker.invalid"));
        assertFalse(own.issuedFor(dns, ""));
        assertFalse(own.issuedFor(null, "shop.example.test"));
        assertFalse(own.issuedFor(dns, null));
    }

    @Test public void ipLiteralsMatchByAddressNotByText() throws Exception {
        CertificateAuthority own = new CertificateAuthority(folder.newFolder("ip"));
        assertTrue(own.issuedFor(leaf(own, "127.0.0.1"), "127.0.0.1"));
        assertFalse(own.issuedFor(leaf(own, "127.0.0.1"), "127.0.0.2"));
        X509Certificate v6 = leaf(own, "::1");
        assertTrue(own.issuedFor(v6, "[::1]"));
        assertTrue(own.issuedFor(v6, "0:0:0:0:0:0:0:1"));
        assertFalse(own.issuedFor(v6, "::2"));
        assertFalse("a DNS leaf never satisfies an IP host", own.issuedFor(leaf(own, "localhost"), "127.0.0.1"));
    }

    @Test public void refusesAnotherAuthorityWithTheSameSubjectName() throws Exception {
        CertificateAuthority own = new CertificateAuthority(folder.newFolder("device"));
        CertificateAuthority impostor = new CertificateAuthority(folder.newFolder("impostor"));
        X509Certificate forged = leaf(impostor, "bank.example.test");
        X509Certificate ownRoot = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(own.certificateDer()));
        assertEquals("fixture precondition: both authorities use the same subject",
                ownRoot.getSubjectX500Principal(), forged.getIssuerX500Principal());
        assertFalse(own.issuedFor(forged, "bank.example.test"));
        assertTrue(impostor.issuedFor(forged, "bank.example.test"));
    }

    @Test public void refusesTheRootItselfAndCaCertificates() throws Exception {
        CertificateAuthority own = new CertificateAuthority(folder.newFolder("root"));
        X509Certificate root = (X509Certificate) own.serverKeyStore("a.test").getCertificateChain("leaf")[1];
        assertFalse(own.issuedFor(root, "a.test"));
        assertFalse(own.issuedFor(root, "Sprig Device CA"));
    }
}
