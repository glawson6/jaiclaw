package io.jaiclaw.config.security

import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.MapPropertySource
import spock.lang.Specification

class MethodSecurityGateCheckSpec extends Specification {

    static class GuardedController {}

    static class FakeInterceptor {}

    GenericApplicationContext ctx = new GenericApplicationContext()

    def cleanup() {
        ctx.close()
    }

    private MethodSecurityGateCheck check(boolean securityPresent) {
        ctx.refresh()
        return new MethodSecurityGateCheck(GuardedController, ["DELETE /x"], ctx) {
            @Override
            boolean springSecurityPresent() { securityPresent }
        }
    }

    private void registerController() {
        ctx.registerBean("guardedController", GuardedController)
    }

    private void enableMethodSecurity() {
        ctx.registerBean(MethodSecurityGateCheck.PRE_AUTHORIZE_INTERCEPTOR_BEAN, FakeInterceptor)
    }

    private void securityMode(String mode) {
        ctx.environment.propertySources.addFirst(
                new MapPropertySource("test", ["jaiclaw.security.mode": mode]))
    }

    def "reports nothing when the guarded controller is not registered"() {
        expect:
        check(false).check() == MethodSecurityGateCheck.Status.NOT_REGISTERED
    }

    def "Spring Security absent: gates inert, routes open"() {
        given:
        registerController()

        expect:
        check(false).check() == MethodSecurityGateCheck.Status.INERT_NO_SPRING_SECURITY
    }

    def "Spring Security present without method security: gates inert, routes open"() {
        given:
        registerController()

        expect:
        check(true).check() == MethodSecurityGateCheck.Status.INERT_NO_METHOD_SECURITY
    }

    def "method security with an authenticating mode: enforced"() {
        given:
        registerController()
        enableMethodSecurity()
        securityMode(mode)

        expect:
        check(true).check() == MethodSecurityGateCheck.Status.ENFORCED

        where:
        mode << ["api-key", "jwt", "oidc"]
    }

    def "method security with no mode set defaults to api-key: enforced"() {
        given:
        registerController()
        enableMethodSecurity()

        expect:
        check(true).check() == MethodSecurityGateCheck.Status.ENFORCED
    }

    def "mode=none: every caller is anonymous, so the gated routes deny all"() {
        given:
        registerController()
        enableMethodSecurity()
        securityMode("none")

        expect:
        check(true).check() == MethodSecurityGateCheck.Status.DENY_ALL_ANONYMOUS_MODE
    }
}
