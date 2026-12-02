package com.jarvis.automation.task;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;
import com.jarvis.automation.task.Schedules.Schedule;

interface ScheduleStore {
    <T> T transact(Function<Work, T> operation);

    interface Work {
        Schedule reserve(Schedule proposed);
        Schedule due(Instant now);
        Schedule lock(UUID id);
        Tasks.Task task(UUID owner, UUID id);
        void update(Schedule schedule);
        void audit(Schedule schedule, String event, Instant now);
    }
}
