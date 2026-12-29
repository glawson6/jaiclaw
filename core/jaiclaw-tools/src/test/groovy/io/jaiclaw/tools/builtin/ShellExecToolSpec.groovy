package io.jaiclaw.tools.builtin

import io.jaiclaw.core.tool.ToolContext
import io.jaiclaw.core.tool.ToolResult
import io.jaiclaw.tools.exec.ExecPolicyConfig
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.Path

/**
 * SEV-003: shell_exec executes an argv list directly unless
 * jaiclaw.tools.exec.allow-shell-syntax=true.
 */
class ShellExecToolSpec extends Specification {

    @TempDir
    Path tempDir

    ToolContext context

    def setup() {
        context = new ToolContext("agent", "session", "sid", tempDir.toString())
    }

    private static String error(ToolResult result) {
        assert result instanceof ToolResult.Error: "expected error, got $result"
        return (result as ToolResult.Error).message()
    }

    private static String success(ToolResult result) {
        assert result instanceof ToolResult.Success: "expected success, got $result"
        return (result as ToolResult.Success).content()
    }

    def "default config does not allow shell syntax"() {
        expect:
        !ExecPolicyConfig.DEFAULT.allowShellSyntax()
        !new ExecPolicyConfig("deny-dangerous", [], [], 300).allowShellSyntax()
    }

    def "quoted arguments reach the program verbatim, without shell expansion"() {
        given:
        ShellExecTool tool = new ShellExecTool(new ExecPolicyConfig("unrestricted", [], [], 30))

        expect:
        success(tool.execute([command: "printf '%s,' 'a b' '\$HOME' '*'"], context)).trim() == 'a b,$HOME,*,'
    }

    def "runs in the workspace directory"() {
        given:
        Files.writeString(tempDir.resolve("marker.txt"), "x")

        expect:
        success(new ShellExecTool().execute([command: "ls"], context)).contains("marker.txt")
    }

    @Unroll
    def "refuses shell syntax with a pointer to the property: #command"() {
        given:
        ShellExecTool tool = new ShellExecTool(new ExecPolicyConfig("unrestricted", [], [], 30))

        when:
        String message = error(tool.execute([command: command], context))

        then:
        message.contains("shell syntax")
        message.contains(ShellExecTool.ALLOW_SHELL_SYNTAX_PROPERTY)

        where:
        command << ['echo $HOME', "ls *.txt", "ls ~", "echo a\necho b", "ls; echo b", "ls | wc",
                    "sh -c 'echo x'", "bash -lc 'echo x'", "/bin/sh -c ls"]
    }

    @Unroll
    def "allowlist mode refuses shell syntax behind an allowed first token: #command"() {
        given:
        ShellExecTool tool = new ShellExecTool(new ExecPolicyConfig("allowlist", ["echo", "ls", "sh", "bash"], [], 30))

        expect:
        error(tool.execute([command: command], context)).contains("shell syntax")

        where:
        command << ['echo $HOME', "ls *.txt", "ls ~", "echo a\necho b", "ls | wc",
                    "sh -c 'echo x'", "bash -lc 'echo x'"]
    }

    def "allowlist plus chaining no longer runs the second command"() {
        given: "allowlist checks only the first token, which used to let '; <cmd>' through to sh -c"
        Path marker = tempDir.resolve("second-command-ran")
        ShellExecTool tool = new ShellExecTool(new ExecPolicyConfig("allowlist", ["ls"], [], 30))

        when:
        ToolResult result = tool.execute([command: "ls; touch second-command-ran"], context)

        then:
        result instanceof ToolResult.Error
        !Files.exists(marker)
    }

    def "allowlist is also enforced on the parsed program name"() {
        given:
        ShellExecTool tool = new ShellExecTool(new ExecPolicyConfig("allowlist", ["ls"], [], 30))

        expect:
        error(tool.execute([command: "'ls'"], context)).contains("not in the allowed list")
    }

    def "malformed quoting is refused"() {
        expect:
        error(new ShellExecTool().execute([command: "echo 'abc"], context)).contains("Unbalanced single quote")
    }

    def "a shell given a script file (not inline code) is allowed"() {
        given:
        Files.writeString(tempDir.resolve("s.sh"), "echo from-script\n")
        ShellExecTool tool = new ShellExecTool(new ExecPolicyConfig("unrestricted", [], [], 30))

        expect:
        success(tool.execute([command: "sh s.sh"], context)).trim() == "from-script"
    }

    def "allow-shell-syntax=true restores sh -c behaviour"() {
        given:
        ShellExecTool tool = new ShellExecTool(
                new ExecPolicyConfig("unrestricted", [], [], 30, true))

        expect:
        success(tool.execute([command: "echo a | tr a b"], context)).trim() == "b"
        tool.definition().description().contains("sh -c")
    }

    def "deny-dangerous still applies with allow-shell-syntax=true"() {
        given:
        ShellExecTool tool = new ShellExecTool(ExecPolicyConfig.DEFAULT.withAllowShellSyntax(true))

        expect:
        error(tool.execute([command: "echo a | tr a b"], context)).contains("metacharacter")
    }

    def "default tool description tells the model there is no shell"() {
        expect:
        new ShellExecTool().definition().description().contains("not through a shell")
    }
}
