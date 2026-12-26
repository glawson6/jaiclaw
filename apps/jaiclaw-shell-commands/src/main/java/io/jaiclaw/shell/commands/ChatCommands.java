package io.jaiclaw.shell.commands;

import io.jaiclaw.agent.AgentRuntime;
import io.jaiclaw.agent.AgentRuntimeContext;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.config.JaiClawProperties;
import io.jaiclaw.core.model.AssistantMessage;
import io.jaiclaw.core.model.Message;
import io.jaiclaw.core.model.Session;
import io.jaiclaw.core.model.UserMessage;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.annotation.Command;
import org.springframework.stereotype.Component;
import org.springframework.shell.core.command.annotation.Option;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

@Component
public class ChatCommands {

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final int MESSAGE_TRUNCATE_LENGTH = 120;
    static final String EMPTY_MESSAGE_USAGE = "Nothing to send. Usage: chat --message \"your message\"";

    private final ObjectProvider<AgentRuntime> agentRuntimeProvider;
    private final SessionManager sessionManager;
    private final JaiClawProperties properties;
    private String currentSessionKey = "default";

    public ChatCommands(ObjectProvider<AgentRuntime> agentRuntimeProvider, SessionManager sessionManager,
                        JaiClawProperties properties) {
        this.agentRuntimeProvider = agentRuntimeProvider;
        this.sessionManager = sessionManager;
        this.properties = properties;
    }

    @Command(name = "chat", description = "Send a message to the agent")
    public String chat(@Option(longName = "message", description = "Your message", required = true) String message) {
        if (message == null || message.isBlank()) {
            return EMPTY_MESSAGE_USAGE;
        }
        AgentRuntime agentRuntime = agentRuntimeProvider.getIfAvailable();
        if (agentRuntime == null) {
            return "No LLM configured. Set ANTHROPIC_API_KEY, OPENAI_API_KEY, GEMINI_API_KEY, configure AWS Bedrock, or enable Ollama.";
        }

        var agentId = properties.agent().defaultAgent();
        var session = sessionManager.getOrCreate(currentSessionKey, agentId);
        var context = new AgentRuntimeContext(agentId, currentSessionKey, session);

        try {
            var response = agentRuntime.run(message, context).join();
            return response.content();
        } catch (Exception e) {
            return "Error: " + e.getMessage();
        }
    }

    @Command(name = "new-session", description = "Start a new chat session")
    public String newSession() {
        sessionManager.reset(currentSessionKey);
        currentSessionKey = "session-" + System.currentTimeMillis();
        return "New session started: " + currentSessionKey;
    }

    @Command(name = "sessions", description = "List all chat sessions")
    public String sessions() {
        var allSessions = sessionManager.listSessions();
        if (allSessions.isEmpty()) {
            return "No active sessions.";
        }
        var sb = new StringBuilder();
        sb.append("%-3s %-30s %-10s %-6s %s%n".formatted("", "SESSION KEY", "STATE", "MSGS", "LAST ACTIVE"));
        sb.append("─".repeat(75)).append('\n');
        for (var session : allSessions) {
            String marker = session.sessionKey().equals(currentSessionKey) ? " * " : "   ";
            sb.append("%-3s %-30s %-10s %-6d %s%n".formatted(
                    marker,
                    truncate(session.sessionKey(), 30),
                    session.state().name(),
                    session.messages().size(),
                    TIME_FMT.format(session.lastActiveAt())
            ));
        }
        return sb.toString();
    }

    @Command(name = "session-history", description = "Show messages in a session")
    public String sessionHistory(
            @Option(defaultValue = "") String sessionKey) {
        var key = sessionKey.isBlank() ? currentSessionKey : sessionKey;
        var sessionOpt = sessionManager.get(key);
        if (sessionOpt.isEmpty()) {
            return "Session not found: " + key;
        }
        var session = sessionOpt.get();
        var messages = session.messages();
        if (messages.isEmpty()) {
            return "No messages in session: " + key;
        }
        var sb = new StringBuilder("Session: %s (%d messages)%n%n".formatted(key, messages.size()));
        for (var msg : messages) {
            String role = formatRole(msg);
            String content = truncate(msg.content(), MESSAGE_TRUNCATE_LENGTH);
            sb.append("[%s] %s  %s%n".formatted(role, TIME_FMT.format(msg.timestamp()), content));
        }
        return sb.toString();
    }

    String getCurrentSessionKey() {
        return currentSessionKey;
    }

    private static String formatRole(Message msg) {
        return switch (msg) {
            case UserMessage u -> "USER";
            case AssistantMessage a -> "ASSISTANT";
            default -> msg.getClass().getSimpleName().replace("Message", "").toUpperCase();
        };
    }

    private static String truncate(String text, int maxLen) {
        if (text == null) return "";
        String oneLine = text.replace('\n', ' ');
        if (oneLine.length() <= maxLen) return oneLine;
        return oneLine.substring(0, maxLen - 3) + "...";
    }
}
