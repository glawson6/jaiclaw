package io.jaiclaw.core.model;

import java.time.Instant;

/**
 * Definition of a scheduled cron job that runs an agent (or a registered code task) on a schedule.
 *
 * <p>A job is either <em>recurring</em> — {@code schedule} holds a 5-field cron expression — or
 * <em>one-shot</em> — {@code runAt} holds the single instant it should fire. When {@code runAt}
 * is set it takes precedence and {@code schedule} may be null. After a one-shot job runs it is
 * disabled (with {@code lastRunAt} set), or deleted when {@code removeOnComplete} is true.
 *
 * @param deliveryChannel  channel id (e.g. {@code telegram}) that receives the job's response; null = no delivery
 * @param deliveryTarget   peer id on that channel (chat id, e-mail address, ...)
 * @param runAt            fire time of a one-shot job; null for recurring jobs
 * @param removeOnComplete one-shot only: delete the job after it runs instead of disabling it
 */
public record CronJob(
        String id,
        String name,
        String agentId,
        String schedule,
        String timezone,
        String prompt,
        String deliveryChannel,
        String deliveryTarget,
        boolean enabled,
        Instant lastRunAt,
        Instant nextRunAt,
        String tenantId,
        Instant runAt,
        boolean removeOnComplete
) {
    public CronJob {
        if (id == null) id = "";
        if (agentId == null) agentId = "default";
        if (timezone == null) timezone = "UTC";
    }

    /** Backward-compatible constructor without the one-shot fields. */
    public CronJob(String id, String name, String agentId, String schedule, String timezone,
                   String prompt, String deliveryChannel, String deliveryTarget,
                   boolean enabled, Instant lastRunAt, Instant nextRunAt, String tenantId) {
        this(id, name, agentId, schedule, timezone, prompt,
                deliveryChannel, deliveryTarget, enabled, lastRunAt, nextRunAt, tenantId, null, false);
    }

    /** Backward-compatible constructor without tenantId and the one-shot fields. */
    public CronJob(String id, String name, String agentId, String schedule, String timezone,
                   String prompt, String deliveryChannel, String deliveryTarget,
                   boolean enabled, Instant lastRunAt, Instant nextRunAt) {
        this(id, name, agentId, schedule, timezone, prompt,
                deliveryChannel, deliveryTarget, enabled, lastRunAt, nextRunAt, null, null, false);
    }

    /** True when this job fires once at {@link #runAt()} rather than on a cron schedule. */
    public boolean oneShot() {
        return runAt != null;
    }

    public CronJob withId(String newId) {
        return new CronJob(newId, name, agentId, schedule, timezone, prompt,
                deliveryChannel, deliveryTarget, enabled, lastRunAt, nextRunAt, tenantId, runAt, removeOnComplete);
    }

    public CronJob withNextRunAt(Instant next) {
        return new CronJob(id, name, agentId, schedule, timezone, prompt,
                deliveryChannel, deliveryTarget, enabled, lastRunAt, next, tenantId, runAt, removeOnComplete);
    }

    public CronJob withLastRunAt(Instant last) {
        return new CronJob(id, name, agentId, schedule, timezone, prompt,
                deliveryChannel, deliveryTarget, enabled, last, nextRunAt, tenantId, runAt, removeOnComplete);
    }

    public CronJob withEnabled(boolean enabled) {
        return new CronJob(id, name, agentId, schedule, timezone, prompt,
                deliveryChannel, deliveryTarget, enabled, lastRunAt, nextRunAt, tenantId, runAt, removeOnComplete);
    }

    public CronJob withTenantId(String tenantId) {
        return new CronJob(id, name, agentId, schedule, timezone, prompt,
                deliveryChannel, deliveryTarget, enabled, lastRunAt, nextRunAt, tenantId, runAt, removeOnComplete);
    }

    public CronJob withRunAt(Instant runAt) {
        return new CronJob(id, name, agentId, schedule, timezone, prompt,
                deliveryChannel, deliveryTarget, enabled, lastRunAt, nextRunAt, tenantId, runAt, removeOnComplete);
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private String id;
        private String name;
        private String agentId;
        private String schedule;
        private String timezone;
        private String prompt;
        private String deliveryChannel;
        private String deliveryTarget;
        private boolean enabled;
        private Instant lastRunAt;
        private Instant nextRunAt;
        private String tenantId;
        private Instant runAt;
        private boolean removeOnComplete;

        public Builder id(String id) { this.id = id; return this; }
        public Builder name(String name) { this.name = name; return this; }
        public Builder agentId(String agentId) { this.agentId = agentId; return this; }
        public Builder schedule(String schedule) { this.schedule = schedule; return this; }
        public Builder timezone(String timezone) { this.timezone = timezone; return this; }
        public Builder prompt(String prompt) { this.prompt = prompt; return this; }
        public Builder deliveryChannel(String deliveryChannel) { this.deliveryChannel = deliveryChannel; return this; }
        public Builder deliveryTarget(String deliveryTarget) { this.deliveryTarget = deliveryTarget; return this; }
        public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
        public Builder lastRunAt(Instant lastRunAt) { this.lastRunAt = lastRunAt; return this; }
        public Builder nextRunAt(Instant nextRunAt) { this.nextRunAt = nextRunAt; return this; }
        public Builder tenantId(String tenantId) { this.tenantId = tenantId; return this; }
        /** Makes this a one-shot job firing once at {@code runAt}. */
        public Builder runAt(Instant runAt) { this.runAt = runAt; return this; }
        public Builder removeOnComplete(boolean removeOnComplete) { this.removeOnComplete = removeOnComplete; return this; }

        public CronJob build() {
            return new CronJob(id, name, agentId, schedule, timezone, prompt,
                    deliveryChannel, deliveryTarget, enabled, lastRunAt, nextRunAt, tenantId,
                    runAt, removeOnComplete);
        }
    }
}
