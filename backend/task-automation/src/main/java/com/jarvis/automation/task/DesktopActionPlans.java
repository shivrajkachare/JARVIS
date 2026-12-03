package com.jarvis.automation.task;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/** Offline action preparation. A plan is not an approval or execution claim. */
final class DesktopActionPlans {
    private static final UUID NOTEPAD = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID WORKSPACE = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID PRIMARY_SCREEN = UUID.fromString("00000000-0000-4000-8000-000000000004");

    record Plan(String operation, UUID target, String parametersDigest, String relativePath) {}

    static Plan prepare(String operation, UUID target, Map<?, ?> parameters) {
        if (operation == null || target == null || parameters == null) throw invalid();
        return switch (operation) {
            case "desktop.application.launch", "desktop.screen.capture" -> {
                UUID expected = operation.equals("desktop.application.launch") ? NOTEPAD : PRIMARY_SCREEN;
                if (!target.equals(expected) || !parameters.isEmpty()) throw invalid();
                yield new Plan(operation, target, digest("{}"), null);
            }
            case "desktop.folder.create", "desktop.file.create-empty" -> {
                if (!target.equals(WORKSPACE) || parameters.size() != 1
                        || !(parameters.get("relativePath") instanceof String path)) throw invalid();
                validatePath(operation, path);
                // The validated ASCII alphabet requires no JSON escaping.
                yield new Plan(operation, target, digest("{\"relativePath\":\"" + path + "\"}"), path);
            }
            default -> throw invalid();
        };
    }

    private static void validatePath(String operation, String path) {
        if (path.isEmpty() || path.length() > 135) throw invalid();
        String[] parts = path.split("/", -1);
        if (parts.length > 4) throw invalid();
        for (int i = 0; i < parts.length; i++) {
            String stem = parts[i];
            if (operation.equals("desktop.file.create-empty") && i == parts.length - 1) {
                if (!stem.endsWith(".txt")) throw invalid();
                stem = stem.substring(0, stem.length() - 4);
            }
            if (!stem.matches("[a-z][a-z0-9_-]{0,31}")
                    || stem.matches("con|prn|aux|nul|(?:com|lpt)[0-9]")) throw invalid();
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Unsupported desktop action parameters");
    }

    private DesktopActionPlans() {}
}
