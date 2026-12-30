package io.jaiclaw.reminders.autoconfigure;

import io.jaiclaw.calendar.provider.CalendarProvider;
import io.jaiclaw.calendar.provider.ReminderProvider;
import io.jaiclaw.channel.ChannelRegistry;
import io.jaiclaw.cron.CronService;
import io.jaiclaw.cron.autoconfigure.CronAutoConfiguration;
import io.jaiclaw.reminders.delivery.CalendarProviderEventResolver;
import io.jaiclaw.reminders.delivery.PlainTextReminderFormatter;
import io.jaiclaw.reminders.delivery.ReminderDeliveryService;
import io.jaiclaw.reminders.delivery.ReminderEventResolver;
import io.jaiclaw.reminders.delivery.ReminderFormatter;
import io.jaiclaw.reminders.dispatch.ReminderDispatcher;
import io.jaiclaw.reminders.dispatch.ReminderEscalator;
import io.jaiclaw.reminders.jobs.ReminderJobRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/**
 * Reminder client auto-configuration ({@code jaiclaw.reminders.enabled}, default true).
 *
 * <p>The application supplies one {@link ReminderProvider} bean — in-process (jaiclaw-calendar's
 * Redis / in-memory provider) or remote (e.g. a REST client of a calendar server). Beans, each
 * {@code @ConditionalOnMissingBean}:
 * <ul>
 *   <li>{@link ReminderFormatter} — {@link PlainTextReminderFormatter}</li>
 *   <li>{@link ReminderEventResolver} — backed by a {@link CalendarProvider} bean when present</li>
 *   <li>{@link ReminderDeliveryService} — when a {@link ChannelRegistry} exists</li>
 *   <li>{@link ReminderDispatcher} — when a {@link ReminderProvider} exists</li>
 *   <li>{@link ReminderEscalator} — additionally needs {@code jaiclaw.reminders.escalation.enabled=true}</li>
 *   <li>{@link ReminderJobRegistrar} — LLM prompt jobs, when a {@link CronService} exists</li>
 *   <li>{@link ReminderSchedulingLifecycle} — registers all of the above with the {@link CronService}</li>
 * </ul>
 * A WARN at startup explains what is missing when reminders are enabled but cannot be dispatched.
 */
@AutoConfiguration(after = CronAutoConfiguration.class, afterName = {
        "io.jaiclaw.autoconfigure.JaiClawAgentAutoConfiguration",
        "io.jaiclaw.autoconfigure.JaiClawGatewayAutoConfiguration",
        "io.jaiclaw.autoconfigure.JaiClawChannelAutoConfiguration",
        "io.jaiclaw.calendar.config.JaiClawCalendarAutoConfiguration"
})
@ConditionalOnProperty(name = "jaiclaw.reminders.enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ReminderProperties.class)
public class ReminderAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ReminderAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public ReminderFormatter reminderFormatter() {
        return new PlainTextReminderFormatter();
    }

    @Bean
    @ConditionalOnMissingBean
    public ReminderEventResolver reminderEventResolver(ObjectProvider<CalendarProvider> calendarProvider,
                                                       ReminderProperties properties) {
        CalendarProvider calendar = calendarProvider.getIfUnique();
        return calendar != null
                ? new CalendarProviderEventResolver(calendar, properties.providerTimeout())
                : ReminderEventResolver.NONE;
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(ChannelRegistry.class)
    public ReminderDeliveryService reminderDeliveryService(ChannelRegistry channelRegistry,
                                                           ReminderFormatter formatter,
                                                           ReminderProperties properties,
                                                           ReminderEventResolver eventResolver) {
        return new ReminderDeliveryService(channelRegistry, formatter, properties, eventResolver);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean({ReminderProvider.class, ReminderDeliveryService.class})
    public ReminderDispatcher reminderDispatcher(ReminderProvider reminderProvider,
                                                 ReminderDeliveryService deliveryService,
                                                 ReminderProperties properties,
                                                 ObjectProvider<Clock> clock) {
        return new ReminderDispatcher(reminderProvider, deliveryService, properties,
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean({ReminderProvider.class, ReminderDeliveryService.class})
    @ConditionalOnProperty(name = "jaiclaw.reminders.escalation.enabled", havingValue = "true")
    public ReminderEscalator reminderEscalator(ReminderProvider reminderProvider,
                                               ReminderDeliveryService deliveryService,
                                               ReminderProperties properties,
                                               ObjectProvider<Clock> clock) {
        return new ReminderEscalator(reminderProvider, deliveryService, properties,
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(CronService.class)
    public ReminderJobRegistrar reminderJobRegistrar(ReminderProperties properties) {
        return new ReminderJobRegistrar(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(CronService.class)
    public ReminderSchedulingLifecycle reminderSchedulingLifecycle(CronService cronService,
                                                                   ObjectProvider<ReminderDispatcher> dispatcher,
                                                                   ObjectProvider<ReminderEscalator> escalator,
                                                                   ObjectProvider<ReminderJobRegistrar> jobRegistrar) {
        return new ReminderSchedulingLifecycle(cronService, dispatcher.getIfAvailable(),
                escalator.getIfAvailable(), jobRegistrar.getIfAvailable());
    }

    /** Explains at startup why reminders will not be delivered. */
    @Bean
    public SmartInitializingSingleton reminderSetupCheck(ObjectProvider<ReminderProvider> reminderProvider,
                                                         ObjectProvider<ChannelRegistry> channelRegistry,
                                                         ObjectProvider<CronService> cronService,
                                                         ReminderProperties properties) {
        return () -> {
            if (reminderProvider.getIfAvailable() == null) {
                log.warn("jaiclaw.reminders is enabled but there is no ReminderProvider bean — the reminder "
                        + "dispatcher is NOT running. Add jaiclaw-calendar (in-process) or define a ReminderProvider "
                        + "bean (e.g. a REST client of your calendar server), or set jaiclaw.reminders.enabled=false.");
            }
            if (channelRegistry.getIfAvailable() == null) {
                log.warn("jaiclaw.reminders is enabled but there is no ChannelRegistry — reminders cannot be delivered.");
            }
            if (cronService.getIfAvailable() == null) {
                log.warn("jaiclaw.reminders is enabled but there is no CronService (jaiclaw.cron.enabled=false?) — "
                        + "nothing will be scheduled.");
            }
            if (properties.defaultChannels().isEmpty()) {
                log.info("jaiclaw.reminders.default-channels is empty — reminders without their own channels "
                        + "cannot be delivered.");
            }
        };
    }
}
