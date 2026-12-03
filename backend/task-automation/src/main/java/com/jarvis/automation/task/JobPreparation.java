package com.jarvis.automation.task;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Version 1 input and output of AI Intelligence preparation. Both are private review material. */
final class JobPreparation {
    enum Kind { APPLICATION, RECRUITER_MESSAGE, REFERRAL_REQUEST }

    record Request(int schemaVersion, UUID opportunityId, long revision, UUID profileId, Kind kind,
                   UUID recipientId, String employer, String title, List<String> requiredSkills) {
        Request {
            if (schemaVersion != 1 || revision < 1 || revision > 9_007_199_254_740_991L
                    || (kind == Kind.APPLICATION) != (recipientId == null)) throw invalid();
            Objects.requireNonNull(kind);
            Objects.requireNonNull(opportunityId);
            Objects.requireNonNull(profileId);
            employer = JobListingProvider.label(employer);
            title = JobListingProvider.label(title);
            requiredSkills = List.copyOf(requiredSkills);
            if (requiredSkills.size() > 40 || !requiredSkills.equals(requiredSkills.stream()
                    .map(JobListingProvider::skill).distinct().sorted().toList())) throw invalid();
        }
    }

    record Draft(Request request, UUID profileVersion, Map<String, UUID> evidenceBySkill,
                 List<String> missingSkills, String body) {
        Draft {
            Objects.requireNonNull(request);
            Objects.requireNonNull(profileVersion);
            evidenceBySkill = Map.copyOf(evidenceBySkill);
            missingSkills = List.copyOf(missingSkills);
            if (body == null || body.isBlank() || body.length() > 4000
                    || body.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE)
                    || !new HashSet<>(request.requiredSkills()).containsAll(evidenceBySkill.keySet())) throw invalid();
            var matched = evidenceBySkill.keySet();
            if (!missingSkills.equals(request.requiredSkills().stream().filter(s -> !matched.contains(s)).toList())) {
                throw invalid();
            }
        }

        // Bind the displayed text, destination, evidence snapshot and exact opportunity revision to local review.
        Tasks.Create review(Instant expiresAt) {
            var material = new StringBuilder("job-draft-v1|").append(request.opportunityId()).append('|')
                    .append(request.revision()).append('|').append(request.profileId()).append('|').append(profileVersion)
                    .append('|').append(request.kind()).append('|').append(request.recipientId()).append('|')
                    .append(Tasks.digest(request.employer())).append('|').append(Tasks.digest(request.title()));
            for (String skill : request.requiredSkills()) {
                material.append('|').append(skill).append('=').append(evidenceBySkill.get(skill));
            }
            material.append('|').append(Tasks.digest(body));
            return new Tasks.Create(new Tasks.Action("jobs.draft.review", request.opportunityId(),
                    Tasks.digest(material.toString())), expiresAt);
        }
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid job preparation"); }
    private JobPreparation() {}
}
