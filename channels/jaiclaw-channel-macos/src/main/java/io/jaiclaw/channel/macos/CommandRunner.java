package io.jaiclaw.channel.macos;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/** Runs an external command (argv form, no shell). Abstracted so tests never run osascript. */
@FunctionalInterface
public interface CommandRunner {

    /** Exit code and combined stdout/stderr. */
    record Result(int exitCode, String output) {}

    Result run(List<String> command, Duration timeout) throws IOException, InterruptedException;

    /** {@link ProcessBuilder}-based runner; the process is killed when it exceeds the timeout. */
    CommandRunner PROCESS = (command, timeout) -> {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        process.getOutputStream().close();
        boolean finished = process.waitFor(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        if (!finished) {
            process.destroyForcibly();
            return new Result(-1, "timed out after " + timeout);
        }
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        return new Result(process.exitValue(), output.strip());
    };
}
