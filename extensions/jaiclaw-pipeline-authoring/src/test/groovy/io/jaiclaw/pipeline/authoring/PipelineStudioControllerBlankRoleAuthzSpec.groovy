package io.jaiclaw.pipeline.authoring

import io.jaiclaw.pipeline.validation.PipelineValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import spock.lang.Specification

/**
 * SEV-005 regression guard through real method security: with the shipped
 * blank role defaults, {@code @PreAuthorize} on {@link PipelineStudioController}
 * admits any authenticated principal and refuses anonymous callers — the
 * anonymous token Spring Security installs under {@code mode=none} included.
 */
@SpringBootTest(classes = [PipelineStudioControllerBlankRoleAuthzSpec.Config])
@Import(PipelineStudioControllerBlankRoleAuthzSpec.Config)
class PipelineStudioControllerBlankRoleAuthzSpec extends Specification {

    @Autowired PipelineStudioController controller

    def cleanup() {
        SecurityContextHolder.clearContext()
    }

    def "blank roles: an anonymous caller is denied"() {
        given:
        SecurityContextHolder.context.authentication = new AnonymousAuthenticationToken(
                "key", "anonymousUser", [new SimpleGrantedAuthority("ROLE_ANONYMOUS")])

        when:
        controller.listDrafts()

        then:
        thrown(AccessDeniedException)
    }

    def "blank roles: an authenticated api-key principal with zero authorities passes"() {
        given:
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
                "api-key-user", "n/a", [])

        when:
        List<PipelineDraft> drafts = controller.listDrafts()

        then:
        noExceptionThrown()
        drafts.isEmpty()
    }

    @Configuration
    @EnableMethodSecurity
    static class Config {

        @Bean
        PipelineAuthzExpressions pipelineAuthzExpressions() {
            return new PipelineAuthzExpressions(PipelineAuthoringProperties.Roles.DEFAULT)
        }

        @Bean
        PipelineDraftStore draftStore() {
            return new PipelineStudioControllerAuthzSpec.NoopDraftStore()
        }

        @Bean
        PipelineCatalogService catalogService() {
            return new PipelineCatalogService(null, null)
        }

        @Bean
        PipelineValidator pipelineValidator() {
            return new PipelineStudioControllerAuthzSpec.NoopValidator()
        }

        @Bean
        PipelineStudioController pipelineStudioController(PipelineDraftStore d,
                                                          PipelineCatalogService c,
                                                          PipelineValidator v) {
            return new PipelineStudioController(d, c, v)
        }
    }
}
