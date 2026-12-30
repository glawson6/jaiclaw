package io.jaiclaw.agent

import io.jaiclaw.agent.session.InMemorySessionManager
import io.jaiclaw.agent.session.SessionManager
import io.jaiclaw.config.AgentProperties
import io.jaiclaw.config.CompositeToolProfileRegistry
import io.jaiclaw.core.agent.*
import io.jaiclaw.core.model.AgentIdentity
import io.jaiclaw.core.model.Session
import io.jaiclaw.core.model.UserMessage
import io.jaiclaw.core.skill.SkillDefinition
import io.jaiclaw.core.tool.CompositeToolProfile
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.tools.ToolRegistry
import io.jaiclaw.tools.bridge.embabel.AgentOrchestrationPort
import io.jaiclaw.core.model.MediaAttachment
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import spock.lang.Specification

class AgentRuntimeSpec extends Specification {

    SessionManager sessionManager = new InMemorySessionManager()
    ChatClient.Builder chatClientBuilder = Mock()
    ToolRegistry toolRegistry = new ToolRegistry()
    List<SkillDefinition> skills = []

    def setup() {
        sessionManager.getOrCreate("test-session", "default")
    }

    def "builder produces a runtime with the minimum required collaborators"() {
        when:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(chatClientBuilder)
                .toolRegistry(toolRegistry)
                .skills(skills)
                .build()

        then:
        runtime != null
    }

    def "builder accepts full SPI collaborators"() {
        given:
        def hooks = Mock(AgentHookDispatcher)
        def compactor = Mock(ContextCompactor)
        def memory = Mock(MemoryProvider)
        def approval = Mock(ToolApprovalHandler)
        def orchestration = Mock(AgentOrchestrationPort)

        when:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(chatClientBuilder)
                .toolRegistry(toolRegistry)
                .skills(skills)
                .toolLoopConfig(ToolLoopConfig.DEFAULT)
                .compactor(compactor)
                .hooks(hooks)
                .memoryProvider(memory)
                .approvalHandler(approval)
                .orchestrationPort(orchestration)
                .build()

        then:
        runtime != null
    }

    def "cancel removes from active tasks"() {
        given:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(chatClientBuilder)
                .toolRegistry(toolRegistry)
                .skills(skills)
                .build()

        when:
        runtime.cancel("test-session")

        then:
        !runtime.isRunning("test-session")
    }

    def "isRunning returns false for unknown session"() {
        given:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(chatClientBuilder)
                .toolRegistry(toolRegistry)
                .skills(skills)
                .build()

        expect:
        !runtime.isRunning("unknown-session")
    }

    def "AgentRuntimeContext stateless defaults to false"() {
        given:
        def session = Session.create("s1", "key", "agent")
        def ctx = new AgentRuntimeContext("agent", "key", session)

        expect:
        !ctx.stateless()
    }

    def "AgentRuntimeContext stateless can be set via 8-arg constructor"() {
        given:
        def session = Session.create("s1", "key", "agent")
        def ctx = new AgentRuntimeContext("agent", "key", session,
                AgentIdentity.DEFAULT, ToolProfile.FULL, ".", null, true)

        expect:
        ctx.stateless()
    }

    def "AgentRuntimeContext builder supports stateless"() {
        given:
        def session = Session.create("s1", "key", "agent")
        def ctx = AgentRuntimeContext.builder()
                .agentId("agent")
                .sessionKey("key")
                .session(session)
                .stateless(true)
                .build()

        expect:
        ctx.stateless()
    }

    def "full constructor accepts ToolPolicyConfig"() {
        given:
        def policy = new AgentProperties.ToolPolicyConfig("minimal", [], ["terminal"])

        when:
        def runtime = new AgentRuntime(
                sessionManager, chatClientBuilder, toolRegistry, skills,
                null, null, null, null, null, null, null,
                null, null, null, null, false, policy
        )

        then:
        runtime != null
    }

    def "full constructor handles null ToolPolicyConfig gracefully"() {
        when:
        def runtime = new AgentRuntime(
                sessionManager, chatClientBuilder, toolRegistry, skills,
                null, null, null, null, null, null, null,
                null, null, null, null, false, null
        )

        then:
        runtime != null
    }

    def "builder supports defaultToolPolicy"() {
        given:
        def policy = new AgentProperties.ToolPolicyConfig("coding", ["grep", "glob"], [])

        when:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(chatClientBuilder)
                .toolRegistry(toolRegistry)
                .skills(skills)
                .defaultToolPolicy(policy)
                .build()

        then:
        runtime != null
    }

    def "builder without defaultToolPolicy uses default"() {
        when:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(chatClientBuilder)
                .toolRegistry(toolRegistry)
                .skills(skills)
                .build()

        then:
        runtime != null
    }

    def "constructor accepts CompositeToolProfileRegistry"() {
        given:
        def registry = new CompositeToolProfileRegistry()
        registry.register(CompositeToolProfile.builder("devops")
                .profiles(ToolProfile.CODING, ToolProfile.MESSAGING)
                .build())

        when:
        def runtime = new AgentRuntime(
                sessionManager, chatClientBuilder, toolRegistry, skills,
                null, null, null, null, null, null, null,
                null, null, null, null, false, null, registry
        )

        then:
        runtime != null
    }

    def "builder supports compositeProfileRegistry"() {
        given:
        def registry = new CompositeToolProfileRegistry()

        when:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(chatClientBuilder)
                .toolRegistry(toolRegistry)
                .skills(skills)
                .compositeProfileRegistry(registry)
                .build()

        then:
        runtime != null
    }

    def "null compositeProfileRegistry is backward compatible"() {
        when:
        def runtime = new AgentRuntime(
                sessionManager, chatClientBuilder, toolRegistry, skills,
                null, null, null, null, null, null, null,
                null, null, null, null, false, null, null
        )

        then:
        runtime != null
    }

    // --- empty user input (docs/issues/empty-user-message-poisons-session.md) ---

    private AgentRuntime runtimeOver(ChatModel model) {
        AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(ChatClient.builder(model))
                .toolRegistry(toolRegistry)
                .skills(skills)
                .build()
    }

    private static ChatResponse reply(String text) {
        new ChatResponse([new Generation(new org.springframework.ai.chat.messages.AssistantMessage(text))])
    }

    private AgentRuntimeContext ctx(boolean stateless = false) {
        def session = sessionManager.get("test-session").get()
        AgentRuntimeContext.builder()
                .agentId("default").sessionKey("test-session").session(session)
                .identity(AgentIdentity.DEFAULT)
                .stateless(stateless)
                .build()
    }

    def "empty input with no media is answered without calling the model or touching the session (stateless=#stateless)"() {
        given:
        ChatModel model = Mock() {
            getOptions() >> org.springframework.ai.chat.prompt.ChatOptions.builder().build()
        }
        def runtime = runtimeOver(model)

        when:
        def answer = runtime.run(input, ctx(stateless)).join()

        then:
        answer.content() == AgentRuntime.EMPTY_INPUT_REPLY
        0 * model.call(_)
        sessionManager.get("test-session").get().messages().isEmpty()

        where:
        input | stateless
        null  | false
        ""    | false
        "   " | false
        null  | true
        "  "  | true
    }

    def "streaming empty input is answered without calling the model or touching the session"() {
        given:
        ChatModel model = Mock() {
            getOptions() >> org.springframework.ai.chat.prompt.ChatOptions.builder().build()
        }
        def runtime = runtimeOver(model)

        when:
        def chunks = runtime.runStreaming(input, ctx()).collectList().block()

        then:
        chunks == [AgentRuntime.EMPTY_INPUT_REPLY]
        0 * model.stream(_)
        sessionManager.get("test-session").get().messages().isEmpty()

        where:
        input << [null, " "]
    }

    def "a session already holding an empty user message keeps working"() {
        given: "a session poisoned before the fix"
        sessionManager.appendMessage("test-session",
                new UserMessage("bad-1", java.time.Instant.now(), null, "user", [:]))
        sessionManager.appendMessage("test-session",
                new UserMessage("bad-2", java.time.Instant.now(), "  ", "user", [:]))
        ChatModel model = Mock() {
            getOptions() >> org.springframework.ai.chat.prompt.ChatOptions.builder().build()
        }
        def runtime = runtimeOver(model)
        Prompt sent = null

        when:
        def answer = runtime.run("hello", ctx()).join()

        then:
        1 * model.call(_ as Prompt) >> { Prompt p -> sent = p; reply("hi there") }
        answer.content() == "hi there"
        sent.instructions.every { it.text != null && !it.text.isBlank() }
        sent.instructions.last().text == "hello"
    }

    def "blank text with media still reaches the model"() {
        given:
        ChatModel model = Mock() {
            getOptions() >> org.springframework.ai.chat.prompt.ChatOptions.builder().build()
        }
        def runtime = runtimeOver(model)
        def image = new MediaAttachment("image/png", new byte[]{1, 2, 3}, "photo.png")
        Prompt sent = null

        when:
        def answer = runtime.run(input, [image], ctx()).join()

        then:
        1 * model.call(_ as Prompt) >> { Prompt p -> sent = p; reply("nice photo") }
        answer.content() == "nice photo"
        (sent.instructions.last() as org.springframework.ai.chat.messages.UserMessage).media.size() == 1

        where:
        input << [null, ""]
    }

    def "isReplayable skips blank user and system messages but keeps ones with media"() {
        expect:
        !AgentRuntime.isReplayable(new UserMessage("1", "  ", "user"))
        !AgentRuntime.isReplayable(new UserMessage("2", null, "user"))
        AgentRuntime.isReplayable(new UserMessage("3", "hi", "user"))
        AgentRuntime.isReplayable(new UserMessage("4", java.time.Instant.now(), "", "user", [:],
                [new MediaAttachment("image/png", new byte[]{1}, null)]))
        !AgentRuntime.isReplayable(new io.jaiclaw.core.model.SystemMessage("5", null))
    }

    // --- failed runs (docs/issues/agent-error-reply-leaks-provider-message.md) ---

    private ChatModel failingModel(Throwable failure) {
        ChatModel model = Mock() {
            getOptions() >> org.springframework.ai.chat.prompt.ChatOptions.builder().build()
            call(_ as Prompt) >> { throw failure }
        }
        model
    }

    private static ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> captureRuntimeLog() {
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(AgentRuntime)
        def appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>()
        appender.start()
        logger.addAppender(appender)
        appender
    }

    def "a provider failure replies with the configured sentence and a provider marker, never the provider's text"() {
        given:
        def failure = new org.springframework.ai.retry.NonTransientAiException(
                '401 {"error":{"message":"invalid x-api-key sk-ant-XXXX","request_id":"req_123"}}')
        def runtime = runtimeOver(failingModel(failure))
        def appender = captureRuntimeLog()

        when:
        def reply = runtime.run("hello", ctx()).join()

        then:
        reply.content() == io.jaiclaw.config.ErrorMessages.DEFAULT.providerError()
        reply.modelId() == "error"
        reply.metadata() == [error: "provider"]
        AgentRuntime.failureOf(reply) == Optional.of("provider")

        and: "the operator still gets the provider's error, at ERROR with the throwable"
        def logged = appender.list.find { it.level == ch.qos.logback.classic.Level.ERROR }
        logged != null
        logged.throwableProxy != null
        logged.throwableProxy.message.contains("req_123")

        cleanup:
        ((ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(AgentRuntime)).detachAppender(appender)
    }

    def "any other failure replies with the general sentence and a general marker"() {
        given:
        def runtime = runtimeOver(failingModel(new IllegalStateException("internal detail: /etc/secret")))

        when:
        def reply = runtime.run("hello", ctx()).join()

        then:
        reply.content() == io.jaiclaw.config.ErrorMessages.DEFAULT.generalError()
        reply.metadata() == [error: "general"]
    }

    def "the agent's configured error messages are used on the singleton path"() {
        given:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager)
                .chatClientBuilder(ChatClient.builder(failingModel(new org.springframework.ai.retry.NonTransientAiException("401"))))
                .toolRegistry(toolRegistry)
                .skills(skills)
                .errorMessages(io.jaiclaw.config.ErrorMessages.builder()
                        .providerError("The assistant is unavailable right now.").build())
                .build()

        when:
        def reply = runtime.run("hello", ctx()).join()

        then:
        reply.content() == "The assistant is unavailable right now."
        reply.metadata() == [error: "provider"]
    }

    def "a tenant's error messages override the agent's"() {
        given:
        def runtime = AgentRuntime.builder()
                .sessionManager(sessionManager).chatClientBuilder(chatClientBuilder)
                .toolRegistry(toolRegistry).skills(skills)
                .errorMessages(io.jaiclaw.config.ErrorMessages.builder().providerError("agent sentence").build())
                .build()
        def tenantConfig = io.jaiclaw.config.TenantAgentConfig.builder()
                .tenantId("acme")
                .errorMessages(io.jaiclaw.config.ErrorMessages.builder().providerError("tenant sentence").build())
                .build()
        def context = AgentRuntimeContext.builder()
                .agentId("default").sessionKey("test-session")
                .session(sessionManager.get("test-session").get())
                .identity(AgentIdentity.DEFAULT)
                .tenantConfig(tenantConfig)
                .build()

        when:
        def reply = runtime.failureReply(new org.springframework.ai.retry.NonTransientAiException("401"), context)

        then:
        reply.content() == "tenant sentence"
        reply.metadata() == [error: "provider"]
    }

    def "a successful reply carries no failure marker"() {
        expect:
        AgentRuntime.failureOf(new io.jaiclaw.core.model.AssistantMessage("1", "hi", "model")).isEmpty()
        AgentRuntime.failureOf(null).isEmpty()
    }
}
