package io.jaiclaw.pipeline.web;

import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.pipeline.PipelineProperties;
import io.jaiclaw.pipeline.gateway.PipelineGateway;
import io.jaiclaw.pipeline.render.PipelineRenderService;
import io.jaiclaw.pipeline.tracking.ExecutionVisibility;
import io.jaiclaw.pipeline.tracking.PipelineExecutionTracker;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Registers {@link PipelineTriggerController} when Spring Web is on the
 * classpath and {@code jaiclaw.pipeline.http-trigger.enabled} is true.
 * Lives in its own auto-configuration so the surrounding
 * {@code PipelineAutoConfiguration} loads without spring-web.
 */
@AutoConfiguration
@AutoConfigureAfter(name = "io.jaiclaw.pipeline.PipelineAutoConfiguration")
@ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestController")
@ConditionalOnProperty(
        prefix = "jaiclaw.pipeline.http-trigger",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class PipelineWebConfiguration {

    @Bean
    @ConditionalOnBean(PipelineGateway.class)
    public PipelineTriggerController pipelineTriggerController(
            PipelineGateway gateway,
            PipelineProperties properties,
            ObjectProvider<PipelineExecutionTracker> trackerProvider,
            ObjectProvider<io.jaiclaw.core.ops.EmergencyStop> emergencyStopProvider,
            ObjectProvider<TenantGuard> tenantGuardProvider,
            ObjectProvider<AuthenticatedTenantSupplier> authenticatedTenantSupplierProvider,
            ObjectProvider<ExecutionVisibility> executionVisibilityProvider) {
        PipelineTriggerController controller =
                new PipelineTriggerController(gateway, properties, trackerProvider);
        // Optional: return 503 while the operator has paused the deployment.
        controller.setEmergencyStop(emergencyStopProvider.getIfAvailable());
        // SEV-001: run as the authenticated tenant; a caller-named foreign tenant
        // needs jaiclaw.pipeline.http-trigger.tenant-override-role.
        PipelineProperties.HttpTriggerProperties httpTrigger = properties.httpTrigger() != null
                ? properties.httpTrigger()
                : PipelineProperties.HttpTriggerProperties.DEFAULT;
        controller.setTenantPolicy(PipelineTriggerTenantPolicy.builder()
                .tenantGuard(tenantGuardProvider.getIfAvailable())
                .authenticatedTenantSupplier(authenticatedTenantSupplierProvider.getIfAvailable())
                .callerAuthorities(CallerAuthorities.detect())
                .tenantOverrideRole(httpTrigger.tenantOverrideRole())
                .build());
        // SEV-063: status lookups only see the caller's own tenant's executions.
        controller.setExecutionVisibility(executionVisibilityProvider.getIfAvailable(
                () -> ExecutionVisibility.of(tenantGuardProvider.getIfAvailable(),
                        authenticatedTenantSupplierProvider.getIfAvailable())));
        return controller;
    }

    @Bean
    @ConditionalOnBean(PipelineRenderService.class)
    public PipelineRenderController pipelineRenderController(PipelineRenderService renderService) {
        return new PipelineRenderController(renderService);
    }
}
