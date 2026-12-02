package com.jarvis.identity.oauth;

import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.security.cert.Certificate;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import jakarta.servlet.http.HttpServletRequest;

/** For direct servlet connectors configured to require and verify client certificates. */
final class VerifiedPeers {
    private static final String CLIENT_CERTIFICATES = "jakarta.servlet.request.X509Certificate";
    private final X509TrustManager trust;
    private final Map<String, String> identities;
    private final Instant trustExpires;
    private final Clock clock;

    VerifiedPeers(List<X509Certificate> authorities, Map<String, String> identities,
                  Instant trustExpires, Clock clock) {
        this.identities = Map.copyOf(identities);
        Objects.requireNonNull(trustExpires);
        this.clock = Objects.requireNonNull(clock);
        if (authorities.isEmpty() || this.identities.isEmpty() || !clock.instant().isBefore(trustExpires)
                || this.identities.entrySet().stream().anyMatch(entry ->
                        !OAuthClients.isIdentifier(entry.getValue())
                                || !entry.getKey().equals("urn:jarvis:service:" + entry.getValue()))) {
            throw new IllegalArgumentException("Invalid peer trust configuration");
        }
        try {
            var anchors = KeyStore.getInstance("PKCS12");
            anchors.load(null);
            int index = 0;
            var deadline = trustExpires;
            for (var ca : authorities) {
                ca.checkValidity(Date.from(clock.instant()));
                if (ca.getBasicConstraints() < 0) {
                    throw new GeneralSecurityException();
                }
                anchors.setCertificateEntry("anchor-" + index++, ca);
                deadline = Sessions.min(deadline, ca.getNotAfter().toInstant());
            }
            var factory = TrustManagerFactory.getInstance("PKIX");
            factory.init(anchors);
            trust = (X509TrustManager) factory.getTrustManagers()[0];
            this.trustExpires = deadline;
        } catch (GeneralSecurityException | java.io.IOException failure) {
            throw new IllegalArgumentException("Invalid peer trust configuration");
        }
    }

    Peer client(HttpServletRequest request) {
        var now = clock.instant();
        if (request == null || !request.isSecure() || !now.isBefore(trustExpires)
                || !(request.getAttribute(CLIENT_CERTIFICATES) instanceof X509Certificate[] credentials)) {
            throw denied();
        }
        try {
            if (credentials.length < 1 || credentials.length > 8) {
                throw denied();
            }
            var chain = credentials.clone();
            var deadline = trustExpires;
            for (Certificate item : chain) {
                if (!(item instanceof X509Certificate certificate)) {
                    throw denied();
                }
                certificate.checkValidity(Date.from(now));
                deadline = Sessions.min(deadline, certificate.getNotAfter().toInstant());
            }
            if (!now.isBefore(deadline)) {
                throw denied();
            }
            var leaf = chain[0];
            var usage = leaf.getKeyUsage();
            var extended = leaf.getExtendedKeyUsage();
            if (leaf.getBasicConstraints() >= 0 || usage == null || !usage[0]
                    || extended == null || !extended.contains("1.3.6.1.5.5.7.3.2")) {
                throw denied();
            }
            trust.checkClientTrusted(chain, leaf.getPublicKey().getAlgorithm());
            String identity = null;
            var names = leaf.getSubjectAlternativeNames();
            if (names != null) {
                for (var name : names) {
                    if (Integer.valueOf(6).equals(name.getFirst())) {
                        if (identity != null || !(name.get(1) instanceof String uri)
                                || (identity = identities.get(uri)) == null) {
                            throw denied();
                        }
                    }
                }
            }
            if (identity == null) {
                throw denied();
            }
            var digest = MessageDigest.getInstance("SHA-256").digest(leaf.getEncoded());
            return new Peer(identity, Base64.getUrlEncoder().withoutPadding().encodeToString(digest), deadline);
        } catch (GeneralSecurityException failure) {
            throw denied();
        }
    }

    private static SecurityException denied() {
        return new SecurityException("Unverified service peer");
    }

    record Peer(String service, String thumbprint, Instant expires) {}
}
