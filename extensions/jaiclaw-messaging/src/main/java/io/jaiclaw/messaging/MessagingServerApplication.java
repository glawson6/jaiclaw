package io.jaiclaw.messaging;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import io.jaiclaw.gateway.mcp.transport.server.McpStdioBridge;
import io.jaiclaw.messaging.config.MessagingMcpProperties;
import io.jaiclaw.messaging.mcp.MessagingMcpToolProvider;
import io.jaiclaw.messaging.security.StaticMessagingCallerResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.Arrays;

/**
 * Standalone entry point for the messaging MCP server.
 *
 * <ul>
 *   <li>{@code --stdio} — runs as a stdio MCP server (no web server). stdio carries no
 *       authentication, so tool calls run as the fixed principal configured under
 *       {@code jaiclaw.messaging.stdio.*}; with no principal configured every call is refused.</li>
 *   <li>No flag — runs as a normal Spring Boot web app (HTTP + SSE transport)</li>
 * </ul>
 */
@SpringBootApplication
public class MessagingServerApplication {

    private static final Logger log = LoggerFactory.getLogger(MessagingServerApplication.class);

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--stdio")) {
            runStdio(args);
        } else {
            SpringApplication.run(MessagingServerApplication.class, args);
        }
    }

    private static void runStdio(String[] args) throws Exception {
        SpringApplication app = new SpringApplication(MessagingServerApplication.class);
        app.setWebApplicationType(org.springframework.boot.WebApplicationType.NONE);

        try (ConfigurableApplicationContext ctx = app.run(args)) {
            MessagingMcpToolProvider webProvider = ctx.getBean(MessagingMcpToolProvider.class);
            MessagingMcpProperties properties = ctx.getBean(MessagingMcpProperties.class);
            if (!properties.stdio().configured()) {
                // stderr only — stdout is the JSON-RPC channel.
                log.warn("jaiclaw.messaging.stdio.principal is not set — every stdio tool call will be refused");
            }
            MessagingMcpToolProvider provider = webProvider.withCallerResolver(
                    new StaticMessagingCallerResolver(properties.stdio()));
            ObjectMapper objectMapper = tools.jackson.databind.json.JsonMapper.builder().build();

            McpStdioBridge bridge = new McpStdioBridge(provider, objectMapper);
            bridge.run();
        }
    }
}
