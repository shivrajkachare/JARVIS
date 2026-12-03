package com.jarvis.automation.task;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NaukriProfilesTest {
    private static NaukriProfiles.Employment job(String start, String end, boolean relevant) {
        return new NaukriProfiles.Employment("Sample employer", "Sample developer", LocalDate.parse(start),
                end == null ? null : LocalDate.parse(end), relevant, UUID.randomUUID());
    }

    @Test void countsOverlappingEmploymentOnceAndSeparatesRelevantExperience() {
        var jobs = List.of(job("2024-01-01", "2024-01-10", false), job("2024-01-05", "2024-01-15", true),
                job("2024-01-20", null, true), job("2025-01-01", null, true));
        assertEquals(new NaukriProfiles.Experience(17, 13), NaukriProfiles.experience(jobs, LocalDate.parse("2024-01-21")));
        assertEquals(new NaukriProfiles.Experience(18, 14), NaukriProfiles.experience(jobs, LocalDate.parse("2024-01-22")));
    }

    @Test void excludesFutureEmploymentAndRejectsInvalidDates() {
        assertEquals(new NaukriProfiles.Experience(0, 0), NaukriProfiles.experience(List.of(job("2025-01-01", null, true)), LocalDate.parse("2024-01-01")));
        assertThrows(Tasks.Failure.class, () -> job("2024-01-10", "2024-01-01", true));
    }
}
