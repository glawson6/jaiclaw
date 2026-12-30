package io.jaiclaw.examples.pricemonitor;

import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.cron.CronService;
import io.jaiclaw.cron.delivery.ChannelCronDeliveryHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers a cron job that checks product prices every hour. When a price drops to or below
 * its target the agent's reply is sent as an SMS to {@code PRICE_ALERT_TO}; quiet hours reply
 * {@value ChannelCronDeliveryHandler#NO_UPDATE} and nothing is sent.
 *
 * <p>{@link CronService} comes from jaiclaw-cron's auto-configuration.
 */
@Configuration
public class PriceCheckCronConfig {

    private static final Logger log = LoggerFactory.getLogger(PriceCheckCronConfig.class);

    @Bean
    ApplicationRunner registerPriceCheckJob(CronService cronService,
                                            @Value("${price-monitor.alert-to:}") String alertTo) {
        return args -> {
            CronJob job = CronJob.builder()
                    .id("price-check")
                    .name("Hourly Price Check")
                    .schedule("0 * * * *")
                    .timezone("UTC")
                    .prompt("Check the current price for each monitored product using the check_price tool. "
                            + "Compare against the target prices. If any product is at or below its "
                            + "target price, reply with a short SMS alert listing the product name, current "
                            + "price, and the savings amount. If no product is at or below its target, reply "
                            + "with exactly " + ChannelCronDeliveryHandler.NO_UPDATE + " and nothing else.")
                    .deliveryChannel("sms")
                    .deliveryTarget(alertTo.isBlank() ? null : alertTo)
                    .enabled(true)
                    .build();
            CronJob added = cronService.addJob(job);
            log.info("Registered price-check cron job (every hour) — next run {}", added.nextRunAt());
        };
    }
}
