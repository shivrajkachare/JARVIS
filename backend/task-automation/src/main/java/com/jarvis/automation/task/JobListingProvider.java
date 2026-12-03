package com.jarvis.automation.task;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Offline intake ports. A listing's source identifies provenance, independently of the intake method. */
sealed interface JobListingProvider {
    enum Source { MANUAL, LINKEDIN, NAUKRI }

    record Listing(Source source, String sourceId, String employer, String requisition,
                   String title, List<String> requiredSkills) {
        public Listing {
            Objects.requireNonNull(source);
            sourceId = identifier(sourceId);
            employer = label(employer);
            requisition = identifier(requisition).toLowerCase(Locale.ROOT);
            title = label(title);
            if (requiredSkills == null || requiredSkills.size() > 40) throw invalid();
            requiredSkills = requiredSkills.stream().map(JobListingProvider::skill).sorted().toList();
            if (new HashSet<>(requiredSkills).size() != requiredSkills.size()) throw invalid();
        }
    }

    Listing intake();

    record Manual(Listing listing) implements JobListingProvider {
        public Manual { Objects.requireNonNull(listing); }
        public Listing intake() { return listing; }
    }

    enum External implements JobListingProvider {
        LINKEDIN, NAUKRI;
        public Listing intake() { throw new UnsupportedOperationException("External discovery is disabled"); }
    }

    Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    Pattern SKILL = Pattern.compile("[a-z0-9][a-z0-9 .+#/-]{0,47}");

    private static String identifier(String value) {
        if (value == null || !ID.matcher(value.strip()).matches()) throw invalid();
        return value.strip();
    }

    static String label(String value) {
        if (value == null || value.isBlank() || value.length() > 160
                || value.codePoints().anyMatch(c -> Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                        || c == 0x2028 || c == 0x2029)) throw invalid();
        var normalized = value.replaceAll("\\p{Zs}+", " ").strip();
        if (normalized.isEmpty()) throw invalid();
        return normalized;
    }

    static String skill(String value) {
        String normalized = label(value).toLowerCase(Locale.ROOT);
        if (!SKILL.matcher(normalized).matches()) throw invalid();
        return normalized;
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid listing"); }
}
