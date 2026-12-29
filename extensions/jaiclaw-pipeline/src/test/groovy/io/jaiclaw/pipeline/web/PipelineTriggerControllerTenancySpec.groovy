package io.jaiclaw.pipeline.web

import io.jaiclaw.core.ops.EmergencyStop
import io.jaiclaw.core.tenant.DefaultTenantContext
import io.jaiclaw.core.tenant.TenantContextHolder
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.pipeline.PipelineProperties
import io.jaiclaw.pipeline.PipelineProperties.HttpTriggerProperties
import io.jaiclaw.pipeline.gateway.PipelineExecutionHandle
import io.jaiclaw.pipeline.gateway.PipelineGateway
import io.jaiclaw.pipeline.tracking.PipelineExecutionTracker
import io.jaiclaw.security.authn.JaiClawAuthentication
import io.jaiclaw.security.authn.SecurityContextAuthenticatedTenantSupplier
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import spock.lang.Specification
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * SEV-001: in multi-tenant mode {@code POST /trigger} runs as the authenticated
 * principal's tenant. A caller-named foreign tenant — header or body — is a 403
 * unless the principal holds {@code tenant-override-role}. Single-tenant mode
 * passes the caller value through unchanged.
 *
 * <p>Wires the real chain: {@link JaiClawAuthentication} in the
 * {@link SecurityContextHolder}, {@link SecurityContextAuthenticatedTenantSupplier}
 * and {@link CallerAuthorities#detect()}.
 */
class PipelineTriggerControllerTenancySpec extends Specification {

    PipelineGateway gateway = Mock()
    ObjectProvider<PipelineExecutionTracker> trackerProvider = Mock()
    PipelineExecutionHandle handle = new PipelineExecutionHandle("exec-1", "embabel-pipe", Instant.now())

    def cleanup() {
        SecurityContextHolder.clearContext()
        TenantContextHolder.clear()
    }

    private PipelineTriggerController controller(TenantMode mode, String overrideRole = "") {
        HttpTriggerProperties http = new HttpTriggerProperties(
                true, "/api/pipelines", ["ticket-scoring": "embabel-pipe"], overrideRole)
        PipelineProperties props = Mock {
            httpTrigger() >> http
        }
        PipelineTriggerController c = new PipelineTriggerController(gateway, props, trackerProvider)
        c.setTenantPolicy(PipelineTriggerTenantPolicy.builder()
                .tenantGuard(new TenantGuard(new TenantProperties(mode, "default", false)))
                .authenticatedTenantSupplier(new SecurityContextAuthenticatedTenantSupplier())
                .callerAuthorities(CallerAuthorities.detect())
                .tenantOverrideRole(http.tenantOverrideRole())
                .build())
        return c
    }

    private static void authenticate(String tenant, List<String> roles = []) {
        SecurityContextHolder.getContext().setAuthentication(new JaiClawAuthentication(
                "key-" + tenant,
                tenant == null ? null : new DefaultTenantContext(tenant, tenant),
                null,
                JaiClawAuthentication.AuthSource.API_KEY,
                roles.collect { new SimpleGrantedAuthority(it) }))
    }

    private static PipelineTriggerRequest request(String bodyTenant) {
        new PipelineTriggerRequest("ticket-scoring", "payload", null, bodyTenant, null)
    }

    def "multi mode: no tenant named — runs as the principal's tenant"() {
        given:
        authenticate("tenant-a")

        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI).trigger(request(null), null, null)

        then:
        1 * gateway.trigger("embabel-pipe", "payload", "tenant-a", null) >> handle
        response.statusCode == HttpStatus.ACCEPTED
    }

    @Unroll
    def "multi mode: own tenant named via #via is allowed"() {
        given:
        authenticate("tenant-a")

        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI).trigger(request(bodyTenant), header, null)

        then:
        1 * gateway.trigger("embabel-pipe", "payload", "tenant-a", null) >> handle
        response.statusCode == HttpStatus.ACCEPTED

        where:
        via      | header     | bodyTenant
        "header" | "tenant-a" | null
        "body"   | null       | "tenant-a"
    }

    @Unroll
    def "multi mode: foreign tenant via #via without the override role is 403 with a generic body"() {
        given:
        authenticate("tenant-a", ["USER"])

        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI, "PIPELINE_OPERATOR")
                .trigger(request(bodyTenant), header, null)

        then:
        0 * gateway.trigger(*_)
        response.statusCode == HttpStatus.FORBIDDEN
        (response.body as PipelineTriggerController.ErrorBody).error() == "Forbidden"
        !(response.body as PipelineTriggerController.ErrorBody).error().contains("tenant-b")

        where:
        via      | header     | bodyTenant
        "header" | "tenant-b" | null
        "body"   | null       | "tenant-b"
    }

    def "multi mode: blank override role (the default) means even an admin-looking role cannot override"() {
        given:
        authenticate("tenant-a", ["PIPELINE_OPERATOR", "ROLE_ADMIN"])

        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI, "").trigger(request("tenant-b"), null, null)

        then:
        0 * gateway.trigger(*_)
        response.statusCode == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "multi mode: foreign tenant via #via with the override role (#granted) runs as the named tenant"() {
        given:
        authenticate("tenant-a", [granted])

        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI, "PIPELINE_OPERATOR")
                .trigger(request(bodyTenant), header, null)

        then:
        1 * gateway.trigger("embabel-pipe", "payload", "tenant-b", null) >> handle
        response.statusCode == HttpStatus.ACCEPTED

        where:
        via      | header     | bodyTenant | granted
        "header" | "tenant-b" | null       | "PIPELINE_OPERATOR"
        "body"   | null       | "tenant-b" | "PIPELINE_OPERATOR"
        "header" | "tenant-b" | null       | "ROLE_PIPELINE_OPERATOR"
    }

    def "multi mode: header naming own tenant wins over a foreign body tenant"() {
        given:
        authenticate("tenant-a")

        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI).trigger(request("tenant-b"), "tenant-a", null)

        then:
        1 * gateway.trigger("embabel-pipe", "payload", "tenant-a", null) >> handle
        response.statusCode == HttpStatus.ACCEPTED
    }

    def "multi mode: unauthenticated caller with no tenant anywhere is 403"() {
        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI).trigger(request(null), null, null)

        then:
        0 * gateway.trigger(*_)
        response.statusCode == HttpStatus.FORBIDDEN
    }

    def "multi mode: unauthenticated caller naming a tenant is 403"() {
        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI).trigger(request(null), "tenant-b", null)

        then:
        0 * gateway.trigger(*_)
        response.statusCode == HttpStatus.FORBIDDEN
    }

    def "multi mode: tenant from the thread's TenantContext is used when no JaiClaw principal is present"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("tenant-a", "tenant-a"))

        when:
        ResponseEntity<?> response = controller(TenantMode.MULTI).trigger(request("tenant-a"), null, null)

        then:
        1 * gateway.trigger("embabel-pipe", "payload", "tenant-a", null) >> handle
        response.statusCode == HttpStatus.ACCEPTED
    }

    @Unroll
    def "single mode: caller-supplied tenant via #via passes through unchanged"() {
        given:
        authenticate(null)

        when:
        ResponseEntity<?> response = controller(TenantMode.SINGLE).trigger(request(bodyTenant), header, null)

        then:
        1 * gateway.trigger("embabel-pipe", "payload", expected, null) >> handle
        response.statusCode == HttpStatus.ACCEPTED

        where:
        via      | header     | bodyTenant | expected
        "header" | "tenant-b" | null       | "tenant-b"
        "body"   | null       | "tenant-b" | "tenant-b"
        "none"   | null       | null       | null
    }

    def "emergency stop still returns 503 before any tenant check"() {
        given:
        PipelineTriggerController c = controller(TenantMode.MULTI)
        Path sentinel = Files.createTempFile("jaiclaw-estop", "")
        c.setEmergencyStop(new EmergencyStop(sentinel))

        when:
        ResponseEntity<?> response = c.trigger(request("tenant-b"), null, null)

        then:
        0 * gateway.trigger(*_)
        response.statusCode == HttpStatus.SERVICE_UNAVAILABLE
        response.headers.getFirst("Retry-After") == "60"

        cleanup:
        Files.deleteIfExists(sentinel)
    }
}
