package io.jaiclaw.compliance;

import io.jaiclaw.audit.AuditLogger;
import io.jaiclaw.audit.RetentionEnforcementService;
import io.jaiclaw.audit.TranscriptStore;
import io.jaiclaw.compliance.audit.AuditingChatModelBeanPostProcessor;
import io.jaiclaw.compliance.audit.BaaWarningChatModelDecorator;
import io.jaiclaw.compliance.gdpr.AggregateDataSubjectErasureSpi;
import io.jaiclaw.compliance.gdpr.AggregateDataSubjectExportService;
import io.jaiclaw.compliance.gdpr.AuditBasedRopaGenerator;
import io.jaiclaw.compliance.gdpr.DefaultPrivacyNoticeService;
import io.jaiclaw.compliance.gdpr.DefaultProcessorMetadataExporter;
import io.jaiclaw.compliance.gdpr.GdprAuthzExpressions;
import io.jaiclaw.compliance.gdpr.GdprAuthzProperties;
import io.jaiclaw.compliance.gdpr.InMemoryConsentManager;
import io.jaiclaw.compliance.gdpr.InMemoryObjectionService;
import io.jaiclaw.compliance.gdpr.RegexPromptRedactor;
import io.jaiclaw.config.ModelsProperties;
import io.jaiclaw.config.security.MethodSecurityGateCheck;
import io.jaiclaw.core.gdpr.ConsentManager;
import io.jaiclaw.core.gdpr.DataSubjectErasureSpi;
import io.jaiclaw.core.gdpr.DataSubjectExportService;
import io.jaiclaw.core.gdpr.ObjectionService;
import io.jaiclaw.core.gdpr.PrivacyNoticeService;
import io.jaiclaw.core.gdpr.ProcessorMetadataExporter;
import io.jaiclaw.core.gdpr.PromptRedactor;
import io.jaiclaw.core.gdpr.RopaGenerator;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.util.List;

/**
 * Auto-config for the compliance module. All beans are gated on effective
 * flags written by {@link ComplianceEnvironmentPostProcessor}. Nothing
 * loads when the operator sets {@code jaiclaw.compliance.profile=none}
 * and doesn't override individual flags.
 */
@AutoConfiguration
@ConditionalOnClass(TranscriptStore.class)
@EnableConfigurationProperties(GdprAuthzProperties.class)
public class JaiClawComplianceAutoConfiguration {

    /**
     * Bean referenced from {@code @PreAuthorize} SpEL on
     * {@link io.jaiclaw.compliance.gdpr.GdprController} Article 15 / 17
     * endpoints. Always registered — the {@code @PreAuthorize} annotations
     * on the controller are inert when Spring Security is absent from the
     * classpath, so the bean can safely exist even in non-Security
     * deployments.
     */
    @Bean(name = "gdprAuthzExpressions")
    @ConditionalOnMissingBean(GdprAuthzExpressions.class)
    public GdprAuthzExpressions gdprAuthzExpressions(GdprAuthzProperties properties) {
        return new GdprAuthzExpressions(properties.roles());
    }

    /**
     * Startup WARN when the {@code GdprController} role gate cannot be
     * enforced (method security inactive → erasure open) or can never pass
     * ({@code jaiclaw.security.mode=none} → every caller anonymous → 403).
     * Reports nothing when the controller is not registered. SEV-005.
     */
    @Bean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestController")
    public MethodSecurityGateCheck gdprMethodSecurityGateCheck(ListableBeanFactory beanFactory) {
        return new MethodSecurityGateCheck(io.jaiclaw.compliance.gdpr.GdprController.class, List.of(
                "GET /api/gdpr/export/{dataSubjectId}",
                "DELETE /api/gdpr/subject/{dataSubjectId}"), beanFactory);
    }

    /**
     * Schedules the audit-chain verification that nothing ran before 1.3.0.
     *
     * <p>Gated on the same flag as the chain decorator itself: a chain that is
     * being maintained should also be checked, and one that is not has nothing
     * to check. The bean starts its own virtual-thread loop — see
     * {@link io.jaiclaw.compliance.audit.AuditChainVerifier} for why
     * {@code @Scheduled} is not used.
     *
     * <p>{@code AuditLogger} is taken as an {@code ObjectProvider} stream
     * because each bean gets its own decorator with independent chain state, so
     * verifying only the primary would leave the others unchecked.
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(io.jaiclaw.compliance.audit.AuditChainVerifier.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.audit-hash-chain",
            havingValue = "true")
    public io.jaiclaw.compliance.audit.AuditChainVerifier auditChainVerifier(
            ObjectProvider<io.jaiclaw.audit.AuditLogger> auditLoggers,
            org.springframework.core.env.Environment environment) {
        java.nio.file.Path storeDir = resolveAuditStoreDir(environment);
        java.time.Duration interval = resolveDuration(
                environment.getProperty("jaiclaw.compliance.audit.verify.interval"),
                io.jaiclaw.compliance.audit.AuditChainVerifier.DEFAULT_INTERVAL);
        io.jaiclaw.compliance.audit.AuditChainVerifier verifier =
                new io.jaiclaw.compliance.audit.AuditChainVerifier(
                        auditLoggers.stream().toList(), storeDir, interval, null);
        verifier.start();
        return verifier;
    }

    /**
     * Where {@code FileAuditLogger} writes, used for tenant discovery. Null when
     * audit is in-memory, which the verifier handles by checking the default
     * tenant only.
     */
    private static java.nio.file.Path resolveAuditStoreDir(
            org.springframework.core.env.Environment environment) {
        String configured = environment.getProperty("jaiclaw.audit.file.directory");
        if (configured == null || configured.isBlank()) {
            configured = environment.getProperty("jaiclaw.audit.directory");
        }
        return (configured == null || configured.isBlank())
                ? null
                : java.nio.file.Path.of(configured);
    }

    /** Accepts Boot's suffixed duration forms; falls back rather than failing startup. */
    private static java.time.Duration resolveDuration(String raw, java.time.Duration fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String v = raw.strip();
        try {
            if (v.matches("\\d+")) return java.time.Duration.ofSeconds(Long.parseLong(v));
            long amount = Long.parseLong(v.substring(0, v.length() - 1).trim());
            return switch (Character.toLowerCase(v.charAt(v.length() - 1))) {
                case 's' -> java.time.Duration.ofSeconds(amount);
                case 'm' -> java.time.Duration.ofMinutes(amount);
                case 'h' -> java.time.Duration.ofHours(amount);
                case 'd' -> java.time.Duration.ofDays(amount);
                default -> fallback;
            };
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /**
     * RetentionEnforcementService — only exists when retention enforcement
     * is on. Uses the audit + transcript beans registered elsewhere.
     */
    @Bean
    @ConditionalOnMissingBean(RetentionEnforcementService.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.retention-enforcement", havingValue = "true")
    public RetentionEnforcementService retentionEnforcementService(
            ObjectProvider<TranscriptStore> transcriptStores,
            ObjectProvider<AuditLogger> auditLoggers) {
        return new RetentionEnforcementService(
                transcriptStores.stream().toList(),
                auditLoggers.stream().toList());
    }

    /**
     * BaaWarningChatModelDecorator — only exists when BAA warnings are on.
     * The decorator is a passive check invoked at ChatModel creation.
     */
    @Bean
    @ConditionalOnMissingBean(BaaWarningChatModelDecorator.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.baa-warnings", havingValue = "true")
    public BaaWarningChatModelDecorator baaWarningChatModelDecorator(
            ObjectProvider<ModelsProperties> modelsPropertiesProvider) {
        return new BaaWarningChatModelDecorator(
                modelsPropertiesProvider.getIfAvailable(() -> new ModelsProperties(java.util.Map.of())));
    }

    /**
     * Federal compliance (2026-08): FedRAMP-authorized-provider warning
     * decorator. Only exists when FedRAMP warnings are on
     * ({@code jaiclaw.compliance.effective.fedramp-warnings=true}).
     * Auto-enabled by the {@code fedramp-moderate} profile; opt-in
     * individually via {@code jaiclaw.compliance.fedramp-warnings=true}.
     */
    @Bean
    @ConditionalOnMissingBean(io.jaiclaw.compliance.fedramp.FedRampWarningChatModelDecorator.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.fedramp-warnings", havingValue = "true")
    public io.jaiclaw.compliance.fedramp.FedRampWarningChatModelDecorator fedrampWarningChatModelDecorator(
            ObjectProvider<ModelsProperties> modelsPropertiesProvider) {
        return new io.jaiclaw.compliance.fedramp.FedRampWarningChatModelDecorator(
                modelsPropertiesProvider.getIfAvailable(() -> new ModelsProperties(java.util.Map.of())));
    }

    /**
     * Federal compliance (2026-08): CUI-authorized-provider warning
     * decorator (CMMC L2 / DFARS 252.204-7012). Only exists when CUI
     * warnings are on ({@code jaiclaw.compliance.effective.cui-warnings=true}).
     * Auto-enabled by the {@code cmmc-l2} profile; opt-in individually
     * via {@code jaiclaw.compliance.cui-warnings=true}.
     */
    @Bean
    @ConditionalOnMissingBean(io.jaiclaw.compliance.cui.CuiWarningChatModelDecorator.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.cui-warnings", havingValue = "true")
    public io.jaiclaw.compliance.cui.CuiWarningChatModelDecorator cuiWarningChatModelDecorator(
            ObjectProvider<ModelsProperties> modelsPropertiesProvider) {
        return new io.jaiclaw.compliance.cui.CuiWarningChatModelDecorator(
                modelsPropertiesProvider.getIfAvailable(() -> new ModelsProperties(java.util.Map.of())));
    }

    /**
     * T1-3: wrap every {@code ChatModel} bean with {@code AuditingChatModel}
     * so every LLM call emits a structured {@code model.inference.request}
     * audit event. Only exists when {@code jaiclaw.compliance.effective.audit-chat-client=true}.
     */
    @Bean
    @ConditionalOnMissingBean(AuditingChatModelBeanPostProcessor.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.audit-chat-client", havingValue = "true")
    public AuditingChatModelBeanPostProcessor auditingChatModelBeanPostProcessor(
            ObjectProvider<AuditLogger> auditLoggerProvider) {
        return new AuditingChatModelBeanPostProcessor(auditLoggerProvider);
    }

    /**
     * T2-1: aggregate {@link DataSubjectErasureSpi} fans out to every registered
     * {@link TranscriptStore} + {@link AuditLogger}. Wired whenever any compliance
     * profile is active (retention-enforcement is a reasonable proxy).
     */
    @Bean
    @ConditionalOnMissingBean(DataSubjectErasureSpi.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.retention-enforcement", havingValue = "true")
    public DataSubjectErasureSpi dataSubjectErasureSpi(
            ObjectProvider<TranscriptStore> transcriptStores,
            ObjectProvider<AuditLogger> auditLoggers,
            ObjectProvider<io.jaiclaw.core.gdpr.DataSubjectAliasResolver> aliasResolver) {
        // When identity linking is present the subject expands across every
        // channel they have a verified link for; otherwise this is identity and
        // behaviour is unchanged.
        return new AggregateDataSubjectErasureSpi(
                transcriptStores.stream().toList(),
                auditLoggers.stream().toList(),
                java.time.Clock.systemUTC(),
                aliasResolver.getIfAvailable(
                        io.jaiclaw.core.gdpr.DataSubjectAliasResolver::identity));
    }

    /**
     * T2-2: aggregate {@link DataSubjectExportService} — gathers subject data
     * across registered stores. Wired under the same gate as erasure.
     */
    @Bean
    @ConditionalOnMissingBean(DataSubjectExportService.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.retention-enforcement", havingValue = "true")
    public DataSubjectExportService dataSubjectExportService(
            ObjectProvider<TranscriptStore> transcriptStores,
            ObjectProvider<AuditLogger> auditLoggers) {
        return new AggregateDataSubjectExportService(
                transcriptStores.stream().toList(),
                auditLoggers.stream().toList());
    }

    /**
     * T2-3: regex-based {@link PromptRedactor}. Wired under
     * {@code jaiclaw.compliance.effective.prompt-redaction}.
     */
    @Bean
    @ConditionalOnMissingBean(PromptRedactor.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.prompt-redaction", havingValue = "true")
    public PromptRedactor promptRedactor() {
        return new RegexPromptRedactor();
    }

    /**
     * T2-5: in-memory {@link ConsentManager}. Adopters should replace with a
     * durable impl for production. Wired whenever compliance is on.
     */
    @Bean
    @ConditionalOnMissingBean(ConsentManager.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.retention-enforcement", havingValue = "true")
    public ConsentManager consentManager(ObjectProvider<AuditLogger> auditLoggers) {
        return new InMemoryConsentManager(auditLoggers.stream().toList());
    }

    /**
     * T2-7: default {@link PrivacyNoticeService}. Notice text sourced from
     * {@code jaiclaw.compliance.privacy-notice-text}; empty by default so
     * adopters must supply their own copy.
     */
    @Bean
    @ConditionalOnMissingBean(PrivacyNoticeService.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.retention-enforcement", havingValue = "true")
    public PrivacyNoticeService privacyNoticeService(
            org.springframework.core.env.Environment env,
            ObjectProvider<AuditLogger> auditLoggers) {
        String text = env.getProperty("jaiclaw.compliance.privacy-notice-text", "");
        return new DefaultPrivacyNoticeService(text, auditLoggers.stream().toList());
    }

    /**
     * T3-1: {@link RopaGenerator} rebuilt from the audit trail. Wired under
     * the same gate as the other GDPR-facing beans.
     */
    @Bean
    @ConditionalOnMissingBean(RopaGenerator.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.retention-enforcement", havingValue = "true")
    public RopaGenerator ropaGenerator(ObjectProvider<AuditLogger> auditLoggers) {
        return new AuditBasedRopaGenerator(auditLoggers.stream().toList());
    }

    /**
     * T3-2: {@link ObjectionService} — sibling of ConsentManager for Art. 21
     * objections. In-memory reference impl; production adopters override.
     */
    @Bean
    @ConditionalOnMissingBean(ObjectionService.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.retention-enforcement", havingValue = "true")
    public ObjectionService objectionService(ObjectProvider<AuditLogger> auditLoggers) {
        return new InMemoryObjectionService(auditLoggers.stream().toList());
    }

    /**
     * T3-4: {@link ProcessorMetadataExporter} for DPA generation. Processor
     * name + contact email sourced from
     * {@code jaiclaw.compliance.processor-name} +
     * {@code jaiclaw.compliance.processor-contact-email}.
     */
    @Bean
    @ConditionalOnMissingBean(ProcessorMetadataExporter.class)
    @ConditionalOnProperty(name = "jaiclaw.compliance.effective.retention-enforcement", havingValue = "true")
    public ProcessorMetadataExporter processorMetadataExporter(
            org.springframework.core.env.Environment env,
            ObjectProvider<ModelsProperties> modelsPropertiesProvider) {
        String name = env.getProperty("jaiclaw.compliance.processor-name", "JaiClaw deployment");
        String email = env.getProperty("jaiclaw.compliance.processor-contact-email", "");
        ModelsProperties props = modelsPropertiesProvider.getIfAvailable(
                () -> new ModelsProperties(java.util.Map.of()));
        return new DefaultProcessorMetadataExporter(name, email, props, java.util.List.of());
    }
}

