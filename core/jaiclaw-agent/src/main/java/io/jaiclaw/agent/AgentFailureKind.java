package io.jaiclaw.agent;

import io.jaiclaw.config.ErrorMessages;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Why an agent run failed, as far as the user-facing reply is concerned.
 *
 * <p>A failed run never shows the exception message to the user: the reply is the configured
 * {@link ErrorMessages} sentence for the kind, and the kind travels as
 * {@code metadata.error} on the {@code AssistantMessage} ({@link #wireValue()}) so callers can
 * tell a failure from an answer without reading the text.
 *
 * <p>The kind is decided from exception <em>types</em> in the cause chain — never from message
 * text. Types are matched by class name so this module needs no dependency on any model
 * provider SDK.
 */
public enum AgentFailureKind {

    /** The model provider failed: authentication, quota, rate limit, outage, transport. */
    PROVIDER("provider"),

    /** Anything else: a JaiClaw or tool failure while running the agent. */
    GENERAL("general");

    /**
     * Exact class names (checked against every class in each cause's hierarchy) that mean the
     * provider failed. Spring AI's retry exceptions cover every Spring AI provider client; the
     * Spring web-client exceptions cover the REST-based clients.
     */
    private static final Set<String> PROVIDER_CLASS_NAMES = Set.of(
            "org.springframework.ai.retry.NonTransientAiException",
            "org.springframework.ai.retry.TransientAiException",
            "org.springframework.web.client.RestClientException",
            "org.springframework.web.reactive.function.client.WebClientException");

    /** Package prefixes of provider SDK exception hierarchies. */
    private static final List<String> PROVIDER_PACKAGE_PREFIXES = List.of(
            "com.openai.errors.",
            "com.anthropic.errors.",
            "com.google.genai.errors.",
            "software.amazon.awssdk.services.bedrockruntime.model.",
            "dev.langchain4j.exception.");

    private final String wireValue;

    AgentFailureKind(String wireValue) {
        this.wireValue = wireValue;
    }

    /** The value carried in {@code metadata.error} and in {@code /api/chat}'s {@code error} field. */
    public String wireValue() {
        return wireValue;
    }

    /** The configured user-facing sentence for this kind. */
    public String userMessage(ErrorMessages messages) {
        ErrorMessages effective = messages != null ? messages : ErrorMessages.DEFAULT;
        String text = this == PROVIDER ? effective.providerError() : effective.generalError();
        if (text == null || text.isBlank()) {
            text = this == PROVIDER ? ErrorMessages.DEFAULT.providerError() : ErrorMessages.DEFAULT.generalError();
        }
        return text;
    }

    /** Classifies a failure by the types in its cause chain. */
    public static AgentFailureKind classify(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = failure; t != null && seen.add(t); t = t.getCause()) {
            for (Class<?> type = t.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                String name = type.getName();
                if (PROVIDER_CLASS_NAMES.contains(name)) {
                    return PROVIDER;
                }
                for (String prefix : PROVIDER_PACKAGE_PREFIXES) {
                    if (name.startsWith(prefix)) {
                        return PROVIDER;
                    }
                }
            }
        }
        return GENERAL;
    }
}
