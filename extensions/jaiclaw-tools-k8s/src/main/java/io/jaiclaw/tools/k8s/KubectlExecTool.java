package io.jaiclaw.tools.k8s;

import io.jaiclaw.core.tool.ToolContext;
import io.jaiclaw.core.tool.ToolDefinition;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.core.tool.ToolResult;
import io.jaiclaw.tools.ToolCatalog;
import io.jaiclaw.tools.builtin.AbstractBuiltinTool;
import io.jaiclaw.tools.exec.CommandPolicy;
import io.jaiclaw.tools.exec.KubectlPolicyConfig;
import io.jaiclaw.tools.exec.SafeProcessEnvironment;
import io.jaiclaw.tools.exec.ShellCommandTokenizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Executes any kubectl command as a subprocess. This is the Tier 2 fallback tool
 * for operations not covered by the purpose-built k8s_* tools.
 *
 * <p>The tool description instructs the LLM to prefer built-in k8s_* tools and warn
 * users before running mutating commands.
 *
 * <p>Since 1.5.0 the command is parsed into an argument vector and kubectl is executed
 * directly — never through {@code sh -c} — so the policy check sees exactly what runs.
 * The default policy is {@code read-only} ({@code jaiclaw.tools.exec.kubectl.policy});
 * {@code unrestricted} is an explicit opt-in.
 */
public class KubectlExecTool extends AbstractBuiltinTool {

    private static final Logger log = LoggerFactory.getLogger(KubectlExecTool.class);

    private static final long DEFAULT_TIMEOUT_SECONDS = 120;

    private static final String INPUT_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "command": {
                  "type": "string",
                  "description": "The full kubectl command to execute (e.g. 'kubectl get pods -A')"
                },
                "timeout": {
                  "type": "integer",
                  "description": "Timeout in seconds (default: 120)"
                }
              },
              "required": ["command"]
            }""";

    private final KubectlPolicyConfig policyConfig;

    public KubectlExecTool() {
        this(KubectlPolicyConfig.DEFAULT);
    }

    public KubectlExecTool(KubectlPolicyConfig policyConfig) {
        super(new ToolDefinition(
                "kubectl_exec",
                "Execute any kubectl command. IMPORTANT: Prefer built-in k8s_* tools (k8s_list_pods, k8s_get_pod_logs, etc.) first — only use this for operations not covered by those tools. Before running mutating commands (delete, apply, patch, scale, rollout, drain, cordon, taint, edit), warn the user and request confirmation.",
                ToolCatalog.SECTION_KUBERNETES,
                INPUT_SCHEMA,
                Set.of(ToolProfile.FULL)
        ));
        this.policyConfig = policyConfig;
    }

    @Override
    protected ToolResult doExecute(Map<String, Object> parameters, ToolContext context) throws Exception {
        String command = requireParam(parameters, "command");
        long timeout = parameters.containsKey("timeout")
                ? ((Number) parameters.get("timeout")).longValue()
                : DEFAULT_TIMEOUT_SECONDS;

        // Validate command against kubectl policy
        Optional<String> violation = CommandPolicy.validateKubectl(command, policyConfig);
        if (violation.isPresent()) {
            log.warn("Kubectl command blocked by policy: {}", violation.get());
            return new ToolResult.Error("Command blocked: " + violation.get());
        }

        // validateKubectl has already tokenized successfully; parse again for the argv.
        List<String> argv = ((ShellCommandTokenizer.Tokens) ShellCommandTokenizer.tokenize(command.trim())).argv();
        log.debug("Executing kubectl command: {}", argv);

        ProcessBuilder pb = new ProcessBuilder(argv)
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
            return new ToolResult.Error("kubectl command timed out after " + timeout + " seconds.");
        }

        int exitCode = process.exitValue();
        String result = output.toString();

        if (exitCode != 0) {
            return new ToolResult.Error("kubectl exit code " + exitCode + ":\n" + result);
        }
        return new ToolResult.Success(result, Map.of("exitCode", exitCode));
    }
}
