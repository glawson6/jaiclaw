package io.jaiclaw.cronmanager

import io.jaiclaw.core.model.CronJob
import io.jaiclaw.cron.CronService
import io.jaiclaw.cronmanager.batch.CronBatchJobFactory
import io.jaiclaw.cronmanager.mcp.CronManagerMcpToolProvider
import io.jaiclaw.cronmanager.model.CronJobDefinition
import io.jaiclaw.cronmanager.persistence.CronExecutionStore
import io.jaiclaw.cronmanager.persistence.CronJobDefinitionStore
import io.jaiclaw.cronmanager.persistence.h2.H2CronJobDefinitionStore
import org.springframework.batch.core.launch.JobLauncher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType
import spock.lang.Specification

import java.time.Instant

/**
 * create_job one-shot / delivery fields, H2 persistence of the new columns, and createJob
 * rollback on an invalid schedule.
 */
class CronManagerOneShotSpec extends Specification {

    // --- MCP create_job ---

    CronJobManagerService managerService = Mock()
    CronManagerMcpToolProvider provider = new CronManagerMcpToolProvider(managerService)

    def "create_job accepts runAt, delivery fields and removeOnComplete"() {
        given:
        CronJobDefinition captured = null
        managerService.createJob(_) >> { CronJobDefinition d -> captured = d; d }

        when:
        def result = provider.execute("create_job", [
                name: "Dentist reminder", prompt: "Remind me about the dentist",
                runAt: "2026-12-24T09:00:00Z", removeOnComplete: true,
                deliveryChannel: "telegram", deliveryTarget: "12345", timezone: "America/New_York"], null)

        then:
        !result.isError()
        with(captured.cronJob()) {
            schedule() == null
            runAt() == Instant.parse("2026-12-24T09:00:00Z")
            removeOnComplete()
            deliveryChannel() == "telegram"
            deliveryTarget() == "12345"
            timezone() == "America/New_York"
        }
    }

    def "create_job passes delivery fields for recurring jobs too"() {
        given:
        CronJobDefinition captured = null
        managerService.createJob(_) >> { CronJobDefinition d -> captured = d; d }

        when:
        provider.execute("create_job", [prompt: "Agenda", schedule: "0 7 * * MON-FRI",
                                        deliveryChannel: "slack", deliveryTarget: "C0123"], null)

        then:
        captured.cronJob().schedule() == "0 7 * * MON-FRI"
        captured.cronJob().runAt() == null
        captured.cronJob().deliveryChannel() == "slack"
    }

    def "create_job rejects #why"() {
        when:
        def result = provider.execute("create_job", args, null)

        then:
        result.isError()
        result.content().contains(message)
        0 * managerService.createJob(_)

        where:
        why                         | args                                                             || message
        "no schedule or runAt"      | [prompt: "p"]                                                    || "Either 'schedule'"
        "both schedule and runAt"   | [prompt: "p", schedule: "* * * * *", runAt: "2026-12-24T09:00:00Z"] || "not both"
        "a malformed runAt"         | [prompt: "p", runAt: "tomorrow at 9"]                            || "ISO-8601"
        "a target without channel"  | [prompt: "p", schedule: "* * * * *", deliveryTarget: "1"]        || "needs a 'deliveryChannel'"
    }

    def "create_job reports an invalid cron expression from the service as a tool error"() {
        given:
        managerService.createJob(_) >> { throw new IllegalArgumentException("Cron job 'x': Invalid cron expression '0 7 * * MOON'") }

        when:
        def result = provider.execute("create_job", [prompt: "p", schedule: "0 7 * * MOON"], null)

        then:
        result.isError()
        result.content().contains("Invalid cron expression")
    }

    def "the create_job schema documents the new fields"() {
        when:
        def schema = provider.getTools().find { it.name() == "create_job" }.inputSchema()

        then:
        ["runAt", "deliveryChannel", "deliveryTarget", "removeOnComplete"].every { schema.contains(it) }
    }

    // --- H2 persistence ---

    def "H2 store round-trips runAt and removeOnComplete with a null schedule"() {
        given:
        def ds = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).generateUniqueName(true)
                .addScript("classpath:schema.sql").build()
        def store = new H2CronJobDefinitionStore(new JdbcTemplate(ds))
        def runAt = Instant.parse("2026-12-24T09:00:00Z")

        when:
        store.save(new CronJobDefinition(CronJob.builder().id("os").name("One shot").prompt("p")
                .runAt(runAt).removeOnComplete(true).deliveryChannel("telegram").deliveryTarget("1")
                .enabled(true).build()))
        def found = store.findById("os").get().cronJob()

        then:
        found.schedule() == null
        found.runAt() == runAt
        found.removeOnComplete()
        found.deliveryChannel() == "telegram"
    }

    def "schema.sql upgrades a table created before one-shot jobs existed"() {
        given: "the pre-upgrade table"
        def ds = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).generateUniqueName(true).build()
        def jdbc = new JdbcTemplate(ds)
        jdbc.execute("""CREATE TABLE cron_job_definitions (
            id VARCHAR(255) NOT NULL PRIMARY KEY, name VARCHAR(255),
            agent_id VARCHAR(255) NOT NULL DEFAULT 'default', schedule VARCHAR(255) NOT NULL,
            timezone VARCHAR(64) NOT NULL DEFAULT 'UTC', prompt CLOB, delivery_channel VARCHAR(255),
            delivery_target VARCHAR(255), enabled BOOLEAN NOT NULL DEFAULT TRUE, last_run_at TIMESTAMP,
            next_run_at TIMESTAMP, provider VARCHAR(255), model VARCHAR(255), system_prompt CLOB,
            tool_profile VARCHAR(64) NOT NULL DEFAULT 'MINIMAL', skills VARCHAR(2048) DEFAULT '',
            tenant_id VARCHAR(255))""")
        jdbc.update("INSERT INTO cron_job_definitions (id, name, schedule, prompt) VALUES ('old', 'Old', '0 9 * * *', 'p')")

        when: "schema.sql runs again on startup"
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("schema.sql")).execute(ds)
        def store = new H2CronJobDefinitionStore(jdbc)
        store.save(new CronJobDefinition(CronJob.builder().id("new").name("New").prompt("p")
                .runAt(Instant.parse("2026-12-24T09:00:00Z")).enabled(true).build()))

        then:
        store.findById("old").get().cronJob().schedule() == "0 9 * * *"
        !store.findById("old").get().cronJob().removeOnComplete()
        store.findById("new").get().cronJob().runAt() != null
    }

    // --- createJob rollback ---

    def "createJob removes the stored definition when CronService rejects the schedule"() {
        given:
        CronJobDefinitionStore definitionStore = Mock()
        CronService cronService = Mock()
        def service = new CronJobManagerService(definitionStore, Mock(CronExecutionStore), cronService,
                Mock(CronBatchJobFactory), Mock(JobLauncher))
        def job = CronJob.builder().id("bad").name("Bad").schedule("0 7 * * MOON").prompt("p").enabled(true).build()

        when:
        service.createJob(new CronJobDefinition(job))

        then:
        1 * definitionStore.save(_)
        1 * cronService.addJob(_) >> { throw new IllegalArgumentException("Invalid cron expression") }
        1 * definitionStore.deleteById("bad")
        thrown(IllegalArgumentException)
    }

    def "createJob keeps tenantId when it assigns an id"() {
        given:
        CronJobDefinitionStore definitionStore = Mock()
        CronService cronService = Mock()
        def service = new CronJobManagerService(definitionStore, Mock(CronExecutionStore), cronService,
                Mock(CronBatchJobFactory), Mock(JobLauncher))
        def job = CronJob.builder().id("").name("T").schedule("0 9 * * *").prompt("p").tenantId("acme")
                .runAt(null).deliveryChannel("telegram").enabled(true).build()

        when:
        service.createJob(new CronJobDefinition(job))

        then:
        1 * cronService.addJob({ it.id() && it.tenantId() == "acme" && it.deliveryChannel() == "telegram" }) >> { CronJob j -> j }
    }
}
