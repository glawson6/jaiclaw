package io.jaiclaw.reminders.autoconfigure;

import io.jaiclaw.cron.CronService;
import io.jaiclaw.reminders.dispatch.ReminderDispatcher;
import io.jaiclaw.reminders.dispatch.ReminderEscalator;
import io.jaiclaw.reminders.jobs.ReminderJobRegistrar;
import org.springframework.context.SmartLifecycle;

/**
 * Registers the reminder task jobs (dispatcher, escalation) and the LLM prompt jobs with the
 * {@link CronService} when the context starts. Runs in a phase just before the cron service's own
 * lifecycle, so everything is in place when the scheduler starts. Task jobs live in memory only
 * and are registered again on each start; prompt jobs are upserted by stable id.
 *
 * <p>An invalid cron expression in {@code jaiclaw.reminders.*} fails the startup
 * ({@link IllegalArgumentException} from {@code CronService}).
 */
public class ReminderSchedulingLifecycle implements SmartLifecycle {

    private final CronService cronService;
    private final ReminderDispatcher dispatcher;
    private final ReminderEscalator escalator;
    private final ReminderJobRegistrar jobRegistrar;
    private volatile boolean running;

    /** Any of the three may be null (not configured). */
    public ReminderSchedulingLifecycle(CronService cronService, ReminderDispatcher dispatcher,
                                       ReminderEscalator escalator, ReminderJobRegistrar jobRegistrar) {
        this.cronService = cronService;
        this.dispatcher = dispatcher;
        this.escalator = escalator;
        this.jobRegistrar = jobRegistrar;
    }

    @Override
    public void start() {
        if (dispatcher != null) dispatcher.register(cronService);
        if (escalator != null) escalator.register(cronService);
        if (jobRegistrar != null) jobRegistrar.register(cronService);
        running = true;
    }

    @Override
    public void stop() {
        if (dispatcher != null) cronService.removeJob(ReminderDispatcher.JOB_ID);
        if (escalator != null) cronService.removeJob(ReminderEscalator.JOB_ID);
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // CronServiceLifecycle runs at Integer.MAX_VALUE - 100; register just before it.
        return Integer.MAX_VALUE - 200;
    }
}
