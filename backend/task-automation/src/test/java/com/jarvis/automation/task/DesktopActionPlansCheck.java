package com.jarvis.automation.task;

import java.util.Map;
import java.util.UUID;

/** Standalone JDK 21 check; no Spring, database or Kafka required. */
public final class DesktopActionPlansCheck {
    private static final UUID APP = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID ROOT = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID SCREEN = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static int checks;

    private static void valid(String operation, UUID target, Map<?, ?> parameters, String digest) {
        var plan = DesktopActionPlans.prepare(operation, target, parameters);
        if (!operation.equals(plan.operation()) || !target.equals(plan.target())
                || !digest.equals(plan.parametersDigest())
                || !java.util.Objects.equals(parameters.get("relativePath"), plan.relativePath())) {
            throw new AssertionError("candidate mismatch");
        }
        checks++;
    }

    private static void refused(String operation, UUID target, Map<?, ?> parameters) {
        try {
            DesktopActionPlans.prepare(operation, target, parameters);
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError("invalid candidate accepted");
    }

    public static void main(String[] args) {
        String empty = "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a";
        valid("desktop.application.launch", APP, Map.of(), empty);
        valid("desktop.screen.capture", SCREEN, Map.of(), empty);
        valid("desktop.folder.create", ROOT, Map.of("relativePath", "notes"),
                "ef091b2ecc0e7ad4e2376e823007aac75a07c88a80ac633f3e2ac1c738210951");
        valid("desktop.file.create-empty", ROOT, Map.of("relativePath", "notes/report.txt"),
                "9d6aba09de5bd183de027ccbd0365996a9f2f11ac60fe76c490fad82948e46d4");
        for (String path : new String[]{"../bad.txt", "C:/bad.txt", "con.txt", "notes\\bad.txt",
                "a/b/c/d/e.txt", "a.txt:stream", "a//b.txt", "a.txt/", "A.txt", "a.exe"}) {
            refused("desktop.file.create-empty", ROOT, Map.of("relativePath", path));
        }
        refused("desktop.application.launch", ROOT, Map.of());
        refused("desktop.application.launch", APP, Map.of("path", "cmd.exe"));
        refused("desktop.screen.capture", SCREEN, Map.of("upload", true));
        refused("desktop.file.create-empty", ROOT, Map.of("relativePath", "a.txt", "overwrite", true));
        refused("desktop.file.create-empty", ROOT, Map.of("relativePath", 1));
        refused("desktop.file.delete", ROOT, Map.of());
        refused(null, ROOT, Map.of());
        refused("desktop.screen.capture", null, Map.of());
        refused("desktop.screen.capture", SCREEN, null);
        System.out.println("JAVA_DESKTOP_PLAN_CHECKS=" + checks);
    }
}
