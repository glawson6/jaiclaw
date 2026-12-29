package io.jaiclaw.pipeline.authoring

import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import spock.lang.Specification

class PipelineAuthzExpressionsSpec extends Specification {

    // Explicit non-blank roles for tests that need real gating behaviour.
    // (The DEFAULT is now blank so backward-compat with api-key deployments
    // is preserved after @EnableMethodSecurity was turned on.)
    PipelineAuthoringProperties.Roles configuredRoles = new PipelineAuthoringProperties.Roles(
            "ROLE_PIPELINE_VIEWER",
            "ROLE_PIPELINE_AUTHOR",
            "ROLE_PIPELINE_DEPLOYER",
            "ROLE_PIPELINE_RUNNER")
    PipelineAuthzExpressions authz = new PipelineAuthzExpressions(configuredRoles)

    def cleanup() {
        SecurityContextHolder.clearContext()
    }

    def "unauthenticated principal denies every role check when roles are configured"() {
        expect:
        !authz.viewer()
        !authz.author()
        !authz.deployer()
        !authz.runner()
    }

    def "principal with matching authority passes"() {
        given:
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
                "alice", "n/a",
                [new SimpleGrantedAuthority("ROLE_PIPELINE_DEPLOYER")])

        expect:
        authz.deployer()
        !authz.author()
    }

    def "DEFAULT is now blank (backward compat with api-key principals with zero authorities)"() {
        expect:
        PipelineAuthoringProperties.Roles.DEFAULT.viewer() == ""
        PipelineAuthoringProperties.Roles.DEFAULT.author() == ""
        PipelineAuthoringProperties.Roles.DEFAULT.deployer() == ""
        PipelineAuthoringProperties.Roles.DEFAULT.runner() == ""
    }

    def "blank role config allows any authenticated principal"() {
        given:
        PipelineAuthoringProperties.Roles blank = new PipelineAuthoringProperties.Roles(
                "", "", "", "")
        PipelineAuthzExpressions permissive = new PipelineAuthzExpressions(blank)
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
                "alice", "n/a", [new SimpleGrantedAuthority("ROLE_ANYTHING")])

        expect:
        permissive.viewer()
        permissive.author()
        permissive.deployer()
        permissive.runner()
    }

    def "blank role denies unauthenticated callers (SEV-005 — blank means any AUTHENTICATED principal)"() {
        given:
        PipelineAuthzExpressions blankRoles = new PipelineAuthzExpressions(
                new PipelineAuthoringProperties.Roles("", "", "", ""))
        SecurityContextHolder.clearContext()

        expect:
        !blankRoles.viewer()
        !blankRoles.author()
        !blankRoles.deployer()
        !blankRoles.runner()
    }

    def "blank role denies the anonymous token installed under mode=none / permitAll"() {
        given:
        PipelineAuthzExpressions blankRoles = new PipelineAuthzExpressions(PipelineAuthoringProperties.Roles.DEFAULT)
        AnonymousAuthenticationToken anonymous = new AnonymousAuthenticationToken(
                "key", "anonymousUser", [new SimpleGrantedAuthority("ROLE_ANONYMOUS")])
        SecurityContextHolder.context.authentication = anonymous

        expect: "the anonymous token claims to be authenticated, and must still be refused"
        anonymous.isAuthenticated()
        !blankRoles.viewer()
        !blankRoles.author()
        !blankRoles.deployer()
        !blankRoles.runner()
    }

    def "configured roles deny the anonymous token even when it carries the authority"() {
        given:
        SecurityContextHolder.context.authentication = new AnonymousAuthenticationToken(
                "key", "anonymousUser", [new SimpleGrantedAuthority("ROLE_PIPELINE_DEPLOYER")])

        expect:
        !authz.deployer()
    }

    def "blank role denies a principal whose token is not authenticated"() {
        given:
        PipelineAuthzExpressions blankRoles = new PipelineAuthzExpressions(PipelineAuthoringProperties.Roles.DEFAULT)
        SecurityContextHolder.context.authentication =
                UsernamePasswordAuthenticationToken.unauthenticated("alice", "pw")

        expect:
        !blankRoles.deployer()
    }

    def "null roles fall back to blank DEFAULT (any authenticated caller passes)"() {
        given:
        PipelineAuthzExpressions withNull = new PipelineAuthzExpressions(null)
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
                "alice", "n/a",
                [new SimpleGrantedAuthority("ROLE_PIPELINE_AUTHOR")])

        expect:
        withNull.author()
        withNull.deployer()  // Blank DEFAULT.deployer allows any authenticated principal
    }
}
