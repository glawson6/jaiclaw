package io.jaiclaw.agent

import io.jaiclaw.core.model.AgentIdentity
import io.jaiclaw.core.model.Session
import io.jaiclaw.core.tool.ToolCallback
import io.jaiclaw.core.tool.ToolContext
import io.jaiclaw.core.tool.ToolDefinition
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolResult
import spock.lang.Specification

/**
 * SEV-003: the request tool profile (default-tool-profile, JWT role mapping,
 * webhook clamp) must bound what the agent is offered, not merely be carried.
 */
class AgentRuntimeToolProfileNarrowingSpec extends Specification {

    private static ToolCallback tool(String name, Set<ToolProfile> profiles) {
        ToolDefinition definition = new ToolDefinition(name, "d", "s", "{}", profiles)
        return new ToolCallback() {
            @Override ToolDefinition definition() { return definition }
            @Override ToolResult execute(Map<String, Object> parameters, ToolContext context) { return null }
        }
    }

    private static AgentRuntimeContext ctx(ToolProfile profile) {
        Session session = Session.create("s1", "key", "agent")
        return new AgentRuntimeContext("agent", "key", session, AgentIdentity.DEFAULT, profile, ".")
    }

    List<ToolCallback> tools = [
            tool("web_fetch", [ToolProfile.MINIMAL, ToolProfile.WEBHOOK_SAFE, ToolProfile.CODING, ToolProfile.FULL] as Set),
            tool("file_read", [ToolProfile.MINIMAL, ToolProfile.CODING, ToolProfile.FULL] as Set),
            tool("shell_exec", [ToolProfile.CODING, ToolProfile.FULL] as Set),
            tool("custom_untagged", [ToolProfile.FULL] as Set)
    ]

    def "request profile #profile leaves #expected"() {
        expect:
        AgentRuntime.narrowToRequestProfile(tools, ctx(profile))*.definition()*.name() == expected

        where:
        profile                  || expected
        ToolProfile.FULL         || ["web_fetch", "file_read", "shell_exec", "custom_untagged"]
        ToolProfile.CODING       || ["web_fetch", "file_read", "shell_exec"]
        ToolProfile.MINIMAL      || ["web_fetch", "file_read"]
        ToolProfile.WEBHOOK_SAFE || ["web_fetch"]
        ToolProfile.NONE         || []
    }

    def "a null request profile does not narrow"() {
        expect:
        AgentRuntime.narrowToRequestProfile(tools, ctx(null)).size() == 4
    }

    def "the agent's own set is an upper bound — FULL request never adds tools"() {
        given:
        List<ToolCallback> agentSet = [tools[0]]

        expect:
        AgentRuntime.narrowToRequestProfile(agentSet, ctx(ToolProfile.FULL))*.definition()*.name() == ["web_fetch"]
    }
}
