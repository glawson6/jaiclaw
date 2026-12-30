package io.jaiclaw.tools.builtin;

import io.jaiclaw.core.tool.ToolContext;
import io.jaiclaw.core.tool.ToolDefinition;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.core.tool.ToolResult;
import io.jaiclaw.tools.ToolCatalog;
import io.jaiclaw.tools.exec.CommandPolicy;
import io.jaiclaw.tools.exec.ExecPolicyConfig;
import io.jaiclaw.tools.exec.SafeProcessEnvironment;
import io.jaiclaw.tools.exec.ShellCommandTokenizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Executes a command in the workspace directory and returns its output.
 *
 * <p>Since 2.0.0 the command is <strong>not</strong> handed to a shell by default.
 * It is checked against the {@link CommandPolicy}, split into an argument vector by
 * {@link ShellCommandTokenizer} (single/double quotes and backslash escapes honoured),
 * and executed directly with {@link ProcessBuilder}. Pipes, redirects, command
 * chaining, substitution, variable expansion, globbing and inline shell code
 * ({@code sh -c ...}) are refused with a tool error. Setting
 * {@code jaiclaw.tools.exec.allow-shell-syntax=true}
 * ({@link ExecPolicyConfig#allowShellSyntax()}) restores the 1.4.x behaviour of running
 * the command through {@code sh -c}.
 */
public class ShellExecTool extends AbstractBuiltinTool {

    private static final Logger log = LoggerFactory.getLogger(ShellExecTool.class);

    private static final long DEFAULT_TIMEOUT_SECONDS = 120;

    /** Property that re-enables {@code sh -c} execution. */
    public static final String ALLOW_SHELL_SYNTAX_PROPERTY = "jaiclaw.tools.exec.allow-shell-syntax";

    /** Shell interpreters whose {@code -c} form is inline shell code. */
    private static final Set<String> SHELL_INTERPRETERS = Set.of(
            "sh", "bash", "zsh", "dash", "ksh", "mksh", "ash", "fish", "csh", "tcsh");

    private static final String DESCRIPTION_DIRECT =
            "Execute a single command (program plus arguments) and return its stdout/stderr output. "
                    + "The command runs directly, not through a shell: pipes, redirects, ';', '&&', "
                    + "'$VAR', '$(...)', backticks and wildcards are not supported. Quote arguments "
                    + "with single or double quotes.";

    private static final String DESCRIPTION_SHELL =
            "Execute a shell command (via sh -c) and return its stdout/stderr output.";

    private static final String INPUT_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "command": {
                  "type": "string",
                  "description": "The command to execute"
                },
                "timeout": {
                  "type": "integer",
                  "description": "Timeout in seconds (default 120)"
                }
              },
              "required": ["command"]
            }""";

    private final ExecPolicyConfig policyConfig;

    public ShellExecTool() {
        this(ExecPolicyConfig.DEFAULT);
    }

    public ShellExecTool(ExecPolicyConfig policyConfig) {
        super(new ToolDefinition(
                "shell_exec",
                policyConfig.allowShellSyntax() ? DESCRIPTION_SHELL : DESCRIPTION_DIRECT,
                ToolCatalog.SECTION_EXEC,
                INPUT_SCHEMA,
                Set.of(ToolProfile.CODING, ToolProfile.FULL)
        ));
        this.policyConfig = policyConfig;
    }

    @Override
    protected ToolResult doExecute(Map<String, Object> parameters, ToolContext context) throws Exception {
        String command = requireParam(parameters, "command");

        // Validate command against policy
        Optional<String> violation = CommandPolicy.validate(command, policyConfig);
        if (violation.isPresent()) {
            log.warn("Command blocked by policy: {}", violation.get());
            return new ToolResult.Error("Command blocked: " + violation.get());
        }

        long timeout = parameters.containsKey("timeout")
                ? ((Number) parameters.get("timeout")).longValue()
                : DEFAULT_TIMEOUT_SECONDS;

        // Cap timeout at configured maximum
        timeout = Math.min(timeout, policyConfig.maxTimeout());

        ProcessBuilder pb;
        if (policyConfig.allowShellSyntax()) {
            log.debug("Executing shell command via sh -c: {}", command);
            pb = new ProcessBuilder("sh", "-c", command);
        } else {
            ShellCommandTokenizer.Result parsed = ShellCommandTokenizer.tokenize(command);
            if (parsed instanceof ShellCommandTokenizer.Rejected rejected) {
                log.warn("Command refused: {}", rejected.reason());
                return new ToolResult.Error(refusalMessage(rejected));
            }
            List<String> argv = ((ShellCommandTokenizer.Tokens) parsed).argv();
            Optional<String> argvViolation = validateArgv(argv);
            if (argvViolation.isPresent()) {
                log.warn("Command refused: {}", argvViolation.get());
                return new ToolResult.Error(argvViolation.get());
            }
            log.debug("Executing command directly: {}", argv);
            pb = new ProcessBuilder(argv);
        }
        pb.directory(Path.of(context.workspaceDir()).toFile())
                .redirectErrorStream(true);
        SafeProcessEnvironment.apply(pb);

        Process process = pb.start();
        StringBuilder output = new StringBuilder();

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
            }
        }

        boolean completed = process.waitFor(timeout, TimeUnit.SECONDS);
        if (!completed) {
            process.destroyForcibly();
            return new ToolResult.Error("Command timed out after " + timeout + " seconds");
        }

        int exitCode = process.exitValue();
        String result = output.toString();

        if (exitCode != 0) {
            return new ToolResult.Error("Exit code " + exitCode + ":\n" + result);
        }
        return new ToolResult.Success(result, Map.of("exitCode", exitCode));
    }

    /**
     * Checks that apply to the parsed argument vector: the program must still be on
     * the allowlist (in {@code allowlist} mode) and must not be a shell interpreter
     * given inline code ({@code sh -c '...'}), which would re-introduce the shell.
     */
    private Optional<String> validateArgv(List<String> argv) {
        String program = argv.get(0);
        if (ExecPolicyConfig.POLICY_ALLOWLIST.equals(policyConfig.policy())
                && !policyConfig.allowedCommands().contains(program)) {
            return Optional.of("Command blocked: '" + program + "' is not in the allowed list. "
                    + "Allowed: " + String.join(", ", policyConfig.allowedCommands()));
        }
        String baseName = program.substring(program.lastIndexOf('/') + 1);
        if (SHELL_INTERPRETERS.contains(baseName)) {
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if (arg.equals("--")) break;
                if (arg.startsWith("-") && !arg.startsWith("--") && arg.indexOf('c') > 0) {
                    return Optional.of(refusalMessage(new ShellCommandTokenizer.Rejected(
                            "Command uses shell syntax: inline shell code ('" + baseName + " "
                                    + arg + " ...')", true)));
                }
            }
        }
        return Optional.empty();
    }

    private static String refusalMessage(ShellCommandTokenizer.Rejected rejected) {
        if (!rejected.shellSyntax()) {
            return "Command refused: " + rejected.reason() + ".";
        }
        return "Command refused: " + rejected.reason() + ". shell_exec runs commands directly, "
                + "without a shell, so pipes, redirects, ';', '&&', '$VAR', '$(...)', backticks, "
                + "wildcards and 'sh -c' are not available. Run a single program with its arguments "
                + "(quote special characters), or have the operator set "
                + ALLOW_SHELL_SYNTAX_PROPERTY + "=true to run commands through sh -c.";
    }
}
