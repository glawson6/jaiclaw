package io.jaiclaw.cron.delivery;

import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.core.model.CronJobResult;

/**
 * SPI called by {@link io.jaiclaw.cron.CronService} after every job run (scheduled or
 * {@code runNow}), with the job as it was when it ran and the run's result.
 *
 * <p>Several handlers may be registered; each is called in order. An exception thrown by a
 * handler is logged and never affects scheduling or the other handlers.
 */
@FunctionalInterface
public interface CronDeliveryHandler {

    void deliver(CronJob job, CronJobResult result);
}
