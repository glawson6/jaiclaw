package io.jaiclaw.cron;

import io.jaiclaw.core.model.CronJob;

import java.util.function.Function;

/**
 * Runs a prompt job and returns the response text. Marker type for the {@code agentRunner}
 * bean the auto-configuration hands to {@link CronJobExecutor}; the default implementation is
 * {@link io.jaiclaw.cron.agent.AgentCronRunner}. Declare your own bean to replace it.
 */
@FunctionalInterface
public interface CronAgentRunner extends Function<CronJob, String> {
}
