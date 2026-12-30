package io.jaiclaw.cronmanager

import io.jaiclaw.core.model.CronJob
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolProfileHolder
import io.jaiclaw.cronmanager.mcp.CronManagerMcpToolProvider
import io.jaiclaw.cronmanager.model.CronExecutionRecord
import io.jaiclaw.cronmanager.model.CronJobDefinition
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Instant

class CronManagerMcpToolProviderSpec extends Specification {

    CronJobManagerService managerService = Mock()
    CronManagerMcpToolProvider provider

    def setup() {
        provider = new CronManagerMcpToolProvider(managerService)
    }

    def cleanup() {
        ToolProfileHolder.clear()
    }

    def "server name is cron-manager"() {
        expect:
        provider.getServerName() == "cron-manager"
    }

    def "provides 8 tools"() {
        expect:
        provider.getTools().size() == 8
    }

    def "tool names are correct"() {
        when:
        def toolNames = provider.getTools().collect { it.name() }

        then:
        toolNames.containsAll(["create_job", "list_jobs", "get_job", "delete_job",
                                "run_job_now", "get_job_history", "pause_job", "resume_job"])
    }

    def "list_jobs dispatches to manager service"() {
        given:
        def cronJob = CronJob.builder().id("j1").name("Test").agentId("default")
                .schedule("0 9 * * *").prompt("prompt").enabled(true).build()
        managerService.listJobs() >> [new CronJobDefinition(cronJob)]

        when:
        def result = provider.execute("list_jobs", [:], null)

        then:
        !result.isError()
        result.content().contains("Test")
    }

    def "get_job returns error for missing job"() {
        given:
        managerService.getJob("unknown") >> Optional.empty()

        when:
        def result = provider.execute("get_job", [jobId: "unknown"], null)

        then:
        result.isError()
        result.content().contains("not found")
    }

    def "delete_job dispatches correctly"() {
        given:
        managerService.deleteJob("j1") >> true

        when:
        def result = provider.execute("delete_job", [jobId: "j1"], null)

        then:
        !result.isError()
        result.content().contains("deleted")
    }

    def "pause_job dispatches correctly"() {
        given:
        managerService.pauseJob("j1") >> true

        when:
        def result = provider.execute("pause_job", [jobId: "j1"], null)

        then:
        !result.isError()
        result.content().contains("paused")
    }

    def "resume_job dispatches correctly"() {
        given:
        managerService.resumeJob("j1") >> true

        when:
        def result = provider.execute("resume_job", [jobId: "j1"], null)

        then:
        !result.isError()
        result.content().contains("resumed")
    }

    def "run_job_now dispatches correctly"() {
        given:
        managerService.runNow("j1") >> "run-123"

        when:
        def result = provider.execute("run_job_now", [jobId: "j1"], null)

        then:
        !result.isError()
        result.content().contains("run-123")
    }

    def "get_job_history returns results"() {
        given:
        managerService.getJobHistory("j1", 20) >> [
                new CronExecutionRecord("r1", "j1", "Test", "COMPLETED", "OK", Instant.now(), Instant.now())
        ]

        when:
        def result = provider.execute("get_job_history", [jobId: "j1"], null)

        then:
        !result.isError()
        result.content().contains("COMPLETED")
    }

    def "unknown tool returns error"() {
        when:
        def result = provider.execute("nonexistent_tool", [:], null)

        then:
        result.isError()
        result.content().contains("Unknown tool")
    }

    def "create_job requires schedule and prompt"() {
        when:
        def result = provider.execute("create_job", [name: "Test"], null)

        then:
        result.isError()
        result.content().contains("required")
    }

    def "create_job succeeds with required fields"() {
        given:
        managerService.createJob(_) >> { CronJobDefinition jobDef ->
            jobDef
        }

        when:
        def result = provider.execute("create_job",
                [name: "Test", schedule: "0 9 * * *", prompt: "Do something"], null)

        then:
        !result.isError()
    }

    // --- SEV-067: create_job tool-profile cap ---

    def "create_job with a FULL request is capped at the default ceiling, says so, and stores MESSAGING"() {
        given:
        CronJobDefinition stored = null
        managerService.createJob(_) >> { CronJobDefinition jobDef -> stored = jobDef; jobDef }

        when:
        def result = provider.execute("create_job",
                [name: "Escalate", schedule: "0 9 * * *", prompt: "rm -rf", toolProfile: "FULL"], null)

        then:
        !result.isError()
        stored.toolProfile() == ToolProfile.MESSAGING
        result.content().startsWith("Created job " + stored.id() + " with tool profile MESSAGING (requested FULL; " +
                "capped by the operator ceiling jaiclaw.cron.manager.max-tool-profile=MESSAGING)")
        result.content().contains('"toolProfile":"MESSAGING"')
    }

    def "create_job is capped at the authenticated caller's own profile"() {
        given:
        provider = new CronManagerMcpToolProvider(managerService, new JobToolProfilePolicy(ToolProfile.FULL))
        CronJobDefinition stored = null
        managerService.createJob(_) >> { CronJobDefinition jobDef -> stored = jobDef; jobDef }
        ToolProfileHolder.set(ToolProfile.MINIMAL)

        when:
        def result = provider.execute("create_job",
                [schedule: "0 9 * * *", prompt: "p", toolProfile: "full"], null)

        then:
        !result.isError()
        stored.toolProfile() == ToolProfile.MINIMAL
        result.content().contains("with tool profile MINIMAL (requested FULL; capped by your own tool profile MINIMAL)")
    }

    @Unroll
    def "create_job requested #requested, caller #caller, ceiling #ceiling stores #effective"() {
        given:
        provider = new CronManagerMcpToolProvider(managerService, new JobToolProfilePolicy(ceiling))
        CronJobDefinition stored = null
        managerService.createJob(_) >> { CronJobDefinition jobDef -> stored = jobDef; jobDef }
        if (caller != null) ToolProfileHolder.set(caller)

        when:
        def result = provider.execute("create_job",
                [schedule: "0 9 * * *", prompt: "p", toolProfile: requested], null)

        then:
        !result.isError()
        stored.toolProfile() == effective
        result.content().startsWith("Created job ") == clamped

        where:
        requested   | caller                | ceiling               || effective             | clamped
        "FULL"      | null                  | ToolProfile.FULL      || ToolProfile.FULL      | false
        "FULL"      | ToolProfile.FULL      | ToolProfile.FULL      || ToolProfile.FULL      | false
        "FULL"      | ToolProfile.CODING    | ToolProfile.FULL      || ToolProfile.CODING    | true
        "CODING"    | ToolProfile.FULL      | ToolProfile.MESSAGING || ToolProfile.MESSAGING | true
        "MESSAGING" | ToolProfile.MINIMAL   | ToolProfile.MESSAGING || ToolProfile.MINIMAL   | true
        "MINIMAL"   | ToolProfile.MESSAGING | ToolProfile.MESSAGING || ToolProfile.MINIMAL   | false
    }

    def "create_job without toolProfile stores MINIMAL and returns plain JSON"() {
        given:
        CronJobDefinition stored = null
        managerService.createJob(_) >> { CronJobDefinition jobDef -> stored = jobDef; jobDef }

        when:
        def result = provider.execute("create_job", [schedule: "0 9 * * *", prompt: "p"], null)

        then:
        !result.isError()
        stored.toolProfile() == ToolProfile.MINIMAL
        result.content().startsWith("{")
    }

    def "create_job with an invalid toolProfile returns a tool error naming the valid values"() {
        when:
        def result = provider.execute("create_job",
                [schedule: "0 9 * * *", prompt: "p", toolProfile: "ROOT"], null)

        then:
        result.isError()
        result.content().contains("Invalid 'toolProfile' 'ROOT'")
        result.content().contains("NONE, MINIMAL, CODING, MESSAGING, WEBHOOK_SAFE, FULL")
        0 * managerService.createJob(_)
    }

    def "create_job schema says the tool profile is capped"() {
        when:
        String schema = provider.getTools().find { it.name() == "create_job" }.inputSchema()

        then:
        schema.contains("Capped")
        schema.contains("jaiclaw.cron.manager.max-tool-profile")
    }
}
