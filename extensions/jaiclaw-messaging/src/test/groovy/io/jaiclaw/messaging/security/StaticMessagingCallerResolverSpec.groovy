package io.jaiclaw.messaging.security

import io.jaiclaw.messaging.config.MessagingMcpProperties
import spock.lang.Specification

class StaticMessagingCallerResolverSpec extends Specification {

    def "unconfigured stdio principal resolves no caller"() {
        expect:
        new StaticMessagingCallerResolver(MessagingMcpProperties.Stdio.defaults()).currentCaller().isEmpty()
        new StaticMessagingCallerResolver(new MessagingMcpProperties.Stdio("  ", "acme", ["R"])).currentCaller().isEmpty()
        new StaticMessagingCallerResolver(null).currentCaller().isEmpty()
    }

    def "configured stdio principal resolves with its tenant and roles"() {
        when:
        MessagingCaller c = new StaticMessagingCallerResolver(
                new MessagingMcpProperties.Stdio("local-operator", "acme", ["ROLE_MESSAGING_SENDER"])).currentCaller().get()

        then:
        c.principal() == "local-operator"
        c.tenantId() == "acme"
        c.authorities() == ["ROLE_MESSAGING_SENDER"] as Set
    }
}
