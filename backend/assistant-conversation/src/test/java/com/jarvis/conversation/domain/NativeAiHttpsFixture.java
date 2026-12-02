package com.jarvis.conversation.domain;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Properties;
import java.util.UUID;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Explicit fixture entry point. Ordinary Maven tests never run it. */
public final class NativeAiHttpsFixture {
    private NativeAiHttpsFixture() {}

    public static void main(String[] args) {
        try {
            run(Path.of(args[0]));
        } catch (Exception | AssertionError failure) {
            // No diagnostic causes, credentials, headers or response bodies cross the process boundary.
            System.err.println("Native HTTPS fixture failed");
            System.exit(1);
        }
    }

    private static void run(Path root) throws Exception {
        var config = new Properties();
        try (var input = Files.newInputStream(root.resolve("fixture.properties"))) {
            config.load(input);
        }
        var origin = URI.create(config.getProperty("origin"));
        requireLoopback(origin);
        var refused = URI.create(config.getProperty("refused"));
        requireLoopback(refused);
        var conversation = UUID.fromString(config.getProperty("conversation"));
        var message = UUID.fromString(config.getProperty("message"));
        var correlation = UUID.fromString(config.getProperty("correlation"));
        var request = new AiGeneration.Request(1, conversation, message, correlation, "synthetic native TLS turn");
        var clientTls = context(root, "valid");
        var client = AiHttpClient.mutualTls(origin, clientTls, Duration.ofSeconds(1));
        var deadline = Duration.ofSeconds(3);
        System.out.println("READY");
        try (var input = new BufferedReader(new InputStreamReader(System.in))) {
            String command;
            while ((command = input.readLine()) != null) {
                switch (command) {
                    case "accepted" -> equalReply(client.generate(request, config.getProperty("accepted"), deadline));
                    case "duplicate" -> equalReply(client.generate(request, config.getProperty("duplicate"), deadline));
                    case "replay" -> expect(AiGeneration.Error.UPSTREAM_DENIED,
                            () -> client.generate(request, config.getProperty("accepted"), deadline));
                    case "wrong-binding" -> expect(AiGeneration.Error.UPSTREAM_DENIED,
                            () -> client.generate(request, config.getProperty("wrongBinding"), deadline));
                    case "invalid-grant" -> expect(AiGeneration.Error.UPSTREAM_DENIED,
                            () -> client.generate(request, "invalid.fixture.grant", deadline));
                    case "wrong-san" -> {
                        var wrong = AiHttpClient.mutualTls(origin, context(root, "wrong-san"), Duration.ofSeconds(1));
                        expect(AiGeneration.Error.UPSTREAM_DENIED,
                                () -> wrong.generate(request, config.getProperty("wrongSan"), deadline));
                    }
                    case "timeout" -> {
                        var slow = new AiGeneration.Request(1, conversation,
                                UUID.fromString(config.getProperty("slowMessage")), correlation, "synthetic slow TLS turn");
                        expect(AiGeneration.Error.UPSTREAM_TIMEOUT, () ->
                                client.generate(slow, config.getProperty("timeout"), Duration.ofMillis(600)));
                    }
                    case "connection-failure" -> {
                        var closed = AiHttpClient.mutualTls(refused, clientTls, Duration.ofSeconds(1));
                        try {
                            closed.generate(request, config.getProperty("duplicate"), deadline);
                            throw new AssertionError();
                        } catch (AiGeneration.BeforeDelivery expected) {
                            // TCP refused before sending a generation request.
                        }
                    }
                    default -> throw new AssertionError();
                }
                System.out.println("PASS " + command);
            }
        }
    }

    private static void requireLoopback(URI uri) {
        if (!"https".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || uri.getPort() < 1) {
            throw new AssertionError();
        }
    }

    private static void equalReply(String text) {
        if (!"synthetic native TLS reply".equals(text)) {
            throw new AssertionError();
        }
    }

    private static void expect(AiGeneration.Error error, Step operation) throws Exception {
        try {
            operation.run();
            throw new AssertionError();
        } catch (AiGeneration.Failure failure) {
            if (failure.code != error) {
                throw new AssertionError();
            }
        }
    }

    private interface Step { void run() throws Exception; }

    private static SSLContext context(Path root, String client) throws Exception {
        var certificates = CertificateFactory.getInstance("X.509");
        Certificate ca;
        Certificate leaf;
        try (var input = Files.newInputStream(root.resolve("ca.pem"))) {
            ca = certificates.generateCertificate(input);
        }
        try (var input = Files.newInputStream(root.resolve(client + ".crt"))) {
            leaf = certificates.generateCertificate(input);
        }
        var pem = Files.readString(root.resolve(client + ".key"));
        var der = Base64.getMimeDecoder().decode(pem.replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", ""));
        var key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        var trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("fixture-ca", ca);
        var identity = KeyStore.getInstance("PKCS12");
        identity.load(null, null);
        var password = new char[0];
        identity.setKeyEntry("fixture-client", key, password, new Certificate[]{leaf, ca});
        var kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(identity, password);
        var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        var context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return context;
    }
}
