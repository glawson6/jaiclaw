package io.jaiclaw.messaging.mcp

import tools.jackson.databind.ObjectMapper
import io.jaiclaw.agent.session.SessionManager
import io.jaiclaw.channel.*
import io.jaiclaw.core.model.AssistantMessage
import io.jaiclaw.core.model.Session
import io.jaiclaw.core.model.UserMessage
import io.jaiclaw.core.tenant.DefaultTenantContext
import io.jaiclaw.core.tenant.TenantContextHolder
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolProfileHolder
import io.jaiclaw.gateway.GatewayService
import io.jaiclaw.messaging.config.MessagingMcpProperties
import io.jaiclaw.messaging.config.MessagingMcpProperties.TenantScope
import io.jaiclaw.messaging.security.MessagingAccessPolicy
import io.jaiclaw.messaging.security.MessagingCaller
import io.jaiclaw.messaging.security.MessagingCallerResolver
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MessagingMcpToolProviderSpec extends Specification {

    static final String SENDER = MessagingMcpProperties.DEFAULT_SEND_ROLE
    static final String READER = MessagingMcpProperties.DEFAULT_READ_ROLE

    ChannelRegistry channelRegistry = Mock()
    GatewayService gatewayService = Mock()
    SessionManager sessionManager = Mock()
    ObjectMapper objectMapper = new ObjectMapper()

    MessagingMcpToolProvider provider

    def cleanup() {
        TenantContextHolder.clear()
        ToolProfileHolder.clear()
    }

    // ── fixtures ──

    private static MessagingMcpProperties props(Map overrides = [:]) {
        new MessagingMcpProperties(
                true,
                overrides.containsKey('allowedChannels') ? overrides.allowedChannels : ['telegram', 'slack'],
                overrides.allowedPeers as Map,
                overrides.tenants as Map,
                overrides.maxRecipients as Integer,
                overrides.containsKey('sendRole') ? overrides.sendRole : null,
                overrides.containsKey('readRole') ? overrides.readRole : null,
                overrides.chatRole as String,
                overrides.toolProfile as ToolProfile,
                null)
    }

    private static MessagingCaller caller(String name, String tenantId = null, List<String> roles = [SENDER]) {
        new MessagingCaller(name, tenantId, roles as Set)
    }

    private static MessagingCallerResolver resolverFor(MessagingCaller c) {
        return { -> Optional.ofNullable(c) } as MessagingCallerResolver
    }

    private static TenantGuard guard(boolean multi) {
        new TenantGuard(new TenantProperties(multi ? TenantMode.MULTI : TenantMode.SINGLE, "default"))
    }

    private MessagingMcpToolProvider createProvider(MessagingMcpProperties p = props(),
                                                    MessagingCaller c = caller("alice"),
                                                    boolean multi = false) {
        MessagingMcpToolProvider.builder()
                .channelRegistry(channelRegistry)
                .gatewayService(gatewayService)
                .sessionManager(sessionManager)
                .properties(p)
                .objectMapper(objectMapper)
                .callerResolver(resolverFor(c))
                .tenantGuard(guard(multi))
                .build()
    }

    private static DefaultTenantContext tenant(String id) {
        new DefaultTenantContext(id, id)
    }

    private Map json(result) {
        objectMapper.readValue(result.content(), Map)
    }

    private static Session session(String key, String tenantId = null) {
        Session.create("id-" + key, key, "default", tenantId)
    }

    private static String ownKey(String principal, String channel = "mcp") {
        "default:" + channel + ":mcp:" + MessagingAccessPolicy.mcpPeerId(principal)
    }

    // ── metadata ──

    def "server metadata is correct"() {
        given:
        provider = createProvider()

        expect:
        provider.serverName == "messaging"
        provider.serverDescription.contains("Channel messaging")
    }

    def "getTools returns 8 tools"() {
        given:
        provider = createProvider()

        expect:
        provider.tools.collect { it.name() } as Set == [
            "list_channels", "send_message", "get_channel_status",
            "list_sessions", "get_conversation", "broadcast_message",
            "agent_chat", "agent_chat_async"
        ] as Set
    }

    // ── authentication ──

    @Unroll
    def "#tool is refused without an authenticated caller (multi=#multi)"() {
        given:
        provider = createProvider(props(), null, multi)

        when:
        def result = provider.execute(tool, [channelId: "telegram", peerId: "u", content: "x", sessionKey: "k",
                                             recipients: [[channelId: "telegram", peerId: "u"]]],
                multi ? tenant("acme") : null)

        then:
        result.isError()
        result.content() == MessagingMcpToolProvider.NOT_AUTHENTICATED
        0 * channelRegistry._
        0 * sessionManager._
        0 * gatewayService._

        where:
        [tool, multi] << [["list_channels", "send_message", "get_channel_status", "list_sessions",
                           "get_conversation", "broadcast_message", "agent_chat", "agent_chat_async"],
                          [false, true]].combinations()
    }

    def "repeated unauthenticated calls keep being refused"() {
        given:
        provider = createProvider(props(), null)

        expect:
        provider.execute("list_sessions", [:], null).content() == MessagingMcpToolProvider.NOT_AUTHENTICATED
        provider.execute("list_sessions", [:], null).content() == MessagingMcpToolProvider.NOT_AUTHENTICATED
    }

    def "a builder without a caller resolver refuses everything"() {
        given:
        provider = MessagingMcpToolProvider.builder()
                .channelRegistry(channelRegistry).gatewayService(gatewayService)
                .sessionManager(sessionManager).properties(props()).build()

        expect:
        provider.execute("list_channels", [:], null).content() == MessagingMcpToolProvider.NOT_AUTHENTICATED
    }

    def "unknown tool returns error"() {
        given:
        provider = createProvider()

        expect:
        provider.execute("unknown_tool", [:], null).content().contains("Unknown tool")
    }

    def "missing required params returns error"() {
        given:
        provider = createProvider()

        when:
        def result = provider.execute("send_message", [channelId: "telegram"], null)

        then:
        result.isError()
        result.content() == "Missing required parameter: peerId"
    }

    // ── list_channels / get_channel_status ──

    def "list_channels shows only allowed channels"() {
        given:
        provider = createProvider(props(allowedChannels: ['telegram']))
        channelRegistry.all() >> [mockAdapter("telegram", "Telegram", true, false),
                                  mockAdapter("slack", "Slack", false, true)]

        when:
        def body = json(provider.execute("list_channels", [:], null))

        then:
        body.count == 1
        body.channels[0].channelId == "telegram"
        body.channels[0].running == true
    }

    def "list_channels in multi-tenant mode shows the caller tenant's channels only"() {
        given:
        def p = props(allowedChannels: ['telegram', 'slack'],
                tenants: [acme: new TenantScope(['slack'], null)])
        provider = createProvider(p, caller("alice", "acme"), true)
        channelRegistry.all() >> [mockAdapter("telegram", "Telegram", true, false),
                                  mockAdapter("slack", "Slack", true, false)]

        when:
        def body = json(provider.execute("list_channels", [:], tenant("acme")))

        then:
        body.channels*.channelId == ["slack"]
    }

    def "get_channel_status for allowed adapter"() {
        given:
        provider = createProvider()
        channelRegistry.get("slack") >> Optional.of(mockAdapter("slack", "Slack", false, true))

        when:
        def body = json(provider.execute("get_channel_status", [channelId: "slack"], null))

        then:
        body.running == false
        body.displayName == "Slack"
    }

    def "get_channel_status refuses a channel outside the allow-list"() {
        given:
        provider = createProvider(props(allowedChannels: ['slack']))

        when:
        def result = provider.execute("get_channel_status", [channelId: "telegram"], null)

        then:
        result.content() == MessagingMcpToolProvider.CHANNEL_NOT_ALLOWED
        0 * channelRegistry._
    }

    def "get_channel_status for allowed but unregistered channel"() {
        given:
        provider = createProvider()
        channelRegistry.get("telegram") >> Optional.empty()

        expect:
        provider.execute("get_channel_status", [channelId: "telegram"], null).content().contains("Unknown channel")
    }

    // ── send_message ──

    def "send_message success with the send role"() {
        given:
        provider = createProvider()
        def adapter = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(adapter)
        adapter.sendMessage(_) >> new DeliveryResult.Success("msg-123")

        when:
        def result = provider.execute("send_message",
                [channelId: "telegram", peerId: "user-1", content: "Hello"], null)

        then:
        !result.isError()
        json(result).platformMessageId == "msg-123"
    }

    def "send_message without the send role is forbidden"() {
        given:
        provider = createProvider(props(), caller("bob", null, ["ROLE_SOMETHING_ELSE"]))

        when:
        def result = provider.execute("send_message",
                [channelId: "telegram", peerId: "user-1", content: "Hello"], null)

        then:
        result.content() == MessagingMcpToolProvider.FORBIDDEN
        0 * channelRegistry._
    }

    def "a blank send-role lets any authenticated caller send"() {
        given:
        provider = createProvider(props(sendRole: ""), caller("bob", null, []))
        def adapter = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(adapter)

        when:
        def result = provider.execute("send_message",
                [channelId: "telegram", peerId: "user-1", content: "Hello"], null)

        then:
        !result.isError()
        1 * adapter.sendMessage(_) >> new DeliveryResult.Success("m")
    }

    def "the send role matches with or without the ROLE_ prefix"() {
        given:
        provider = createProvider(props(sendRole: "MESSAGING_SENDER"), caller("bob", null, ["ROLE_MESSAGING_SENDER"]))
        def adapter = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(adapter)
        adapter.sendMessage(_) >> new DeliveryResult.Success("m")

        expect:
        !provider.execute("send_message", [channelId: "telegram", peerId: "u", content: "x"], null).isError()
    }

    def "send_message is refused when allowed-channels is empty"() {
        given:
        provider = createProvider(props(allowedChannels: []))

        when:
        def result = provider.execute("send_message",
                [channelId: "telegram", peerId: "user-1", content: "Hello"], null)

        then:
        result.content() == MessagingMcpToolProvider.CHANNEL_NOT_ALLOWED
        0 * channelRegistry._
    }

    def "send_message enforces the channel allow-list"() {
        given:
        provider = createProvider(props(allowedChannels: ['slack', 'email']))

        when:
        def result = provider.execute("send_message",
                [channelId: "telegram", peerId: "user-1", content: "Hello"], null)

        then:
        result.content() == MessagingMcpToolProvider.CHANNEL_NOT_ALLOWED
    }

    def "send_message enforces allowed-peers"() {
        given:
        provider = createProvider(props(allowedPeers: [telegram: ['111']]))
        def adapter = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(adapter)

        when:
        def denied = provider.execute("send_message", [channelId: "telegram", peerId: "222", content: "x"], null)
        def allowed = provider.execute("send_message", [channelId: "telegram", peerId: "111", content: "x"], null)

        then:
        denied.content() == MessagingMcpToolProvider.RECIPIENT_NOT_ALLOWED
        !allowed.isError()
        1 * adapter.sendMessage({ it.peerId() == "111" }) >> new DeliveryResult.Success("m")
    }

    def "send_message to allowed but unregistered channel"() {
        given:
        provider = createProvider()
        channelRegistry.get("telegram") >> Optional.empty()

        expect:
        provider.execute("send_message", [channelId: "telegram", peerId: "u", content: "x"], null)
                .content().contains("Unknown channel")
    }

    def "send_message delivery failure returns the error code but not the platform message"() {
        given:
        provider = createProvider()
        def adapter = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(adapter)
        adapter.sendMessage(_) >> new DeliveryResult.Failure("RATE_LIMIT", "token=abc123 Too many requests", true)

        when:
        def result = provider.execute("send_message",
                [channelId: "telegram", peerId: "user-1", content: "Hello"], null)

        then:
        result.isError()
        result.content().contains("RATE_LIMIT")
        !result.content().contains("abc123")
    }

    def "multi-tenant: send uses the caller tenant's allow-list, not the global one"() {
        given:
        def p = props(allowedChannels: ['telegram'],
                tenants: [acme: new TenantScope(['slack'], null)])
        provider = createProvider(p, caller("alice", "acme"), true)
        def slack = mockAdapter("slack", "Slack", true, false)
        channelRegistry.get("slack") >> Optional.of(slack)

        when:
        def viaGlobal = provider.execute("send_message", [channelId: "telegram", peerId: "u", content: "x"], tenant("acme"))
        def viaTenant = provider.execute("send_message", [channelId: "slack", peerId: "u", content: "x"], tenant("acme"))

        then:
        viaGlobal.content() == MessagingMcpToolProvider.CHANNEL_NOT_ALLOWED
        !viaTenant.isError()
        1 * slack.sendMessage(_) >> new DeliveryResult.Success("m")
    }

    def "multi-tenant: a tenant with no entry may send nothing"() {
        given:
        def p = props(tenants: [acme: new TenantScope(['telegram'], null)])
        provider = createProvider(p, caller("bob", "globex"), true)

        expect:
        provider.execute("send_message", [channelId: "telegram", peerId: "u", content: "x"], tenant("globex"))
                .content() == MessagingMcpToolProvider.CHANNEL_NOT_ALLOWED
    }

    def "multi-tenant: a principal bound to another tenant is refused"() {
        given:
        def p = props(tenants: [acme: new TenantScope(['telegram'], null), globex: new TenantScope(['telegram'], null)])
        provider = createProvider(p, caller("bob", "globex"), true)

        when:
        def result = provider.execute("send_message", [channelId: "telegram", peerId: "u", content: "x"], tenant("acme"))

        then:
        result.content() == MessagingMcpToolProvider.CROSS_TENANT
        0 * channelRegistry._
    }

    def "multi-tenant: no tenant context is refused"() {
        given:
        provider = createProvider(props(), caller("alice"), true)

        expect:
        provider.execute("list_sessions", [:], null).content() == MessagingMcpToolProvider.TENANT_REQUIRED
    }

    // ── broadcast_message ──

    def "broadcast_message with mixed delivery results"() {
        given:
        provider = createProvider()
        def telegramAdapter = mockAdapter("telegram", "Telegram", true, false)
        def slackAdapter = mockAdapter("slack", "Slack", true, false)
        channelRegistry.get("telegram") >> Optional.of(telegramAdapter)
        channelRegistry.get("slack") >> Optional.of(slackAdapter)
        telegramAdapter.sendMessage(_) >> new DeliveryResult.Success("t-1")
        slackAdapter.sendMessage(_) >> new DeliveryResult.Failure("ERR", "Slack internal detail", false)

        when:
        def body = json(provider.execute("broadcast_message", [
            recipients: [[channelId: "telegram", peerId: "user-1"], [channelId: "slack", peerId: "user-2"]],
            content: "Broadcast test"
        ], null))

        then:
        body.totalRecipients == 2
        body.successCount == 1
        body.failureCount == 1
        !body.failures[0].error.contains("internal detail")
    }

    def "broadcast_message without the send role is forbidden"() {
        given:
        provider = createProvider(props(), caller("bob", null, []))

        expect:
        provider.execute("broadcast_message", [recipients: [[channelId: "telegram", peerId: "u"]], content: "x"], null)
                .content() == MessagingMcpToolProvider.FORBIDDEN
    }

    def "broadcast_message enforces maxRecipientsPerBroadcast"() {
        given:
        provider = createProvider(props(maxRecipients: 2))

        when:
        def result = provider.execute("broadcast_message", [
            recipients: [[channelId: "telegram", peerId: "1"], [channelId: "telegram", peerId: "2"],
                         [channelId: "telegram", peerId: "3"]],
            content: "Too many"
        ], null)

        then:
        result.content().contains("Too many recipients")
        result.content().contains("exceeds maximum of 2")
    }

    def "single-tenant: one recipient outside the allow-list fails the whole broadcast and nothing is sent"() {
        given:
        provider = createProvider(props(allowedChannels: ['telegram']))
        def telegram = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(telegram)

        when:
        def result = provider.execute("broadcast_message", [
            recipients: [[channelId: "telegram", peerId: "1"], [channelId: "slack", peerId: "2"]],
            content: "x"
        ], null)

        then:
        result.isError()
        result.content().startsWith(MessagingMcpToolProvider.RECIPIENT_NOT_ALLOWED)
        result.content().contains("[1]")
        0 * telegram.sendMessage(_)
    }

    def "broadcast_message must not accept recipients from other tenants (SEV-005b)"() {
        given:
        def p = props(tenants: [acme  : new TenantScope(['telegram'], [telegram: ['acme-chat']]),
                                globex: new TenantScope(['telegram'], [telegram: ['globex-chat']])])
        provider = createProvider(p, caller("alice", "acme"), true)
        def telegram = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(telegram)

        when: "a recipient belongs to another tenant"
        def rejected = provider.execute("broadcast_message", [
            recipients: [[channelId: "telegram", peerId: "acme-chat"], [channelId: "telegram", peerId: "globex-chat"]],
            content: "x"
        ], tenant("acme"))

        then: "nothing is delivered"
        rejected.isError()
        rejected.content().startsWith(MessagingMcpToolProvider.CROSS_TENANT)
        0 * telegram.sendMessage(_)

        when: "every recipient is the caller tenant's"
        def accepted = provider.execute("broadcast_message", [
            recipients: [[channelId: "telegram", peerId: "acme-chat"]],
            content: "x"
        ], tenant("acme"))

        then:
        !accepted.isError()
        json(accepted).successCount == 1
        1 * telegram.sendMessage({ it.peerId() == "acme-chat" }) >> new DeliveryResult.Success("m")
    }

    def "broadcast_message rejects a recipient with a missing peerId"() {
        given:
        provider = createProvider()

        when:
        def result = provider.execute("broadcast_message", [recipients: [[channelId: "telegram"]], content: "x"], null)

        then:
        result.isError()
        0 * channelRegistry.get(_)
    }

    // ── list_sessions / get_conversation ──

    def "list_sessions without the read role shows only the caller's own sessions"() {
        given:
        provider = createProvider(props(), caller("alice", null, []))
        sessionManager.listSessions() >> [session(ownKey("alice")), session(ownKey("bob")),
                                          session("default:telegram:bot:12345")]

        when:
        def body = json(provider.execute("list_sessions", [:], null))

        then:
        body.count == 1
        body.sessions[0].sessionKey == ownKey("alice")
    }

    def "list_sessions with the read role shows every session in single-tenant mode"() {
        given:
        provider = createProvider(props(), caller("ops", null, [READER]))
        sessionManager.listSessions() >> [session(ownKey("alice")), session("default:telegram:bot:12345")]

        expect:
        json(provider.execute("list_sessions", [:], null)).count == 2
    }

    def "list_sessions with activeOnly filter"() {
        given:
        provider = createProvider(props(), caller("ops", null, [READER]))
        sessionManager.listActiveSessions() >> [session("key-1")]

        expect:
        json(provider.execute("list_sessions", [activeOnly: "true"], null)).count == 1
    }

    def "multi-tenant: list_sessions never shows another tenant's sessions, even with the read role"() {
        given:
        provider = createProvider(props(), caller("ops", "acme", [READER]), true)
        sessionManager.listSessions() >> [session("default:telegram:bot:1", "acme"),
                                          session("default:telegram:bot:2", "globex"),
                                          session("default:telegram:bot:3", null)]

        when:
        def body = json(provider.execute("list_sessions", [:], tenant("acme")))

        then:
        body.sessions*.sessionKey == ["default:telegram:bot:1"]
    }

    def "multi-tenant: list_sessions without the read role shows own sessions in own tenant only"() {
        given:
        provider = createProvider(props(), caller("alice", "acme", []), true)
        sessionManager.listSessions() >> [session(ownKey("alice"), "acme"), session(ownKey("alice"), "globex"),
                                          session(ownKey("bob"), "acme")]

        when:
        def body = json(provider.execute("list_sessions", [:], tenant("acme")))

        then:
        body.count == 1
    }

    def "get_conversation returns the caller's own session"() {
        given:
        provider = createProvider(props(), caller("alice", null, []))
        def s = session(ownKey("alice"))
                .withMessage(new UserMessage("m1", Instant.now(), "Hello", "sender-1", Map.of()))
                .withMessage(new AssistantMessage("m2", Instant.now(), "Hi there", "claude-3", null, Map.of()))
        sessionManager.get(ownKey("alice")) >> Optional.of(s)

        when:
        def body = json(provider.execute("get_conversation", [sessionKey: ownKey("alice")], null))

        then:
        body.count == 2
        body.messages[0].role == "user"
        body.messages[1].role == "assistant"
    }

    def "get_conversation of someone else's session looks exactly like a missing one"() {
        given:
        provider = createProvider(props(), caller("alice", null, []))
        sessionManager.get("default:telegram:bot:12345") >> Optional.of(session("default:telegram:bot:12345"))
        sessionManager.get("nonexistent") >> Optional.empty()

        expect:
        provider.execute("get_conversation", [sessionKey: "default:telegram:bot:12345"], null).content() ==
                MessagingMcpToolProvider.SESSION_NOT_FOUND
        provider.execute("get_conversation", [sessionKey: "nonexistent"], null).content() ==
                MessagingMcpToolProvider.SESSION_NOT_FOUND
    }

    def "get_conversation with the read role reads any session and respects limit"() {
        given:
        provider = createProvider(props(), caller("ops", null, [READER]))
        def s = session("default:telegram:bot:12345")
        5.times { i -> s = s.withMessage(new UserMessage("m$i", Instant.now(), "msg $i", "sender", Map.of())) }
        sessionManager.get("default:telegram:bot:12345") >> Optional.of(s)

        when:
        def body = json(provider.execute("get_conversation", [sessionKey: "default:telegram:bot:12345", limit: 2], null))

        then:
        body.count == 2
        body.totalMessages == 5
    }

    def "multi-tenant: get_conversation of another tenant's session is not found, even with the read role"() {
        given:
        provider = createProvider(props(), caller("ops", "acme", [READER]), true)
        sessionManager.get("k") >> Optional.of(session("k", "globex"))

        expect:
        provider.execute("get_conversation", [sessionKey: "k"], tenant("acme")).content() ==
                MessagingMcpToolProvider.SESSION_NOT_FOUND
    }

    // ── agent_chat ──

    def "agent_chat keys the session by the authenticated principal, not a caller-chosen peer"() {
        given:
        provider = createProvider(props(), caller("alice", null, []))
        def response = new AssistantMessage("r1", Instant.now(), "Agent response", "claude-3", null, Map.of())

        when:
        def result = provider.execute("agent_chat", [content: "Hello agent", peerId: "victim"], null)

        then:
        1 * gatewayService.handleSync("mcp", "mcp", MessagingAccessPolicy.mcpPeerId("alice"), "Hello agent") >> response
        json(result).response == "Agent response"
    }

    def "agent_chat runs the agent under at most the configured tool profile"() {
        given:
        provider = createProvider(props(), caller("alice"))
        ToolProfile seen = null
        gatewayService.handleSync(*_) >> {
            seen = ToolProfileHolder.get()
            new AssistantMessage("r1", Instant.now(), "ok", "m", null, Map.of())
        }
        ToolProfileHolder.set(ToolProfile.FULL)

        when:
        provider.execute("agent_chat", [content: "hi"], null)

        then:
        seen == ToolProfile.MINIMAL
        ToolProfileHolder.get() == ToolProfile.FULL
    }

    def "agent_chat refuses a channelId that could forge the session-key structure"() {
        given:
        provider = createProvider()

        when:
        def result = provider.execute("agent_chat", [content: "hi", channelId: "telegram:mcp:x"], null)

        then:
        result.content() == "Invalid channelId"
        0 * gatewayService._
    }

    def "agent_chat requires the chat role when one is configured"() {
        given:
        provider = createProvider(props(chatRole: "ROLE_CHAT"), caller("alice", null, []))

        when:
        def result = provider.execute("agent_chat", [content: "hi"], null)

        then:
        result.content() == MessagingMcpToolProvider.FORBIDDEN
        0 * gatewayService._
    }

    def "agent_chat with delivery requires the send role and checks the allow-list before running the agent"() {
        given:
        provider = createProvider(props(allowedChannels: ['telegram']), c)

        when:
        def result = provider.execute("agent_chat",
                [content: "Hello", channelId: channel, peerId: "user-1", deliverToChannel: "true"], null)

        then:
        result.content() == expected
        0 * gatewayService._

        where:
        c                         | channel    || expected
        caller("alice", null, []) | "telegram" || MessagingMcpToolProvider.FORBIDDEN
        caller("alice")           | "slack"    || MessagingMcpToolProvider.CHANNEL_NOT_ALLOWED
    }

    def "agent_chat with channel delivery"() {
        given:
        provider = createProvider()
        def response = new AssistantMessage("r1", Instant.now(), "Agent response", "claude-3", null, Map.of())
        def adapter = mockAdapter("telegram", "Telegram", true, false)
        gatewayService.handleSync("telegram", "mcp", MessagingAccessPolicy.mcpPeerId("alice"), "Hello") >> response
        channelRegistry.get("telegram") >> Optional.of(adapter)

        when:
        def result = provider.execute("agent_chat",
                [content: "Hello", channelId: "telegram", peerId: "user-1", deliverToChannel: "true"], null)

        then:
        !result.isError()
        json(result).delivered == true
        1 * adapter.sendMessage({ it.peerId() == "user-1" }) >> new DeliveryResult.Success("out-1")
    }

    // ── agent_chat_async ──

    def "agent_chat_async returns acceptance and keys the session by principal"() {
        given:
        provider = createProvider()
        gatewayService.handleAsync(_, _) >> CompletableFuture.completedFuture(
                new AssistantMessage("r1", Instant.now(), "Response", "claude-3", null, Map.of()))
        def adapter = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(adapter)

        when:
        def body = json(provider.execute("agent_chat_async",
                [content: "Async hello", channelId: "telegram", peerId: "user-1"], null))

        then:
        body.accepted == true
        body.sessionKey == ownKey("alice", "telegram")
        1 * adapter.sendMessage(_) >> new DeliveryResult.Success("m")
    }

    def "agent_chat_async enforces the channel allow-list"() {
        given:
        provider = createProvider(props(allowedChannels: ['email']))

        when:
        def result = provider.execute("agent_chat_async",
                [content: "Hello", channelId: "telegram", peerId: "user-1"], null)

        then:
        result.content() == MessagingMcpToolProvider.CHANNEL_NOT_ALLOWED
        0 * gatewayService._
    }

    def "agent_chat_async without the send role is forbidden"() {
        given:
        provider = createProvider(props(), caller("alice", null, []))

        expect:
        provider.execute("agent_chat_async", [content: "x", channelId: "telegram", peerId: "u"], null)
                .content() == MessagingMcpToolProvider.FORBIDDEN
    }

    def "multi-tenant: agent_chat_async delivers on another thread with the caller's tenant"() {
        given:
        def p = props(tenants: [acme: new TenantScope(['telegram'], null)])
        provider = createProvider(p, caller("alice", "acme"), true)
        def future = new CompletableFuture<AssistantMessage>()
        gatewayService.handleAsync(_, _) >> future
        def adapter = mockAdapter("telegram", "Telegram", true, false)
        channelRegistry.get("telegram") >> Optional.of(adapter)
        String seenTenant = null
        def delivered = new CountDownLatch(1)
        adapter.sendMessage(_) >> {
            seenTenant = TenantContextHolder.get()?.getTenantId()
            delivered.countDown()
            new DeliveryResult.Success("m")
        }

        when:
        def result = provider.execute("agent_chat_async",
                [content: "hi", channelId: "telegram", peerId: "u"], tenant("acme"))
        Thread.start {
            future.complete(new AssistantMessage("r1", Instant.now(), "done", "m", null, Map.of()))
        }.join()

        then:
        !result.isError()
        delivered.await(5, TimeUnit.SECONDS)
        seenTenant == "acme"
    }

    // ── errors and tenant propagation ──

    def "exception messages are never returned to the caller"() {
        given:
        provider = createProvider(props(), caller("ops", null, [READER]))
        sessionManager.listSessions() >> { throw new IllegalArgumentException("jdbc:postgresql://db/secret password=hunter2") }

        when:
        def result = provider.execute("list_sessions", [:], null)

        then:
        result.isError()
        result.content() == MessagingMcpToolProvider.GENERIC_FAILURE
    }

    def "execute() sets TenantContextHolder for the duration of the call and restores it (SEV-005)"() {
        given:
        provider = createProvider(props(), caller("alice", "inner-tenant"), true)
        TenantContextHolder.set(tenant("outer-tenant"))
        def observedInsideCall = new String[1]
        sessionManager.listSessions() >> {
            observedInsideCall[0] = TenantContextHolder.get()?.getTenantId()
            return []
        }

        when:
        provider.execute("list_sessions", [:], tenant("inner-tenant"))

        then:
        observedInsideCall[0] == "inner-tenant"
        TenantContextHolder.get()?.getTenantId() == "outer-tenant"
    }

    def "withCallerResolver returns a provider that uses the new resolver"() {
        given:
        provider = createProvider(props(), null)
        sessionManager.listSessions() >> []

        when:
        def other = provider.withCallerResolver(resolverFor(caller("local")))

        then:
        provider.execute("list_sessions", [:], null).content() == MessagingMcpToolProvider.NOT_AUTHENTICATED
        !other.execute("list_sessions", [:], null).isError()
    }

    // ── helpers ──

    private ChannelAdapter mockAdapter(String id, String name, boolean running, boolean streaming) {
        def adapter = Mock(ChannelAdapter)
        adapter.channelId() >> id
        adapter.displayName() >> name
        adapter.isRunning() >> running
        adapter.supportsStreaming() >> streaming
        return adapter
    }
}
