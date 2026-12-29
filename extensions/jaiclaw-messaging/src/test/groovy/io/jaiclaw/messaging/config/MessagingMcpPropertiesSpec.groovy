package io.jaiclaw.messaging.config

import io.jaiclaw.core.tool.ToolProfile
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import spock.lang.Specification

class MessagingMcpPropertiesSpec extends Specification {

    private static MessagingMcpProperties bind(Map<String, String> values) {
        new Binder([new MapConfigurationPropertySource(values)] as List<org.springframework.boot.context.properties.source.ConfigurationPropertySource>)
                .bind("jaiclaw.messaging", MessagingMcpProperties).get()
    }

    def "defaults are off and fail closed"() {
        when:
        MessagingMcpProperties p = MessagingMcpProperties.defaults()

        then:
        !p.enabled()
        p.allowedChannels().isEmpty()
        p.tenants().isEmpty()
        p.maxRecipientsPerBroadcast() == 50
        p.sendRole() == "ROLE_MESSAGING_SENDER"
        p.readRole() == "ROLE_MESSAGING_READER"
        p.chatRole() == ""
        p.agentChatToolProfile() == ToolProfile.MINIMAL
        !p.stdio().configured()
        !p.singleTenantScope().isChannelAllowed("telegram")
    }

    def "only enabled set binds the secure defaults, including max recipients"() {
        when:
        MessagingMcpProperties p = bind(["jaiclaw.messaging.enabled": "true"])

        then:
        p.enabled()
        p.maxRecipientsPerBroadcast() == 50
        p.sendRole() == "ROLE_MESSAGING_SENDER"
        p.allowedChannels().isEmpty()
    }

    def "full configuration binds, and an explicit blank role is kept"() {
        when:
        MessagingMcpProperties p = bind([
                "jaiclaw.messaging.enabled"                          : "true",
                "jaiclaw.messaging.allowed-channels[0]"              : "telegram",
                "jaiclaw.messaging.allowed-peers.telegram[0]"        : "111",
                "jaiclaw.messaging.tenants.acme.allowed-channels[0]" : "slack",
                "jaiclaw.messaging.tenants.acme.allowed-peers.slack[0]": "U1",
                "jaiclaw.messaging.max-recipients-per-broadcast"     : "5",
                "jaiclaw.messaging.send-role"                        : "",
                "jaiclaw.messaging.read-role"                        : "ROLE_OPS",
                "jaiclaw.messaging.agent-chat-tool-profile"          : "messaging",
                "jaiclaw.messaging.stdio.principal"                  : "local",
                "jaiclaw.messaging.stdio.roles[0]"                   : "ROLE_MESSAGING_SENDER"])

        then:
        p.allowedChannels() == ["telegram"]
        p.singleTenantScope().isRecipientAllowed("telegram", "111")
        !p.singleTenantScope().isRecipientAllowed("telegram", "222")
        p.tenants().acme.isRecipientAllowed("slack", "U1")
        !p.tenants().acme.isRecipientAllowed("slack", "U2")
        p.maxRecipientsPerBroadcast() == 5
        p.sendRole() == ""
        p.readRole() == "ROLE_OPS"
        p.agentChatToolProfile() == ToolProfile.MESSAGING
        p.stdio().configured()
        p.stdio().roles() == ["ROLE_MESSAGING_SENDER"]
    }

    def "a channel without an allowed-peers entry allows any recipient on it"() {
        expect:
        new MessagingMcpProperties.TenantScope(["telegram"], null).isRecipientAllowed("telegram", "anyone")
        !new MessagingMcpProperties.TenantScope(["telegram"], null).isRecipientAllowed("slack", "anyone")
        !MessagingMcpProperties.TenantScope.none().isChannelAllowed("telegram")
    }

    def "every properties record exposes exactly one public constructor (Boot 4 record-binder rule)"() {
        expect:
        type.getConstructors().length == 1

        where:
        type << [MessagingMcpProperties, MessagingMcpProperties.TenantScope, MessagingMcpProperties.Stdio]
    }
}
