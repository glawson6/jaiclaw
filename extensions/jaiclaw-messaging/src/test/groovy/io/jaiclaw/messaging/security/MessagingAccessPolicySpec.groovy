package io.jaiclaw.messaging.security

import io.jaiclaw.core.model.Session
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.messaging.config.MessagingMcpProperties
import io.jaiclaw.messaging.config.MessagingMcpProperties.TenantScope
import spock.lang.Specification

class MessagingAccessPolicySpec extends Specification {

    private static MessagingAccessPolicy policy(boolean multi, MessagingMcpProperties p = MessagingMcpProperties.defaults()) {
        new MessagingAccessPolicy(p, new TenantGuard(new TenantProperties(multi ? TenantMode.MULTI : TenantMode.SINGLE, "default")))
    }

    private static MessagingCaller caller(List<String> roles) {
        new MessagingCaller("alice", null, roles as Set)
    }

    def "role matching: exact, ROLE_ prefix either way, blank = any authenticated, null caller = never"() {
        given:
        MessagingAccessPolicy p = policy(false)

        expect:
        p.hasRole(caller(granted), role) == expected

        where:
        granted                   | role                    || expected
        ["ROLE_MESSAGING_SENDER"] | "ROLE_MESSAGING_SENDER" || true
        ["MESSAGING_SENDER"]      | "ROLE_MESSAGING_SENDER" || true
        ["ROLE_MESSAGING_SENDER"] | "MESSAGING_SENDER"      || true
        ["ROLE_OTHER"]            | "ROLE_MESSAGING_SENDER" || false
        []                        | ""                      || true
        []                        | null                    || true
    }

    def "a null caller never has a role, not even a blank one"() {
        expect:
        !policy(false).hasRole(null, "")
    }

    def "single-tenant scope is the global allow-list; multi-tenant uses only the tenant entry"() {
        given:
        MessagingMcpProperties p = new MessagingMcpProperties(true, ["telegram"], null,
                [acme: new TenantScope(["slack"], null)], null, null, null, null, null, null)

        expect:
        policy(false, p).scopeFor(null).allowedChannels() == ["telegram"]
        policy(true, p).scopeFor("acme").allowedChannels() == ["slack"]
        policy(true, p).scopeFor("globex").allowedChannels().isEmpty()
        policy(true, p).scopeFor(null).allowedChannels().isEmpty()
    }

    def "mcpPeerId is injective and contains no colon"() {
        expect:
        MessagingAccessPolicy.mcpPeerId("a:b") != MessagingAccessPolicy.mcpPeerId("a_b")
        !MessagingAccessPolicy.mcpPeerId("auth0|x:y:z").contains(":")
    }

    def "ownsSession matches only the caller's MCP sessions"() {
        given:
        MessagingAccessPolicy p = policy(false)
        MessagingCaller alice = caller([])
        String peer = MessagingAccessPolicy.mcpPeerId("alice")

        expect:
        p.ownsSession(alice, Session.create("1", "default:mcp:mcp:" + peer, "default"))
        p.ownsSession(alice, Session.create("1", "default:telegram:mcp:" + peer, "default"))
        !p.ownsSession(alice, Session.create("1", "default:telegram:bot:" + peer, "default"))
        !p.ownsSession(alice, Session.create("1", "default:mcp:mcp:" + MessagingAccessPolicy.mcpPeerId("bob"), "default"))
        !p.ownsSession(alice, Session.create("1", "garbage", "default"))
    }

    def "multi-tenant canRead requires the session's tenant to match"() {
        given:
        MessagingAccessPolicy p = policy(true)
        MessagingCaller reader = caller([MessagingMcpProperties.DEFAULT_READ_ROLE])

        expect:
        p.canRead(reader, Session.create("1", "k", "default", "acme"), "acme")
        !p.canRead(reader, Session.create("1", "k", "default", "globex"), "acme")
        !p.canRead(reader, Session.create("1", "k", "default", null), "acme")
    }

    def "single-tenant canRead ignores the tenant id"() {
        expect:
        policy(false).canRead(caller([MessagingMcpProperties.DEFAULT_READ_ROLE]),
                Session.create("1", "k", "default", null), null)
    }
}
