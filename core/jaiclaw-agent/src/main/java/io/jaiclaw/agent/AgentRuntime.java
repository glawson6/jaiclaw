package io.jaiclaw.agent;

import io.jaiclaw.agent.delegate.AgentLoopDelegate;
import io.jaiclaw.agent.delegate.AgentLoopDelegateContext;
import io.jaiclaw.agent.delegate.AgentLoopDelegateRegistry;
import io.jaiclaw.agent.delegate.AgentLoopDelegateResult;
import io.jaiclaw.agent.loop.ExplicitToolLoop;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.agent.tenant.TenantAgentExecutionContext;
import io.jaiclaw.agent.tenant.TenantAgentRuntimeFactory;
import io.jaiclaw.config.AgentProperties;
import io.jaiclaw.config.CompositeToolProfileRegistry;
import io.jaiclaw.config.TenantAgentConfig;
import io.jaiclaw.core.agent.*;
import io.jaiclaw.core.hook.event.AgentEndedEvent;
import io.jaiclaw.core.hook.event.AgentStartedEvent;
import io.jaiclaw.core.hook.event.BeforePromptBuildEvent;
import io.jaiclaw.core.hook.event.HookEvent;
import io.jaiclaw.core.hook.event.LlmInputEvent;
import io.jaiclaw.core.hook.event.LlmOutputEvent;
import io.jaiclaw.core.model.AssistantMessage;
import io.jaiclaw.core.model.MediaAttachment;
import io.jaiclaw.core.model.TokenUsage;
import io.jaiclaw.core.model.UserMessage;
import io.jaiclaw.core.skill.SkillDefinition;
import io.jaiclaw.core.tool.CompositeToolProfile;
import io.jaiclaw.core.tool.ToolCallback;
import io.jaiclaw.core.tool.ToolContext;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.tools.ToolRegistry;
import io.jaiclaw.tools.bridge.SpringAiToolBridge;
import io.jaiclaw.tools.bridge.embabel.AgentOrchestrationPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import reactor.core.publisher.Flux;

import io.jaiclaw.core.tenant.TenantContextPropagator;
import io.jaiclaw.core.tenant.TenantGuard;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * Agent runtime — orchestrates the full execution lifecycle from user input to assistant response.
 * Integrates compaction, hooks, memory, tool bridging, and streaming via SPI interfaces.
 *
 * <p>Tools are resolved lazily from the {@link ToolRegistry} on each {@code run()} call,
 * allowing modules to register tools after construction.
 */
public class AgentRuntime {

    private static final Logger log = LoggerFactory.getLogger(AgentRuntime.class);

    /**
     * {@link ToolContext#contextData()} key under which the active
     * {@link AgentRuntimeContext} is published, so tools that spawn child runs
     * can inherit tenant, profile and delegation depth from their caller.
     */
    public static final String AGENT_RUNTIME_CONTEXT_KEY = "jaiclaw.agent.runtimeContext";

    /**
     * Reply returned, without calling the model or touching the session, when a
     * run receives no text and no media.
     */
    public static final String EMPTY_INPUT_REPLY =
            "I didn't receive any text. Send a message, or add a caption to the file.";

    /**
     * Per-session record of deferred tools surfaced by {@code tool_search}.
     * Null when Tool Search is disabled, which is the default.
     */
    private io.jaiclaw.tools.search.SessionToolDiscoveries sessionToolDiscoveries;

    /**
     * {@code AssistantMessage.metadata} key set on the reply of a failed run; its value is
     * {@link AgentFailureKind#wireValue()} ({@code "provider"} or {@code "general"}).
     */
    public static final String ERROR_METADATA_KEY = "error";

    /**
     * User-facing sentences for failed runs on the singleton (non-tenant) path; a tenant's
     * own {@code error-messages} win when the run has a tenant config.
     */
    private io.jaiclaw.config.ErrorMessages errorMessages = io.jaiclaw.config.ErrorMessages.DEFAULT;
    private static final Executor AGENT_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "agent-worker");
        t.setDaemon(true);
        return t;
    });

    private final SessionManager sessionManager;
    private final ChatClient.Builder chatClientBuilder;
    private final ToolRegistry toolRegistry;
    private final List<SkillDefinition> skills;
    private final Map<String, CompletableFuture<?>> activeTasks = new ConcurrentHashMap<>();

    // Optional SPI collaborators (all nullable)
    private final ChatModel chatModel;
    private final ToolLoopConfig toolLoopConfig;
    private final ContextCompactor compactor;
    private final AgentHookDispatcher hooks;
    private final MemoryProvider memoryProvider;
    private final ToolApprovalHandler approvalHandler;
    private final AgentOrchestrationPort orchestrationPort;
    private final String defaultAdditionalInstructions;
    private final boolean replaceSystemPrompt;

    // Deployment-time tool policy from YAML (profile + allow/deny)
    private final AgentProperties.ToolPolicyConfig defaultToolPolicy;

    // Composite tool profiles (nullable — null means no composite profiles defined)
    private final CompositeToolProfileRegistry compositeProfileRegistry;

    // Per-tenant support (nullable — null means singleton path)
    private final TenantAgentRuntimeFactory tenantRuntimeFactory;
    private final AgentLoopDelegateRegistry delegateRegistry;
    private final TenantGuard tenantGuard;

    public static Builder builder() { return new Builder(); }

    /**
     * Full constructor with all SPI collaborators, per-tenant support, and composite profiles.
     */
    public AgentRuntime(
            SessionManager sessionManager,
            ChatClient.Builder chatClientBuilder,
            ToolRegistry toolRegistry,
            List<SkillDefinition> skills,
            ChatModel chatModel,
            ToolLoopConfig toolLoopConfig,
            ContextCompactor compactor,
            AgentHookDispatcher hooks,
            MemoryProvider memoryProvider,
            ToolApprovalHandler approvalHandler,
            AgentOrchestrationPort orchestrationPort,
            TenantAgentRuntimeFactory tenantRuntimeFactory,
            AgentLoopDelegateRegistry delegateRegistry,
            TenantGuard tenantGuard,
            String defaultAdditionalInstructions,
            boolean replaceSystemPrompt,
            AgentProperties.ToolPolicyConfig defaultToolPolicy,
            CompositeToolProfileRegistry compositeProfileRegistry) {
        this.sessionManager = sessionManager;
        this.chatClientBuilder = chatClientBuilder;
        this.toolRegistry = toolRegistry;
        this.skills = skills;
        this.chatModel = chatModel;
        this.toolLoopConfig = toolLoopConfig != null ? toolLoopConfig : ToolLoopConfig.DEFAULT;
        this.compactor = compactor;
        this.hooks = hooks;
        this.memoryProvider = memoryProvider;
        this.approvalHandler = approvalHandler;
        this.orchestrationPort = orchestrationPort;
        this.tenantRuntimeFactory = tenantRuntimeFactory;
        this.delegateRegistry = delegateRegistry;
        this.tenantGuard = tenantGuard;
        this.defaultAdditionalInstructions = defaultAdditionalInstructions != null ? defaultAdditionalInstructions : "";
        this.replaceSystemPrompt = replaceSystemPrompt;
        this.defaultToolPolicy = defaultToolPolicy != null ? defaultToolPolicy : AgentProperties.ToolPolicyConfig.DEFAULT;
        this.compositeProfileRegistry = compositeProfileRegistry;
        warnOnInertApprovalConfig();
    }

    /**
     * Warns when approval controls are configured but cannot take effect.
     *
     * <p>Approval gating is implemented by {@link ExplicitToolLoop} only. In
     * {@code SPRING_AI} mode Spring AI executes tool calls inside its own loop and
     * never consults {@link ToolApprovalHandler} or {@link ToolLoopConfig#approvalFloors()},
     * so an operator who configures a {@code PROMPT_ALWAYS} floor there gets no gate
     * and no error. A silent no-op on a security control is worth a startup WARN:
     * the failure is invisible until someone tests it, and the natural assumption is
     * that a configured floor is enforced.
     */
    private void warnOnInertApprovalConfig() {
        boolean approvalConfigured = this.toolLoopConfig.requireApproval()
                || this.toolLoopConfig.approvalFloors().values().stream()
                        .anyMatch(f -> f != ApprovalFloor.NONE);

        // Auto-approve disables a security control deployment-wide. Announce it
        // whether or not anything else is configured — a silent bypass is how
        // fail-open settings survive review. DENY floors are exempt, so say so
        // rather than leaving the operator to wonder.
        if (this.toolLoopConfig.autoApprove()) {
            long denyFloors = this.toolLoopConfig.approvalFloors().values().stream()
                    .filter(f -> f == ApprovalFloor.DENY).count();
            log.warn("Tool approval is AUTO-APPROVED for this agent "
                            + "(approval.auto-approve=true) — every tool runs without human "
                            + "confirmation. {} DENY floor(s) remain enforced. Unset "
                            + "auto-approve to restore interactive approval.",
                    denyFloors);
            return;
        }

        if (!approvalConfigured) {
            return;
        }
        if (this.toolLoopConfig.mode() != ToolLoopConfig.Mode.EXPLICIT) {
            log.warn("Approval controls are configured (requireApproval={}, floors={}) but tool-loop mode is {} — "
                            + "approval gating is only enforced by the explicit loop, so these settings have NO effect. "
                            + "Set jaiclaw.agent.agents.<name>.tool-loop.mode=explicit to enforce them.",
                    this.toolLoopConfig.requireApproval(), this.toolLoopConfig.approvalFloors(),
                    this.toolLoopConfig.mode());
        } else if (this.approvalHandler == null) {
            log.warn("Approval controls are configured (requireApproval={}, floors={}) but no ToolApprovalHandler "
                            + "bean is registered — affected tool calls will be DENIED. Register a ToolApprovalHandler "
                            + "to enable interactive approval.",
                    this.toolLoopConfig.requireApproval(), this.toolLoopConfig.approvalFloors());
        }
    }

    /**
     * Full constructor without composite profile registry (backward-compatible).
     */
    public AgentRuntime(
            SessionManager sessionManager,
            ChatClient.Builder chatClientBuilder,
            ToolRegistry toolRegistry,
            List<SkillDefinition> skills,
            ChatModel chatModel,
            ToolLoopConfig toolLoopConfig,
            ContextCompactor compactor,
            AgentHookDispatcher hooks,
            MemoryProvider memoryProvider,
            ToolApprovalHandler approvalHandler,
            AgentOrchestrationPort orchestrationPort,
            TenantAgentRuntimeFactory tenantRuntimeFactory,
            AgentLoopDelegateRegistry delegateRegistry,
            TenantGuard tenantGuard,
            String defaultAdditionalInstructions,
            boolean replaceSystemPrompt,
            AgentProperties.ToolPolicyConfig defaultToolPolicy) {
        this(sessionManager, chatClientBuilder, toolRegistry, skills,
                chatModel, toolLoopConfig, compactor, hooks, memoryProvider,
                approvalHandler, orchestrationPort, tenantRuntimeFactory,
                delegateRegistry, tenantGuard, defaultAdditionalInstructions,
                replaceSystemPrompt, defaultToolPolicy, null);
    }

    /**
     * Backward-compatible full constructor without additional instructions.
     */
    public AgentRuntime(
            SessionManager sessionManager,
            ChatClient.Builder chatClientBuilder,
            ToolRegistry toolRegistry,
            List<SkillDefinition> skills,
            ChatModel chatModel,
            ToolLoopConfig toolLoopConfig,
            ContextCompactor compactor,
            AgentHookDispatcher hooks,
            MemoryProvider memoryProvider,
            ToolApprovalHandler approvalHandler,
            AgentOrchestrationPort orchestrationPort,
            TenantAgentRuntimeFactory tenantRuntimeFactory,
            AgentLoopDelegateRegistry delegateRegistry,
            TenantGuard tenantGuard) {
        this(sessionManager, chatClientBuilder, toolRegistry, skills,
                chatModel, toolLoopConfig, compactor, hooks, memoryProvider,
                approvalHandler, orchestrationPort, tenantRuntimeFactory,
                delegateRegistry, tenantGuard, null, false, null);
    }

    /**
     * Run the agent asynchronously and return a future with the assistant response.
     *
     * <p>Convenience overload — no media. Delegates to
     * {@link #run(String, List, AgentRuntimeContext)} with an empty media list.
     */
    public CompletableFuture<AssistantMessage> run(String userInput, AgentRuntimeContext context) {
        return run(userInput, List.of(), context);
    }

    /**
     * Run the agent asynchronously with optional media attachments on the user
     * message. Each {@link MediaAttachment} is converted to a Spring AI
     * {@code org.springframework.ai.content.Media} content block on the
     * outbound prompt — used by the gateway to forward image and PDF
     * attachments from a channel when {@code jaiclaw.gateway.auto-vision=true}
     * and the wired chat model is vision-capable.
     */
    public CompletableFuture<AssistantMessage> run(String userInput,
                                                   List<MediaAttachment> media,
                                                   AgentRuntimeContext context) {
        log.info("AgentRuntime.run() called for session={}, input length={}, media count={}",
                context.sessionKey(),
                userInput != null ? userInput.length() : -1,
                media != null ? media.size() : 0);
        final List<MediaAttachment> safeMedia = media == null ? List.of() : List.copyOf(media);
        // An empty turn is never stored: once a blank user message is in the
        // session, every later turn replays it and fails.
        if (isEmptyInput(userInput, safeMedia)) {
            log.debug("Empty input with no media for session={} — not calling the model", context.sessionKey());
            return CompletableFuture.completedFuture(emptyInputReply());
        }
        final String safeInput = userInput == null ? "" : userInput;
        var future = CompletableFuture.supplyAsync(TenantContextPropagator.wrap(() -> {
            log.info("AgentRuntime virtual thread started for session={}", context.sessionKey());
            try {
                return executeSync(safeInput, safeMedia, context);
            } catch (Exception e) {
                return failureReply(e, context);
            }
        }), AGENT_EXECUTOR);

        String taskKey = scopedTaskKey(context.sessionKey());
        activeTasks.put(taskKey, future);
        future.whenComplete((r, e) -> activeTasks.remove(taskKey));
        return future;
    }

    /**
     * Stream the agent response as a Flux of text chunks. Uses SPRING_AI mode only.
     *
     * <p>Convenience overload — no media. Delegates to
     * {@link #runStreaming(String, List, AgentRuntimeContext)} with an empty list.
     */
    public Flux<String> runStreaming(String userInput, AgentRuntimeContext context) {
        return runStreaming(userInput, List.of(), context);
    }

    /**
     * Stream the agent response with optional media attachments on the user
     * message. See {@link #run(String, List, AgentRuntimeContext)} for the
     * media-conversion semantics.
     */
    public Flux<String> runStreaming(String userInput,
                                     List<MediaAttachment> media,
                                     AgentRuntimeContext context) {
        if (isEmptyInput(userInput, media == null ? List.of() : media)) {
            log.debug("Empty input with no media for session={} — not calling the model", context.sessionKey());
            return Flux.just(EMPTY_INPUT_REPLY);
        }
        if (userInput == null) {
            userInput = "";
        }

        // Check delegate first for per-tenant config
        if (context.tenantConfig() != null && delegateRegistry != null) {
            Optional<AgentLoopDelegate> delegate = delegateRegistry.resolve(context.tenantConfig());
            if (delegate.isPresent()) {
                log.info("Streaming via delegate '{}' for tenant: {}",
                        delegate.get().delegateId(), context.tenantConfig().tenantId());
                String systemPrompt = resolveTenantSystemPrompt(context);
                AgentLoopDelegateContext delegateCtx = buildDelegateContext(context, systemPrompt);
                return delegate.get().executeStream(userInput, delegateCtx);
            }
        }

        final List<MediaAttachment> safeMedia = media == null ? List.of() : List.copyOf(media);

        // 1. Record user message
        UserMessage userMessage = UserMessage.builder()
                .id(UUID.randomUUID().toString())
                .timestamp(java.time.Instant.now())
                .content(userInput)
                .senderId("user")
                .metadata(Map.of())
                .media(safeMedia)
                .build();
        if (!context.stateless()) {
            sessionManager.appendMessage(context.sessionKey(), userMessage);
        }

        // 2. Resolve tools, prompt, and ChatClient — tenant-aware or singleton
        List<ToolCallback> jaiclawTools;
        String systemPrompt;
        ChatClient.Builder effectiveClientBuilder;

        if (context.tenantConfig() != null && tenantRuntimeFactory != null) {
            TenantAgentExecutionContext tenantCtx = tenantRuntimeFactory.createContext(context.tenantConfig());
            jaiclawTools = narrowToRequestProfile(tenantCtx.resolvedTools(), context);
            systemPrompt = tenantCtx.resolvedSystemPrompt();
            effectiveClientBuilder = tenantCtx.chatClientBuilder();
        } else {
            jaiclawTools = narrowToRequestProfile(resolveToolsForSingleton(), context);
            systemPrompt = buildSystemPrompt(jaiclawTools, context);
            effectiveClientBuilder = chatClientBuilder;
        }

        jaiclawTools = applyToolSearchDeferral(jaiclawTools, context);

        ToolContext toolContext = buildToolContext(context);
        List<org.springframework.ai.tool.ToolCallback> springTools = SpringAiToolBridge.bridgeAll(jaiclawTools, toolContext);

        // 3. Build history
        var session = sessionManager.get(context.sessionKey()).orElse(context.session());
        var historyMessages = session.messages().stream()
                .filter(m -> !(m instanceof UserMessage um && um.id().equals(userMessage.id())))
                .filter(AgentRuntime::isReplayable)
                .map(this::toSpringAiMessage)
                .toList();

        // 4. Stream via ChatClient. When media is attached we cannot use the
        // String-only .user(text) shortcut — build the Spring AI UserMessage
        // explicitly so the media content blocks land on the prompt.
        ChatClient chatClient = effectiveClientBuilder.build();
        var spec = chatClient.prompt();
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            spec.system(systemPrompt);
        }
        if (safeMedia.isEmpty()) {
            return spec.messages(historyMessages)
                    .user(userInput)
                    .toolCallbacks(springTools.toArray(new org.springframework.ai.tool.ToolCallback[0]))
                    .stream()
                    .content();
        }
        org.springframework.ai.chat.messages.UserMessage springUser =
                org.springframework.ai.chat.messages.UserMessage.builder()
                        .text(userInput)
                        .media(safeMedia.stream().map(this::toSpringAiMedia).toList())
                        .build();
        java.util.List<org.springframework.ai.chat.messages.Message> allMessages =
                new java.util.ArrayList<>(historyMessages);
        allMessages.add(springUser);
        return spec.messages(allMessages)
                .toolCallbacks(springTools.toArray(new org.springframework.ai.tool.ToolCallback[0]))
                .stream()
                .content();
    }

    private AssistantMessage executeSync(String userInput,
                                         List<MediaAttachment> media,
                                         AgentRuntimeContext context) {
        log.info("executeSync() entered for session={}, tenantConfig={}, media count={}",
                context.sessionKey(),
                context.tenantConfig() != null ? context.tenantConfig().tenantId() : "null",
                media != null ? media.size() : 0);
        final List<MediaAttachment> safeMedia = media == null ? List.of() : List.copyOf(media);
        // 1. BEFORE_AGENT_START hook
        fireVoid(AgentStartedEvent.of(context.agentId(), context.sessionKey(), userInput));

        // 1a. Check if an agent loop delegate should handle this tenant
        if (context.tenantConfig() != null && delegateRegistry != null) {
            Optional<AgentLoopDelegate> delegate = delegateRegistry.resolve(context.tenantConfig());
            if (delegate.isPresent()) {
                log.info("Routing to agent delegate '{}' for tenant: {}",
                        delegate.get().delegateId(), context.tenantConfig().tenantId());
                String systemPrompt = resolveTenantSystemPrompt(context);
                AgentLoopDelegateContext delegateCtx = buildDelegateContext(context, systemPrompt);
                AgentLoopDelegateResult result = delegate.get().execute(userInput, delegateCtx);

                AssistantMessage assistantMessage = new AssistantMessage(
                        UUID.randomUUID().toString(),
                        result.content() != null ? result.content() : "",
                        "default"
                );
                if (!context.stateless()) {
                    sessionManager.appendMessage(context.sessionKey(), assistantMessage);
                }
                fireVoid(AgentEndedEvent.of(context.agentId(), context.sessionKey(), assistantMessage));
                return assistantMessage;
            }
        }

        // 2. Get/create session
        var session = context.stateless()
                ? context.session()
                : sessionManager.get(context.sessionKey()).orElse(context.session());

        // 3. Compaction: if compactor != null, compact history before appending new message
        if (!context.stateless() && compactor != null) {
            var currentMessages = session.messages();
            if (!currentMessages.isEmpty()) {
                List<io.jaiclaw.core.model.Message> compacted = compactor.compactIfNeeded(
                        currentMessages, 128000, prompt -> {
                            // Use ChatClient for summarization LLM call
                            ChatClient client = chatClientBuilder.build();
                            return client.prompt().user(prompt).call().content();
                        });
                if (compacted != currentMessages) {
                    sessionManager.replaceMessages(context.sessionKey(), compacted);
                    session = sessionManager.get(context.sessionKey()).orElse(session);
                }
            }
        }

        // 4. Build history from (possibly compacted) session BEFORE appending current message
        var historyMessages = session.messages().stream()
                .filter(AgentRuntime::isReplayable)
                .map(this::toSpringAiMessage)
                .toList();

        // 5. Append current UserMessage to session — carry media on the
        // internal record so callers re-hydrating history (compaction, replay)
        // see the same shape that went to the LLM.
        UserMessage userMessage = UserMessage.builder()
                .id(UUID.randomUUID().toString())
                .timestamp(java.time.Instant.now())
                .content(userInput)
                .senderId("user")
                .metadata(Map.of())
                .media(safeMedia)
                .build();
        if (!context.stateless()) {
            sessionManager.appendMessage(context.sessionKey(), userMessage);
        }

        // 6. Resolve tools and system prompt — tenant-aware or singleton
        List<ToolCallback> jaiclawTools;
        String systemPrompt;
        ChatClient.Builder effectiveClientBuilder;
        ChatModel effectiveChatModel;
        ToolLoopConfig effectiveToolLoopConfig;

        if (context.tenantConfig() != null && tenantRuntimeFactory != null) {
            TenantAgentExecutionContext tenantCtx = tenantRuntimeFactory.createContext(context.tenantConfig());
            jaiclawTools = narrowToRequestProfile(tenantCtx.resolvedTools(), context);
            systemPrompt = tenantCtx.resolvedSystemPrompt();
            effectiveClientBuilder = tenantCtx.chatClientBuilder();
            effectiveChatModel = tenantCtx.chatModel();
            effectiveToolLoopConfig = context.tenantConfig().toolLoop() != null
                    ? context.tenantConfig().toolLoop().toConfig()
                    : toolLoopConfig;
        } else {
            jaiclawTools = narrowToRequestProfile(resolveToolsForSingleton(), context);
            systemPrompt = buildSystemPrompt(jaiclawTools, context);
            effectiveClientBuilder = chatClientBuilder;
            effectiveChatModel = chatModel;
            effectiveToolLoopConfig = toolLoopConfig;
        }

        jaiclawTools = applyToolSearchDeferral(jaiclawTools, context);

        ToolContext toolContext = buildToolContext(context);
        List<org.springframework.ai.tool.ToolCallback> springTools = SpringAiToolBridge.bridgeAll(jaiclawTools, toolContext);

        // 7. Inject memory (only for singleton path; tenant prompt already resolved)
        if (context.tenantConfig() == null && memoryProvider != null && context.workspaceDir() != null) {
            String memory = memoryProvider.loadMemory(context.workspaceDir());
            if (memory != null && !memory.isBlank()) {
                systemPrompt = systemPrompt + "\n# Workspace Memory\n\n" + memory + "\n";
            }
        }

        // 8. BEFORE_PROMPT_BUILD modifying hook (allows plugins to alter the prompt)
        BeforePromptBuildEvent promptEvent = fireModifying(
                BeforePromptBuildEvent.of(context.agentId(), context.sessionKey(), systemPrompt));
        systemPrompt = promptEvent.systemPrompt();

        // 9. LLM_INPUT hook
        fireVoid(LlmInputEvent.of(context.agentId(), context.sessionKey(), userInput));

        // 10. Embabel orchestration check (future path)
        if (orchestrationPort != null && orchestrationPort.isAvailable()) {
            log.debug("Embabel orchestration available but not yet used for primary flow");
        }

        // 11. Branch on tool loop mode
        long llmStartNanos = System.nanoTime();
        String responseContent;
        TokenUsage tokenUsage = TokenUsage.ZERO;
        if (effectiveToolLoopConfig.mode() == ToolLoopConfig.Mode.EXPLICIT && effectiveChatModel != null) {
            // Explicit loop with hook observability and approval gates
            Map<String, org.springframework.ai.tool.ToolCallback> toolsByName = springTools.stream()
                    .collect(Collectors.toMap(
                            t -> t.getToolDefinition().name(),
                            t -> t,
                            (a, b) -> a));

            ExplicitToolLoop loop = new ExplicitToolLoop(effectiveChatModel, effectiveToolLoopConfig, hooks, approvalHandler);
            List<org.springframework.ai.content.Media> springMedia = safeMedia.isEmpty()
                    ? List.of()
                    : safeMedia.stream().map(this::toSpringAiMedia).toList();
            var result = loop.execute(systemPrompt, new ArrayList<>(historyMessages),
                    userInput, springMedia, toolsByName, context.agentId(), context.sessionKey());
            responseContent = result.finalText();
            tokenUsage = result.totalUsage();
        } else {
            // Spring AI built-in loop (default). When media is attached we must
            // build the Spring AI UserMessage explicitly so the media content
            // blocks land on the prompt — .user(text) is text-only.
            ChatClient chatClient = effectiveClientBuilder.build();
            var spec = chatClient.prompt();
            if (systemPrompt != null && !systemPrompt.isEmpty()) {
                spec.system(systemPrompt);
            }
            org.springframework.ai.chat.client.ChatClient.ChatClientRequestSpec callSpec;
            if (safeMedia.isEmpty()) {
                callSpec = spec.messages(historyMessages)
                        .user(userInput)
                        .toolCallbacks(springTools.toArray(new org.springframework.ai.tool.ToolCallback[0]));
            } else {
                org.springframework.ai.chat.messages.UserMessage springUser =
                        org.springframework.ai.chat.messages.UserMessage.builder()
                                .text(userInput)
                                .media(safeMedia.stream().map(this::toSpringAiMedia).toList())
                                .build();
                java.util.List<org.springframework.ai.chat.messages.Message> allMessages =
                        new java.util.ArrayList<>(historyMessages);
                allMessages.add(springUser);
                callSpec = spec.messages(allMessages)
                        .toolCallbacks(springTools.toArray(new org.springframework.ai.tool.ToolCallback[0]));
            }

            var chatResponse = callSpec.call().chatResponse();
            responseContent = chatResponse != null && chatResponse.getResult() != null
                    ? chatResponse.getResult().getOutput().getText() : null;
            tokenUsage = ExplicitToolLoop.extractUsage(chatResponse);

            LlmTraceLogger.logRequest(systemPrompt, new ArrayList<>(historyMessages),
                    userInput, springTools, tokenUsage.inputTokens());
            LlmTraceLogger.logResponse(responseContent, tokenUsage.outputTokens());
        }

        long llmElapsedMs = (System.nanoTime() - llmStartNanos) / 1_000_000;

        // 11a. Sanitize: strip chain-of-thought reasoning leaked by some models
        responseContent = ResponseSanitizer.sanitize(responseContent);
        if (ResponseSanitizer.isEntirelyReasoning(responseContent)) {
            log.warn("Response is entirely chain-of-thought reasoning — retrying with stronger instruction");
            ChatClient retryClient = (effectiveClientBuilder != null ? effectiveClientBuilder : chatClientBuilder).build();
            var retryResponse = retryClient.prompt()
                    .system("You are a conversational assistant. Respond DIRECTLY to the user. " +
                            "Do NOT describe what you will do. Do NOT explain your reasoning. " +
                            "Just give the actual response the user should see.")
                    .user(userInput)
                    .call()
                    .chatResponse();
            if (retryResponse != null && retryResponse.getResult() != null) {
                String retryContent = retryResponse.getResult().getOutput().getText();
                if (retryContent != null && !ResponseSanitizer.isEntirelyReasoning(retryContent)) {
                    responseContent = retryContent;
                    TokenUsage retryUsage = ExplicitToolLoop.extractUsage(retryResponse);
                    tokenUsage = tokenUsage.add(retryUsage);
                }
            }
        }

        // 11b. Log token usage and duration
        log.info("LLM usage — {} ms, request: {} tokens, response: {} tokens, total: {} tokens",
                llmElapsedMs, tokenUsage.inputTokens(), tokenUsage.outputTokens(), tokenUsage.totalTokens());
        if (tokenUsage.cacheReadTokens() > 0 || tokenUsage.cacheWriteTokens() > 0) {
            log.info("LLM cache — read: {} tokens, write: {} tokens",
                    tokenUsage.cacheReadTokens(), tokenUsage.cacheWriteTokens());
        }
        // 11c. Per-turn session-state snapshot — gives operators a single
        // grep-able line tying conversation depth to token usage without
        // having to triangulate from cache reads.
        log.info("Session turn — session={} history={} msgs, prompt={} tokens (cached={}), response={} tokens",
                context.sessionKey(),
                sessionManager.messageCount(context.sessionKey()),
                tokenUsage.inputTokens(),
                tokenUsage.cacheReadTokens(),
                tokenUsage.outputTokens());

        // 12. LLM_OUTPUT hook
        fireVoid(LlmOutputEvent.of(context.agentId(), context.sessionKey(), responseContent));

        // 13. Record assistant message in session
        AssistantMessage assistantMessage = AssistantMessage.builder()
                .id(UUID.randomUUID().toString())
                .content(responseContent != null ? responseContent : "")
                .modelId("default")
                .usage(tokenUsage)
                .metadata(Map.of("llmDurationMs", llmElapsedMs))
                .build();
        if (!context.stateless()) {
            sessionManager.appendMessage(context.sessionKey(), assistantMessage);
        }

        // 14. AGENT_END hook
        fireVoid(AgentEndedEvent.of(context.agentId(), context.sessionKey(), assistantMessage));

        return assistantMessage;
    }

    private String resolveTenantSystemPrompt(AgentRuntimeContext context) {
        if (context.tenantConfig() != null && tenantRuntimeFactory != null) {
            TenantAgentExecutionContext tenantCtx = tenantRuntimeFactory.createContext(context.tenantConfig());
            return tenantCtx.resolvedSystemPrompt();
        }
        return buildSystemPrompt(narrowToRequestProfile(resolveToolsForSingleton(), context), context);
    }

    private AgentLoopDelegateContext buildDelegateContext(AgentRuntimeContext context, String systemPrompt) {
        TenantAgentConfig cfg = context.tenantConfig();
        var session = sessionManager.get(context.sessionKey()).orElse(context.session());
        String history = session != null && session.messages() != null
                ? session.messages().stream()
                    .map(m -> messageRole(m) + ": " + m.content())
                    .collect(Collectors.joining("\n"))
                : "";

        Map<String, Object> props = cfg.loopDelegate() != null && cfg.loopDelegate().properties() != null
                ? new HashMap<>(cfg.loopDelegate().properties())
                : Map.of();

        return new AgentLoopDelegateContext(
                context.sessionKey(),
                cfg.tenantId(),
                history,
                cfg,
                systemPrompt,
                props
        );
    }

    /**
     * Resolve tools for the singleton (non-tenant) path using the deployment-time tool policy.
     * Checks composite profile registry first; falls through to base enum profiles if not found.
     */
    private List<ToolCallback> resolveToolsForSingleton() {
        String profileName = defaultToolPolicy.profile();

        // Check composite registry first
        if (compositeProfileRegistry != null && profileName != null) {
            Optional<CompositeToolProfile> composite = compositeProfileRegistry.resolve(profileName);
            if (composite.isPresent()) {
                return toolRegistry.resolveForCompositePolicy(
                        composite.get(), defaultToolPolicy.allow(), defaultToolPolicy.deny());
            }
        }

        // Fall through to base enum profile
        ToolProfile profile = resolveProfile(profileName);
        return toolRegistry.resolveForPolicy(profile, defaultToolPolicy.allow(), defaultToolPolicy.deny());
    }

    /**
     * Clamps the agent's configured tool set to the request's tool profile.
     *
     * <p>The agent policy ({@code jaiclaw.agent.agents.<id>.tools.*}) says which
     * tools the agent <em>may</em> have; {@link AgentRuntimeContext#toolProfile()}
     * says what the caller is authorized for — the JWT/OIDC role mapping, the
     * webhook {@code WEBHOOK_SAFE} clamp, or {@code jaiclaw.security.default-tool-profile}
     * when nothing authenticated set one. The effective set is the intersection;
     * {@code FULL} (or a null profile) leaves the agent's set unchanged.
     *
     * <p>Without this the request profile was carried but never applied, so the
     * default profile, role mapping and webhook clamp did not limit what the model
     * was offered (SEV-003).
     */
    static List<ToolCallback> narrowToRequestProfile(List<ToolCallback> tools, AgentRuntimeContext context) {
        ToolProfile requestProfile = context != null ? context.toolProfile() : null;
        if (tools == null || tools.isEmpty() || requestProfile == null || requestProfile == ToolProfile.FULL) {
            return tools;
        }
        List<ToolCallback> narrowed = tools.stream()
                .filter(t -> t.definition().isAvailableIn(requestProfile))
                .toList();
        if (narrowed.size() != tools.size() && log.isDebugEnabled()) {
            log.debug("Request tool profile {} narrowed agent tools {} -> {} for session {}",
                    requestProfile, tools.size(), narrowed.size(), context.sessionKey());
        }
        return narrowed;
    }

    private static ToolProfile resolveProfile(String profileName) {
        if (profileName == null) return ToolProfile.FULL;
        try {
            return ToolProfile.valueOf(profileName.toUpperCase());
        } catch (IllegalArgumentException e) {
            log.warn("Unknown tool profile '{}', defaulting to FULL", profileName);
            return ToolProfile.FULL;
        }
    }


    /**
     * Withholds deferred tool schemas the current session has not yet discovered.
     *
     * <p>No-op unless Tool Search is wired ({@code sessionToolDiscoveries} non-null)
     * AND the registry actually has deferrals, so the default deployment sends the
     * same tool list it always did.
     *
     * <p>Filtering happens here, after both the tenant and singleton resolution
     * paths have converged, so one call covers both.
     */
    private List<ToolCallback> applyToolSearchDeferral(List<ToolCallback> tools,
                                                       AgentRuntimeContext context) {
        if (sessionToolDiscoveries == null || tools == null || tools.isEmpty()) return tools;
        java.util.Set<String> deferredNames = toolRegistry.deferredNames();
        if (deferredNames.isEmpty()) return tools;

        java.util.Set<String> discovered = sessionToolDiscoveries.discovered(context.sessionKey());
        List<ToolCallback> active = tools.stream()
                .filter(t -> {
                    String name = t.definition().name();
                    return !deferredNames.contains(name) || discovered.contains(name);
                })
                .toList();

        if (log.isDebugEnabled() && active.size() != tools.size()) {
            log.debug("Tool search: sending {} of {} tools for session {} ({} deferred, {} discovered)",
                    active.size(), tools.size(), context.sessionKey(),
                    deferredNames.size(), discovered.size());
        }
        return active;
    }

    private String buildSystemPrompt(List<ToolCallback> tools, AgentRuntimeContext context) {
        if (replaceSystemPrompt && !defaultAdditionalInstructions.isEmpty()) {
            return defaultAdditionalInstructions;
        }
        return new SystemPromptBuilder()
                .skills(skills)
                .identity(context.identity())
                .additionalInstructions(defaultAdditionalInstructions)
                .build();
    }

    /**
     * Enables Tool Search filtering. Optional — without it every permitted tool's
     * schema is sent every turn, exactly as before 1.2.0.
     */
    public void setSessionToolDiscoveries(io.jaiclaw.tools.search.SessionToolDiscoveries discoveries) {
        this.sessionToolDiscoveries = discoveries;
    }

    /**
     * User-facing sentences for failed runs when the run has no tenant config — normally the
     * default agent's {@code jaiclaw.agent.agents.<id>.error-messages}. Null resets to
     * {@link io.jaiclaw.config.ErrorMessages#DEFAULT}.
     */
    public void setErrorMessages(io.jaiclaw.config.ErrorMessages errorMessages) {
        this.errorMessages = errorMessages != null ? errorMessages : io.jaiclaw.config.ErrorMessages.DEFAULT;
    }

    /**
     * The failure kind of a reply produced by a failed run, or empty for an ordinary answer.
     * Reads {@link #ERROR_METADATA_KEY}; never the text.
     */
    public static Optional<String> failureOf(AssistantMessage message) {
        if (message == null || message.metadata() == null) {
            return Optional.empty();
        }
        Object kind = message.metadata().get(ERROR_METADATA_KEY);
        return kind instanceof String value && !value.isBlank() ? Optional.of(value) : Optional.empty();
    }

    /**
     * The reply for a run that threw: the configured sentence for the failure kind, never the
     * exception message (which can carry a provider's error body, request id or key hint). The
     * throwable is logged at ERROR for the operator.
     */
    AssistantMessage failureReply(Throwable failure, AgentRuntimeContext context) {
        AgentFailureKind kind = AgentFailureKind.classify(failure);
        log.error("Agent execution failed for session {} ({} error)",
                context != null ? context.sessionKey() : null, kind.wireValue(), failure);
        io.jaiclaw.config.ErrorMessages messages =
                context != null && context.tenantConfig() != null && context.tenantConfig().errorMessages() != null
                        ? context.tenantConfig().errorMessages()
                        : errorMessages;
        return AssistantMessage.builder()
                .id(UUID.randomUUID().toString())
                .timestamp(java.time.Instant.now())
                .content(kind.userMessage(messages))
                .modelId("error")
                .metadata(Map.of(ERROR_METADATA_KEY, kind.wireValue()))
                .build();
    }

    private ToolContext buildToolContext(AgentRuntimeContext context) {
        return new ToolContext(
                context.agentId(),
                context.sessionKey(),
                context.session() != null ? context.session().id() : "unknown",
                context.workspaceDir(),
                // Carry the runtime context so tools that need to spawn work on
                // behalf of this run (delegate_task) can inherit its tenant,
                // tool profile and delegation depth. ToolContext itself stays a
                // @Stable core type with no dependency on jaiclaw-agent.
                Map.of(AGENT_RUNTIME_CONTEXT_KEY, context)
        );
    }

    private <E extends HookEvent> void fireVoid(E event) {
        if (hooks != null) {
            try {
                hooks.fireVoid(event);
            } catch (Exception e) {
                log.warn("Hook {} failed: {}", event.getClass().getSimpleName(), e.getMessage());
            }
        }
    }

    private <E extends HookEvent> E fireModifying(E event) {
        if (hooks != null) {
            try {
                return hooks.fireModifying(event);
            } catch (Exception e) {
                log.warn("Modifying hook {} failed: {}", event.getClass().getSimpleName(), e.getMessage());
            }
        }
        return event;
    }

    private static String messageRole(io.jaiclaw.core.model.Message msg) {
        return switch (msg) {
            case io.jaiclaw.core.model.UserMessage u -> "user";
            case io.jaiclaw.core.model.AssistantMessage a -> "assistant";
            case io.jaiclaw.core.model.SystemMessage s -> "system";
            case io.jaiclaw.core.model.ToolResultMessage t -> "tool";
        };
    }

    private static boolean isEmptyInput(String userInput, List<MediaAttachment> media) {
        return (userInput == null || userInput.isBlank()) && media.isEmpty();
    }

    private static AssistantMessage emptyInputReply() {
        return new AssistantMessage(UUID.randomUUID().toString(), EMPTY_INPUT_REPLY, "default");
    }

    /**
     * Whether a stored message can be sent back to the model. Blank user or
     * system messages with no media are skipped, so a session that stored one
     * before {@link #run} rejected empty input keeps working without a reset.
     */
    static boolean isReplayable(io.jaiclaw.core.model.Message msg) {
        return switch (msg) {
            case io.jaiclaw.core.model.UserMessage u ->
                    (u.content() != null && !u.content().isBlank()) || !u.media().isEmpty();
            case io.jaiclaw.core.model.SystemMessage s -> s.content() != null && !s.content().isBlank();
            default -> true;
        };
    }

    private org.springframework.ai.chat.messages.Message toSpringAiMessage(io.jaiclaw.core.model.Message msg) {
        return switch (msg) {
            case io.jaiclaw.core.model.UserMessage u -> {
                String text = u.content() == null ? "" : u.content();
                if (u.media().isEmpty()) {
                    yield new org.springframework.ai.chat.messages.UserMessage(text);
                }
                yield org.springframework.ai.chat.messages.UserMessage.builder()
                        .text(text)
                        .media(u.media().stream().map(this::toSpringAiMedia).toList())
                        .build();
            }
            case io.jaiclaw.core.model.AssistantMessage a ->
                    new org.springframework.ai.chat.messages.AssistantMessage(a.content());
            case io.jaiclaw.core.model.SystemMessage s ->
                    new org.springframework.ai.chat.messages.SystemMessage(s.content() == null ? "" : s.content());
            case io.jaiclaw.core.model.ToolResultMessage t ->
                    new org.springframework.ai.chat.messages.UserMessage("[Tool: " + t.toolName() + "] " + t.content());
        };
    }

    /**
     * Convert a JaiClaw {@link MediaAttachment} into a Spring AI
     * {@code Media} content block. Used when the gateway forwards image or
     * PDF attachments to a vision-capable chat model — see
     * {@code GatewayService} and {@code jaiclaw.gateway.auto-vision}.
     */
    private org.springframework.ai.content.Media toSpringAiMedia(MediaAttachment m) {
        return org.springframework.ai.content.Media.builder()
                .mimeType(org.springframework.util.MimeType.valueOf(m.mimeType()))
                .data(m.bytes())
                .name(m.filename() == null || m.filename().isBlank() ? null : m.filename())
                .build();
    }

    public void cancel(String sessionKey) {
        String key = scopedTaskKey(sessionKey);
        CompletableFuture<?> task = activeTasks.get(key);
        if (task != null) {
            task.cancel(true);
            activeTasks.remove(key);
        }
    }

    public boolean isRunning(String sessionKey) {
        String key = scopedTaskKey(sessionKey);
        CompletableFuture<?> task = activeTasks.get(key);
        return task != null && !task.isDone();
    }

    /**
     * Scope task keys by tenant in MULTI mode to prevent cross-tenant collisions.
     */
    private String scopedTaskKey(String sessionKey) {
        if (tenantGuard != null && tenantGuard.isMultiTenant()) {
            String prefix = tenantGuard.resolveTenantPrefix();
            if (!sessionKey.startsWith(prefix + ":")) {
                return prefix + ":" + sessionKey;
            }
        }
        return sessionKey;
    }

    public static final class Builder {
        private SessionManager sessionManager;
        private ChatClient.Builder chatClientBuilder;
        private ToolRegistry toolRegistry;
        private List<SkillDefinition> skills;
        private ChatModel chatModel;
        private ToolLoopConfig toolLoopConfig;
        private ContextCompactor compactor;
        private AgentHookDispatcher hooks;
        private MemoryProvider memoryProvider;
        private ToolApprovalHandler approvalHandler;
        private AgentOrchestrationPort orchestrationPort;
        private TenantAgentRuntimeFactory tenantRuntimeFactory;
        private AgentLoopDelegateRegistry delegateRegistry;
        private TenantGuard tenantGuard;
        private AgentProperties.ToolPolicyConfig defaultToolPolicy;
        private CompositeToolProfileRegistry compositeProfileRegistry;
        private io.jaiclaw.config.ErrorMessages errorMessages;

        public Builder sessionManager(SessionManager sessionManager) { this.sessionManager = sessionManager; return this; }
        public Builder chatClientBuilder(ChatClient.Builder chatClientBuilder) { this.chatClientBuilder = chatClientBuilder; return this; }
        public Builder toolRegistry(ToolRegistry toolRegistry) { this.toolRegistry = toolRegistry; return this; }
        public Builder skills(List<SkillDefinition> skills) { this.skills = skills; return this; }
        public Builder chatModel(ChatModel chatModel) { this.chatModel = chatModel; return this; }
        public Builder toolLoopConfig(ToolLoopConfig toolLoopConfig) { this.toolLoopConfig = toolLoopConfig; return this; }
        public Builder compactor(ContextCompactor compactor) { this.compactor = compactor; return this; }
        public Builder hooks(AgentHookDispatcher hooks) { this.hooks = hooks; return this; }
        public Builder memoryProvider(MemoryProvider memoryProvider) { this.memoryProvider = memoryProvider; return this; }
        public Builder approvalHandler(ToolApprovalHandler approvalHandler) { this.approvalHandler = approvalHandler; return this; }
        public Builder orchestrationPort(AgentOrchestrationPort orchestrationPort) { this.orchestrationPort = orchestrationPort; return this; }
        public Builder tenantRuntimeFactory(TenantAgentRuntimeFactory tenantRuntimeFactory) { this.tenantRuntimeFactory = tenantRuntimeFactory; return this; }
        public Builder delegateRegistry(AgentLoopDelegateRegistry delegateRegistry) { this.delegateRegistry = delegateRegistry; return this; }
        public Builder tenantGuard(TenantGuard tenantGuard) { this.tenantGuard = tenantGuard; return this; }
        public Builder defaultToolPolicy(AgentProperties.ToolPolicyConfig defaultToolPolicy) { this.defaultToolPolicy = defaultToolPolicy; return this; }
        public Builder compositeProfileRegistry(CompositeToolProfileRegistry compositeProfileRegistry) { this.compositeProfileRegistry = compositeProfileRegistry; return this; }
        public Builder errorMessages(io.jaiclaw.config.ErrorMessages errorMessages) { this.errorMessages = errorMessages; return this; }

        public AgentRuntime build() {
            AgentRuntime runtime = new AgentRuntime(sessionManager, chatClientBuilder, toolRegistry, skills,
                    chatModel, toolLoopConfig, compactor, hooks, memoryProvider,
                    approvalHandler, orchestrationPort, tenantRuntimeFactory, delegateRegistry, tenantGuard,
                    null, false, defaultToolPolicy, compositeProfileRegistry);
            runtime.setErrorMessages(errorMessages);
            return runtime;
        }
    }
}
