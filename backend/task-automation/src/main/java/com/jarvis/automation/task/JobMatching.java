package com.jarvis.automation.task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Private synchronous v2 contract. The nested context reuses the v1 identity and destination binding. */
final class JobMatching {
    record Request(int schemaVersion, JobPreparation.Request context, List<String> preferredSkills, Integer minimumMonths) {
        Request {
            Objects.requireNonNull(context);
            preferredSkills = List.copyOf(preferredSkills);
            if (schemaVersion != 2 || !preferredSkills.equals(JobListingProvider.skills(preferredSkills))
                    || !Collections.disjoint(preferredSkills, context.requiredSkills())) throw invalid();
            months(minimumMonths);
        }

        static Request from(JobOpportunities.Opportunity job, UUID profile, JobPreparation.Kind kind, UUID recipient) {
            return new Request(2, job.request(profile, kind, recipient), job.listing().preferredSkills(), job.listing().minimumMonths());
        }
    }

    enum Experience { NOT_REQUESTED, MISSING_EVIDENCE, BELOW_REQUIREMENT, MEETS_REQUIREMENT }
    record Suggestion(String skill, UUID evidenceId) {}
    record Result(Request request, UUID profileVersion, Map<String, UUID> requiredEvidence,
                  List<String> missingRequired, Map<String, UUID> preferredEvidence, List<String> missingPreferred,
                  Integer verifiedMonths, UUID experienceEvidence, Experience experienceStatus,
                  List<Suggestion> resumeSuggestions, String body) {
        Result {
            Objects.requireNonNull(request);
            Objects.requireNonNull(profileVersion);
            requiredEvidence = Map.copyOf(requiredEvidence);
            preferredEvidence = Map.copyOf(preferredEvidence);
            missingRequired = List.copyOf(missingRequired);
            missingPreferred = List.copyOf(missingPreferred);
            resumeSuggestions = List.copyOf(resumeSuggestions);
            var suggestions = new ArrayList<Suggestion>();
            coverage(request.context().requiredSkills(), requiredEvidence, missingRequired, suggestions);
            coverage(request.preferredSkills(), preferredEvidence, missingPreferred, suggestions);
            months(verifiedMonths);
            if (!suggestions.equals(resumeSuggestions) || (verifiedMonths == null) != (experienceEvidence == null)
                    || request.minimumMonths() == null && verifiedMonths != null
                    || experienceStatus != experience(request.minimumMonths(), verifiedMonths)) throw invalid();
            if (body == null || body.isBlank() || body.length() > 4000 || body.codePoints().anyMatch(c ->
                    Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                    || Character.getType(c) == Character.SURROGATE || c == 0x2028 || c == 0x2029)) throw invalid();
        }
    }

    private static void coverage(List<String> skills, Map<String, UUID> evidence, List<String> missing,
                                 List<Suggestion> suggestions) {
        if (!skills.containsAll(evidence.keySet())
                || !missing.equals(skills.stream().filter(s -> !evidence.containsKey(s)).toList())) throw invalid();
        for (String skill : skills) {
            if (evidence.containsKey(skill)) suggestions.add(new Suggestion(skill, evidence.get(skill)));
        }
    }

    private static Experience experience(Integer minimum, Integer actual) {
        if (minimum == null) return Experience.NOT_REQUESTED;
        if (actual == null) return Experience.MISSING_EVIDENCE;
        return actual < minimum ? Experience.BELOW_REQUIREMENT : Experience.MEETS_REQUIREMENT;
    }

    private static void months(Integer value) {
        if (value != null && (value < 0 || value > 960)) throw invalid();
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid matching contract"); }
    private JobMatching() {}
}
