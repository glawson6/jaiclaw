package io.jaiclaw.tools.k8s

import io.jaiclaw.core.tool.ToolContext
import io.jaiclaw.core.tool.ToolResult
import spock.lang.Specification

class KubectlExecToolSpec extends Specification {

    def tool = new KubectlExecTool()

    def context = new ToolContext("agent1", "session1", "sid1", "/tmp")

    def "tool name is kubectl_exec"() {
        expect:
        tool.definition().name() == "kubectl_exec"
    }

    def "rejects commands that don't start with kubectl"() {
        when:
        def result = tool.execute(["command": "ls -la"], context)

        then:
        result instanceof ToolResult.Error
        (result as ToolResult.Error).message().contains("must start with 'kubectl'")
    }

    def "description instructs LLM to prefer built-in tools"() {
        expect:
        tool.definition().description().contains("Prefer built-in k8s_* tools")
    }

    def "description warns about mutating commands"() {
        expect:
        tool.definition().description().contains("mutating commands")
        tool.definition().description().contains("delete")
        tool.definition().description().contains("apply")
    }

    def "default policy is read-only — mutating verbs are refused before anything runs"() {
        when:
        def result = tool.execute(["command": "kubectl delete namespace demo"], context)

        then:
        result instanceof ToolResult.Error
        (result as ToolResult.Error).message().contains("read-only")
    }

    def "shell syntax is refused even in unrestricted mode"() {
        given:
        def unrestricted = new KubectlExecTool(
                new io.jaiclaw.tools.exec.KubectlPolicyConfig("unrestricted", [], []))

        when:
        def result = unrestricted.execute(["command": "kubectl get pods; echo second"], context)

        then:
        result instanceof ToolResult.Error
        (result as ToolResult.Error).message().contains("shell syntax")
    }
}
