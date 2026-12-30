package io.jaiclaw.cronmanager.mcp;

import io.jaiclaw.cronmanager.model.CronJobDefinition;
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy;

/**
 * The sentence {@code create_job} puts in front of its JSON result when the requested tool
 * profile was capped (SEV-067), so the caller — usually a model relaying to a user — sees the
 * clamp plainly instead of discovering it when the job lacks a tool.
 */
final class JobProfileClampMessage {

    private JobProfileClampMessage() {}

    /** Empty when nothing was clamped (the result stays plain JSON); otherwise one line plus newline. */
    static String prefix(CronJobDefinition created, JobToolProfilePolicy.Decision decision) {
        if (!decision.clamped()) {
            return "";
        }
        return "Created job " + created.id() + " with tool profile " + created.toolProfile()
                + " (requested " + decision.requested() + "; capped by " + decision.capDescription() + ")\n";
    }
}
