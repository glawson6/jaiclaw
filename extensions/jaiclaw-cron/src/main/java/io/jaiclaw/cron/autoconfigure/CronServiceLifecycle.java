package io.jaiclaw.cron.autoconfigure;

import io.jaiclaw.cron.CronService;
import org.springframework.context.SmartLifecycle;

/**
 * Starts the {@link CronService} after the context is refreshed and stops it on shutdown.
 * {@code CronService.start()/stop()} are idempotent, so another lifecycle (such as
 * jaiclaw-cron-manager's) may also drive the same service.
 */
public class CronServiceLifecycle implements SmartLifecycle {

    private final CronService cronService;
    private volatile boolean running;

    public CronServiceLifecycle(CronService cronService) {
        this.cronService = cronService;
    }

    @Override
    public void start() {
        cronService.start();
        running = true;
    }

    @Override
    public void stop() {
        cronService.stop();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // Start after the default phase (channels, gateway) so delivery targets exist; stop first.
        return Integer.MAX_VALUE - 100;
    }
}
