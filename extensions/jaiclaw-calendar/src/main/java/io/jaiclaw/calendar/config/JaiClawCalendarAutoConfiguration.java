package io.jaiclaw.calendar.config;

import tools.jackson.databind.ObjectMapper;
import io.jaiclaw.calendar.mcp.CalendarMcpToolProvider;
import io.jaiclaw.calendar.provider.CalendarProvider;
import io.jaiclaw.calendar.provider.InMemoryCalendarProvider;
import io.jaiclaw.calendar.provider.InMemoryReminderProvider;
import io.jaiclaw.calendar.provider.RedisCalendarProvider;
import io.jaiclaw.calendar.provider.RedisReminderProvider;
import io.jaiclaw.calendar.provider.ReminderProvider;
import io.jaiclaw.calendar.service.CalendarService;
import io.jaiclaw.calendar.service.ReminderService;
import io.jaiclaw.calendar.tool.CalendarTools;
import io.jaiclaw.calendar.tool.ReminderTools;
import io.jaiclaw.calendar.util.CalendarEventValidator;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.tools.ToolRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.time.Clock;

@AutoConfiguration
@AutoConfigureAfter(name = "io.jaiclaw.autoconfigure.JaiClawAgentAutoConfiguration")
@ConditionalOnProperty(name = "jaiclaw.calendar.enabled", havingValue = "true", matchIfMissing = false)
public class JaiClawCalendarAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(JaiClawCalendarAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public CalendarProperties calendarProperties(Environment environment) {
        return Binder.get(environment)
                .bind("jaiclaw.calendar", CalendarProperties.class)
                .orElse(CalendarProperties.defaults());
    }

    @Bean
    @ConditionalOnMissingBean
    public CalendarEventValidator calendarEventValidator(CalendarProperties properties) {
        return new CalendarEventValidator(properties);
    }

    @Bean
    @ConditionalOnProperty(name = "jaiclaw.calendar.provider", havingValue = "redis")
    @ConditionalOnBean(ReactiveStringRedisTemplate.class)
    public CalendarProvider redisCalendarProvider(
            ReactiveStringRedisTemplate redisTemplate,
            CalendarEventValidator eventValidator) {
        ObjectMapper objectMapper = CalendarTools.createObjectMapper();
        RedisCalendarProvider provider = new RedisCalendarProvider(redisTemplate, objectMapper, eventValidator);
        log.info("Calendar provider initialized: {}", provider.getProviderName());
        return provider;
    }

    @Bean
    @ConditionalOnMissingBean(CalendarProvider.class)
    public CalendarProvider calendarProvider(CalendarProperties properties, TenantGuard tenantGuard) {
        InMemoryCalendarProvider provider = new InMemoryCalendarProvider();
        provider.setTenantGuard(tenantGuard);
        if ("in-memory".equals(properties.provider())) {
            provider.initialize();
        }
        log.info("Calendar provider initialized: {}", provider.getProviderName());
        return provider;
    }

    @Bean
    @ConditionalOnProperty(name = "jaiclaw.calendar.provider", havingValue = "redis")
    @ConditionalOnBean(ReactiveStringRedisTemplate.class)
    public ReminderProvider redisReminderProvider(ReactiveStringRedisTemplate redisTemplate) {
        RedisReminderProvider provider = new RedisReminderProvider(redisTemplate, CalendarTools.createObjectMapper());
        log.info("Reminder provider initialized: {}", provider.getProviderName());
        return provider;
    }

    @Bean
    @ConditionalOnMissingBean(ReminderProvider.class)
    public ReminderProvider reminderProvider() {
        InMemoryReminderProvider provider = new InMemoryReminderProvider();
        log.info("Reminder provider initialized: {}", provider.getProviderName());
        return provider;
    }

    @Bean
    @ConditionalOnMissingBean
    public ReminderService reminderService(ReminderProvider reminderProvider, CalendarProvider calendarProvider,
                                           CalendarProperties properties) {
        return new ReminderService(reminderProvider, calendarProvider, properties.defaultCalendarName(),
                Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean
    public CalendarService calendarService(CalendarProvider calendarProvider, ReminderService reminderService) {
        return new CalendarService(calendarProvider, reminderService);
    }

    @Bean
    @ConditionalOnBean(ToolRegistry.class)
    public CalendarToolsRegistrar calendarToolsRegistrar(
            ToolRegistry toolRegistry, CalendarService calendarService,
            CalendarProperties properties, CalendarEventValidator validator,
            CalendarMcpToolProvider calendarMcpToolProvider) {
        log.info("Registering Calendar and Reminder tools into ToolRegistry");
        ObjectMapper objectMapper = CalendarTools.createObjectMapper();
        CalendarTools.registerAll(toolRegistry, calendarService, properties, objectMapper, validator);
        ReminderTools.registerAll(toolRegistry, calendarMcpToolProvider);
        return new CalendarToolsRegistrar();
    }

    @Bean
    @ConditionalOnMissingBean
    public CalendarMcpToolProvider calendarMcpToolProvider(
            CalendarService calendarService, ReminderService reminderService,
            CalendarProperties properties, CalendarEventValidator validator) {
        ObjectMapper objectMapper = CalendarTools.createObjectMapper();
        return new CalendarMcpToolProvider(calendarService, reminderService, properties, validator, objectMapper);
    }

    public static class CalendarToolsRegistrar {}
}
