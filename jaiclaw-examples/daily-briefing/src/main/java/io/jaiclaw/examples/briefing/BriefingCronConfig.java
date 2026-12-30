package io.jaiclaw.examples.briefing;

import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.cron.CronService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers a cron job that generates a daily briefing at 7 AM (New York time) on weekdays.
 * The agent uses WeatherTool and NewsTool to gather data; jaiclaw-cron's
 * {@code ChannelCronDeliveryHandler} sends the digest to Telegram chat
 * {@code BRIEFING_TELEGRAM_CHAT_ID}.
 *
 * <p>{@link CronService} comes from jaiclaw-cron's auto-configuration.
 */
@Configuration
public class BriefingCronConfig {

    private static final Logger log = LoggerFactory.getLogger(BriefingCronConfig.class);

    @Bean
    ApplicationRunner registerBriefingJob(CronService cronService,
                                          @Value("${briefing.delivery-channel:telegram}") String channel,
                                          @Value("${briefing.delivery-target:}") String target) {
        return args -> {
            CronJob job = CronJob.builder()
                    .id("daily-briefing")
                    .name("Daily Morning Briefing")
                    .schedule("0 7 * * MON-FRI")
                    .timezone("America/New_York")
                    .prompt("Generate a morning briefing: get the current weather for New York, "
                            + "then fetch the top 5 tech news headlines. "
                            + "Format as a concise digest with weather first, then news.")
                    .deliveryChannel(channel)
                    .deliveryTarget(target.isBlank() ? null : target)
                    .enabled(true)
                    .build();
            CronJob added = cronService.addJob(job);
            log.info("Registered daily-briefing cron job (7 AM ET, weekdays) — next run {}", added.nextRunAt());
            if (target.isBlank()) {
                log.warn("briefing.delivery-target (BRIEFING_TELEGRAM_CHAT_ID) is not set — "
                        + "the briefing will run but not be delivered");
            }
        };
    }
}
