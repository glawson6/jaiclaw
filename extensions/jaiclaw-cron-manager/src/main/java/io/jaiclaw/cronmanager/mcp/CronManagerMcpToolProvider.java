package io.jaiclaw.cronmanager.mcp;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.mcp.McpToolResult;
import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.cronmanager.CronJobManagerService;
import io.jaiclaw.cronmanager.model.CronExecutionRecord;
import io.jaiclaw.cronmanager.model.CronJobDefinition;
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * MCP tool provider exposing cron job management tools.
 * Server name: {@code cron-manager}, with 8 tools for CRUD, execution, and history.
 */
public class CronManagerMcpToolProvider implements McpToolProvider {

    private static final Logger log = LoggerFactory.getLogger(CronManagerMcpToolProvider.class);
    private static final String SERVER_NAME = "cron-manager";
    private static final String SERVER_DESCRIPTION = "Scheduled job management — create, list, pause, resume, run, and monitor cron jobs";

    private final CronJobManagerService managerService;
    private final ObjectMapper objectMapper;
    /** Caps create_job's toolProfile (SEV-067). */
    private JobToolProfilePolicy profilePolicy = JobToolProfilePolicy.defaults();

    public CronManagerMcpToolProvider(CronJobManagerService managerService) {
        this.managerService = managerService;
        this.objectMapper = new ObjectMapper();
    }

    public CronManagerMcpToolProvider(CronJobManagerService managerService, JobToolProfilePolicy profilePolicy) {
        this(managerService);
        this.profilePolicy = profilePolicy != null ? profilePolicy : JobToolProfilePolicy.defaults();
    }

    @Override
    public String getServerName() {
        return SERVER_NAME;
    }

    @Override
    public String getServerDescription() {
        return SERVER_DESCRIPTION;
    }

    @Override
    public List<McpToolDefinition> getTools() {
        return List.of(
                new McpToolDefinition("create_job",
                        "Create a new scheduled cron job",
                        CREATE_JOB_SCHEMA),
                new McpToolDefinition("list_jobs",
                        "List all cron jobs",
                        EMPTY_SCHEMA),
                new McpToolDefinition("get_job",
                        "Get details of a specific cron job",
                        JOB_ID_SCHEMA),
                new McpToolDefinition("delete_job",
                        "Delete a cron job",
                        JOB_ID_SCHEMA),
                new McpToolDefinition("run_job_now",
                        "Execute a cron job immediately",
                        JOB_ID_SCHEMA),
                new McpToolDefinition("get_job_history",
                        "Get execution history for a cron job",
                        HISTORY_SCHEMA),
                new McpToolDefinition("pause_job",
                        "Pause (disable) a cron job",
                        JOB_ID_SCHEMA),
                new McpToolDefinition("resume_job",
                        "Resume (re-enable) a paused cron job",
                        JOB_ID_SCHEMA)
        );
    }

    @Override
    public McpToolResult execute(String toolName, Map<String, Object> args, TenantContext tenant) {
        try {
            return switch (toolName) {
                case "create_job" -> handleCreateJob(args, tenant);
                case "list_jobs" -> handleListJobs();
                case "get_job" -> handleGetJob(args);
                case "delete_job" -> handleDeleteJob(args);
                case "run_job_now" -> handleRunJobNow(args);
                case "get_job_history" -> handleGetJobHistory(args);
                case "pause_job" -> handlePauseJob(args);
                case "resume_job" -> handleResumeJob(args);
                default -> McpToolResult.error("Unknown tool: " + toolName);
            };
        } catch (Exception e) {
            log.error("MCP tool execution failed: {}", toolName, e);
            return McpToolResult.error("Tool execution failed: " + e.getMessage());
        }
    }

    private McpToolResult handleCreateJob(Map<String, Object> args, TenantContext tenant) throws JacksonException {
        String name = (String) args.getOrDefault("name", "Unnamed Job");
        String schedule = blankToNull((String) args.get("schedule"));
        String runAtText = blankToNull((String) args.get("runAt"));
        String prompt = (String) args.get("prompt");
        String agentId = (String) args.getOrDefault("agentId", "default");
        String timezone = (String) args.getOrDefault("timezone", "UTC");
        boolean enabled = (Boolean) args.getOrDefault("enabled", true);
        boolean removeOnComplete = (Boolean) args.getOrDefault("removeOnComplete", false);
        String deliveryChannel = blankToNull((String) args.get("deliveryChannel"));
        String deliveryTarget = blankToNull((String) args.get("deliveryTarget"));
        Object profileArg = args.get("toolProfile");
        Optional<ToolProfile> requestedProfile = JobToolProfilePolicy.parse(profileArg == null ? null : profileArg.toString());
        if (requestedProfile.isEmpty()) {
            return McpToolResult.error("Invalid 'toolProfile' '" + profileArg + "'. Valid values: "
                    + JobToolProfilePolicy.validProfileNames());
        }

        if (prompt == null || prompt.isBlank()) {
            return McpToolResult.error("'prompt' is required");
        }
        if (schedule == null && runAtText == null) {
            return McpToolResult.error("Either 'schedule' (cron expression) or 'runAt' (ISO-8601 instant) is required");
        }
        if (schedule != null && runAtText != null) {
            return McpToolResult.error("Give either 'schedule' or 'runAt', not both");
        }
        Instant runAt = null;
        if (runAtText != null) {
            try {
                runAt = Instant.parse(runAtText);
            } catch (DateTimeParseException e) {
                return McpToolResult.error("'runAt' must be an ISO-8601 instant such as 2026-12-24T09:00:00Z, got '"
                        + runAtText + "'");
            }
        }
        if (deliveryTarget != null && deliveryChannel == null) {
            return McpToolResult.error("'deliveryTarget' needs a 'deliveryChannel'");
        }

        String tenantId = tenant != null ? tenant.getTenantId() : null;

        CronJob cronJob = CronJob.builder()
                .id(UUID.randomUUID().toString())
                .name(name)
                .agentId(agentId)
                .schedule(schedule)
                .runAt(runAt)
                .removeOnComplete(removeOnComplete)
                .timezone(timezone)
                .prompt(prompt)
                .deliveryChannel(deliveryChannel)
                .deliveryTarget(deliveryTarget)
                .enabled(enabled)
                .tenantId(tenantId)
                .build();

        JobToolProfilePolicy.Decision profileDecision = profilePolicy.decideForCurrentCaller(requestedProfile.get());
        if (profileDecision.clamped()) {
            profilePolicy.logClamp(cronJob.id(), profileDecision);
        }
        CronJobDefinition definition = new CronJobDefinition(
                cronJob, null, null, null, profileDecision.effective(), List.of());

        try {
            CronJobDefinition created = managerService.createJob(definition);
            return McpToolResult.success(JobProfileClampMessage.prefix(created, profileDecision) + toJson(created));
        } catch (IllegalArgumentException e) {
            return McpToolResult.error(e.getMessage());
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private McpToolResult handleListJobs() throws JacksonException {
        List<CronJobDefinition> jobs = managerService.listJobs();
        return McpToolResult.success(toJson(jobs));
    }

    private McpToolResult handleGetJob(Map<String, Object> args) throws JacksonException {
        String jobId = requireString(args, "jobId");
        return managerService.getJob(jobId)
                .map(def -> {
                    try {
                        return McpToolResult.success(toJson(def));
                    } catch (JacksonException e) {
                        return McpToolResult.error("Serialization failed: " + e.getMessage());
                    }
                })
                .orElse(McpToolResult.error("Job not found: " + jobId));
    }

    private McpToolResult handleDeleteJob(Map<String, Object> args) {
        String jobId = requireString(args, "jobId");
        boolean deleted = managerService.deleteJob(jobId);
        return deleted
                ? McpToolResult.success("{\"deleted\": true, \"jobId\": \"" + jobId + "\"}")
                : McpToolResult.error("Job not found: " + jobId);
    }

    private McpToolResult handleRunJobNow(Map<String, Object> args) {
        String jobId = requireString(args, "jobId");
        String runId = managerService.runNow(jobId);
        return McpToolResult.success("{\"launched\": true, \"jobId\": \"" + jobId + "\", \"runId\": \"" + runId + "\"}");
    }

    private McpToolResult handleGetJobHistory(Map<String, Object> args) throws JacksonException {
        String jobId = requireString(args, "jobId");
        int limit = args.containsKey("limit") ? ((Number) args.get("limit")).intValue() : 20;
        List<CronExecutionRecord> history = managerService.getJobHistory(jobId, limit);
        return McpToolResult.success(toJson(history));
    }

    private McpToolResult handlePauseJob(Map<String, Object> args) {
        String jobId = requireString(args, "jobId");
        boolean paused = managerService.pauseJob(jobId);
        return paused
                ? McpToolResult.success("{\"paused\": true, \"jobId\": \"" + jobId + "\"}")
                : McpToolResult.error("Job not found: " + jobId);
    }

    private McpToolResult handleResumeJob(Map<String, Object> args) {
        String jobId = requireString(args, "jobId");
        boolean resumed = managerService.resumeJob(jobId);
        return resumed
                ? McpToolResult.success("{\"resumed\": true, \"jobId\": \"" + jobId + "\"}")
                : McpToolResult.error("Job not found: " + jobId);
    }

    private String requireString(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null) throw new IllegalArgumentException("Missing required parameter: " + key);
        return value.toString();
    }

    private String toJson(Object value) throws JacksonException {
        return objectMapper.writeValueAsString(value);
    }

    // --- JSON Schema constants ---

    private static final String EMPTY_SCHEMA = """
            {"type": "object", "properties": {}}""";

    private static final String JOB_ID_SCHEMA = """
            {"type": "object", "properties": {"jobId": {"type": "string", "description": "The cron job ID"}}, "required": ["jobId"]}""";

    private static final String CREATE_JOB_SCHEMA = """
            {"type": "object", "properties": {\
            "name": {"type": "string", "description": "Human-readable job name"},\
            "schedule": {"type": "string", "description": "Recurring job: 5-field cron expression (minute hour day-of-month month day-of-week). Supports *, ranges 1-5, lists 1,15, steps */15, ?, names JAN-DEC and SUN-SAT, and @daily/@hourly/@weekly/@monthly/@yearly. Example: '0 7 * * MON-FRI'"},\
            "runAt": {"type": "string", "format": "date-time", "description": "One-shot job: ISO-8601 instant to run once, e.g. 2026-12-24T09:00:00Z. Use instead of schedule"},\
            "removeOnComplete": {"type": "boolean", "description": "One-shot only: delete the job after it runs instead of disabling it (default: false)"},\
            "prompt": {"type": "string", "description": "The prompt to send to the agent"},\
            "agentId": {"type": "string", "description": "Agent ID (default: 'default')"},\
            "timezone": {"type": "string", "description": "IANA time zone the schedule is evaluated in (default: 'UTC')"},\
            "deliveryChannel": {"type": "string", "description": "Channel id that receives the agent's response, e.g. telegram, slack, email. Responses that are blank or exactly NO_UPDATE are not delivered"},\
            "deliveryTarget": {"type": "string", "description": "Recipient on the delivery channel: chat id, channel id or e-mail address"},\
            "enabled": {"type": "boolean", "description": "Whether job is enabled (default: true)"},\
            "toolProfile": {"type": "string", "description": "Tool profile: NONE, MINIMAL, WEBHOOK_SAFE, MESSAGING, CODING, FULL (default: MINIMAL). Capped: the job gets the least privileged of this, your own tool profile and the operator ceiling jaiclaw.cron.manager.max-tool-profile (default MESSAGING); a higher request is lowered, not rejected"}\
            }, "required": ["prompt"]}""";

    private static final String HISTORY_SCHEMA = """
            {"type": "object", "properties": {\
            "jobId": {"type": "string", "description": "The cron job ID"},\
            "limit": {"type": "integer", "description": "Max records to return (default: 20)"}\
            }, "required": ["jobId"]}""";
}
