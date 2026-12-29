package io.jaiclaw.messaging.security

import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier
import io.jaiclaw.core.tenant.DefaultTenantContext
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import spock.lang.Specification

class SpringSecurityMessagingCallerResolverSpec extends Specification {

    def cleanup() {
        SecurityContextHolder.clearContext()
    }

    def "no authentication resolves no caller"() {
        expect:
        new SpringSecurityMessagingCallerResolver(null).currentCaller().isEmpty()
    }

    def "an anonymous token does not count as a caller"() {
        given:
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", [new SimpleGrantedAuthority("ROLE_ANONYMOUS")]))

        expect:
        new SpringSecurityMessagingCallerResolver(null).currentCaller().isEmpty()
    }

    def "an unauthenticated token does not count as a caller"() {
        given:
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.unauthenticated("alice", "pw"))

        expect:
        new SpringSecurityMessagingCallerResolver(null).currentCaller().isEmpty()
    }

    def "an authenticated principal resolves with its authorities and the authenticated tenant"() {
        given:
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                "alice", null, [new SimpleGrantedAuthority("ROLE_MESSAGING_SENDER")]))
        AuthenticatedTenantSupplier supplier = { -> Optional.of(new DefaultTenantContext("acme", "Acme")) }

        when:
        MessagingCaller caller = new SpringSecurityMessagingCallerResolver(supplier).currentCaller().get()

        then:
        caller.principal() == "alice"
        caller.tenantId() == "acme"
        caller.authorities() == ["ROLE_MESSAGING_SENDER"] as Set
    }

    def "without a tenant supplier the caller carries no tenant"() {
        given:
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated("alice", null, []))

        expect:
        new SpringSecurityMessagingCallerResolver(null).currentCaller().get().tenantId() == null
    }

    def "detect picks the Spring Security resolver when Spring Security is present"() {
        expect:
        MessagingCallerResolvers.detect(null) instanceof SpringSecurityMessagingCallerResolver
    }
}
