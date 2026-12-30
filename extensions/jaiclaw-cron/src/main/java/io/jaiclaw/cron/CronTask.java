package io.jaiclaw.cron;

import io.jaiclaw.core.model.CronJob;

/**
 * Code to run on a cron schedule instead of an LLM prompt — a "task job".
 *
 * <p>Register with {@link CronService#addTask(CronJob, CronTask)}. Task jobs share the normal
 * scheduling, history, emergency-stop and delivery path, but the handler is held in memory and
 * the job is <b>not</b> written to the {@link CronJobStore}: register it again on every startup
 * (for example from an {@code ApplicationRunner}).
 *
 * <p>The returned text becomes {@code CronJobResult.Success.agentResponse()} and is handed to the
 * {@link io.jaiclaw.cron.delivery.CronDeliveryHandler}s; return {@code null}, a blank string or
 * {@link io.jaiclaw.cron.delivery.ChannelCronDeliveryHandler#NO_UPDATE} to deliver nothing.
 * A thrown exception produces a {@code CronJobResult.Failure}.
 */
@FunctionalInterface
public interface CronTask {

    String run(CronJob job) throws Exception;
}
