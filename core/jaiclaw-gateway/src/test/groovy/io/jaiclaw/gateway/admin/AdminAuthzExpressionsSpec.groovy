package io.jaiclaw.gateway.admin

import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import spock.lang.Specification

class AdminAuthzExpressionsSpec extends Specification {

    def cleanup() {
        SecurityContextHolder.clearContext()
    }

    def "DEFAULT admin role is blank (backward compat with api-key principals)"() {
        expect:
        AdminAuthzProperties.Roles.DEFAULT.admin() == ""
    }

    def "blank config allows any authenticated principal regardless of authorities"() {
        given:
        def authz = new AdminAuthzExpressions(AdminAuthzProperties.Roles.DEFAULT)
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
                "api-key-user", "n/a", [])

        expect:
        authz.admin()
    }

    def "configured role passes when principal has matching authority"() {
        given:
        def authz = new AdminAuthzExpressions(new AdminAuthzProperties.Roles("JAICLAW_ADMIN"))
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
                "alice", "n/a", [new SimpleGrantedAuthority("JAICLAW_ADMIN")])

        expect:
        authz.admin()
    }

    def "configured role denies principals without the authority"() {
        given:
        def authz = new AdminAuthzExpressions(new AdminAuthzProperties.Roles("JAICLAW_ADMIN"))
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
                "alice", "n/a", [new SimpleGrantedAuthority("ROLE_USER")])

        expect:
        !authz.admin()
    }

    def "configured role denies unauthenticated callers"() {
        given:
        def authz = new AdminAuthzExpressions(new AdminAuthzProperties.Roles("JAICLAW_ADMIN"))
        SecurityContextHolder.clearContext()

        expect:
        !authz.admin()
    }

    def "null roles fall back to blank DEFAULT"() {
        given:
        def authz = new AdminAuthzExpressions(null)
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
                "api-key-user", "n/a", [])

        expect:
        authz.admin()
    }

    // ── SEV-005: a blank role means "any authenticated principal", never "anyone" ──

    def "blank role denies a caller with no authentication at all"() {
        given:
        def authz = new AdminAuthzExpressions(AdminAuthzProperties.Roles.DEFAULT)
        SecurityContextHolder.clearContext()

        expect:
        !authz.admin()
    }

    def "blank role denies the anonymous token installed under mode=none / permitAll"() {
        given:
        def authz = new AdminAuthzExpressions(AdminAuthzProperties.Roles.DEFAULT)
        AnonymousAuthenticationToken anonymous = new AnonymousAuthenticationToken(
                "key", "anonymousUser", [new SimpleGrantedAuthority("ROLE_ANONYMOUS")])
        SecurityContextHolder.context.authentication = anonymous

        expect: "the anonymous token claims to be authenticated, and must still be refused"
        anonymous.isAuthenticated()
        !authz.admin()
    }

    def "configured role denies the anonymous token even when it carries the authority"() {
        given:
        def authz = new AdminAuthzExpressions(new AdminAuthzProperties.Roles("ROLE_ANONYMOUS"))
        SecurityContextHolder.context.authentication = new AnonymousAuthenticationToken(
                "key", "anonymousUser", [new SimpleGrantedAuthority("ROLE_ANONYMOUS")])

        expect:
        !authz.admin()
    }

    def "blank role denies a principal whose token is not authenticated"() {
        given:
        def authz = new AdminAuthzExpressions(AdminAuthzProperties.Roles.DEFAULT)
        SecurityContextHolder.context.authentication =
                UsernamePasswordAuthenticationToken.unauthenticated("alice", "pw")

        expect:
        !authz.admin()
    }
}
