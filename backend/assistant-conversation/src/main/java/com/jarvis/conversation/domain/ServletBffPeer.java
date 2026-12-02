package com.jarvis.conversation.domain;

import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import jakarta.servlet.http.HttpServletRequest;

/** For a directly owned connector with mandatory mTLS and no certificate-forwarding filter. */
final class ServletBffPeer implements CallerAssertionVerifier.PeerSource {
    private static final String SERVICE = "nextjs-bff";
    private static final String CERTIFICATES = "jakarta.servlet.request.X509Certificate";
    private final Clock clock;
    private final Instant trustExpires;
    private final X509TrustManager trust;

    ServletBffPeer(List<X509Certificate> authorities, Instant trustExpires, Clock clock) {
        this.clock = Objects.requireNonNull(clock);
        var now = clock.instant();
        if (!now.isBefore(trustExpires) || authorities.isEmpty()) throw invalidTrust();
        try {
            var anchors = KeyStore.getInstance("PKCS12");
            anchors.load(null);
            int index = 0;
            var deadline = trustExpires;
            for (var ca : authorities) {
                ca.checkValidity(Date.from(now));
                if (ca.getBasicConstraints() < 0) throw invalidTrust();
                anchors.setCertificateEntry("anchor-" + index++, ca);
                deadline = earliest(deadline, ca.getNotAfter().toInstant());
            }
            var factory = TrustManagerFactory.getInstance("PKIX");
            factory.init(anchors);
            trust = (X509TrustManager) factory.getTrustManagers()[0];
            this.trustExpires = deadline;
        } catch (GeneralSecurityException | java.io.IOException failure) {
            throw invalidTrust();
        }
    }

    @Override
    public CallerAssertionVerifier.VerifiedPeer verifiedClient(HttpServletRequest request) {
        var now = clock.instant();
        if (request == null || !request.isSecure() || !now.isBefore(trustExpires)
                || !(request.getAttribute(CERTIFICATES) instanceof X509Certificate[] presented)
                || presented.length < 1 || presented.length > 8) return null;
        var chain = presented.clone();
        try {
            var deadline = trustExpires;
            for (var certificate : chain) {
                if (certificate == null) return null;
                certificate.checkValidity(Date.from(now));
                deadline = earliest(deadline, certificate.getNotAfter().toInstant());
            }
            var leaf = chain[0];
            var usage = leaf.getKeyUsage();
            var eku = leaf.getExtendedKeyUsage();
            var names = leaf.getSubjectAlternativeNames();
            if (!now.isBefore(deadline) || leaf.getBasicConstraints() >= 0 || usage == null || usage.length == 0
                    || !usage[0] || eku == null || !eku.contains("1.3.6.1.5.5.7.3.2") || names == null
                    || !names.stream().filter(name -> Integer.valueOf(6).equals(name.getFirst())).toList()
                            .equals(List.of(List.of(6, "urn:jarvis:service:" + SERVICE)))) return null;
            trust.checkClientTrusted(chain, leaf.getPublicKey().getAlgorithm());
            var digest = MessageDigest.getInstance("SHA-256").digest(leaf.getEncoded());
            return new CallerAssertionVerifier.VerifiedPeer(SERVICE,
                    Base64.getUrlEncoder().withoutPadding().encodeToString(digest), deadline);
        } catch (GeneralSecurityException denied) {
            return null;
        }
    }

    private static Instant earliest(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private static IllegalArgumentException invalidTrust() {
        return new IllegalArgumentException("Invalid Assistant peer trust");
    }
}
