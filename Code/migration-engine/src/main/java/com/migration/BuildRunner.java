package com.migration;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Runs the Maven build for the legacy project and captures output.
 *
 * Fixes vs original:
 *   - Cross-platform: uses "mvn" on Linux/Mac, "mvn.cmd" on Windows
 *   - Build timeout (10 minutes) — process.waitFor() blocks forever without it
 *   - Separate stdout/stderr capture — you can see exactly what failed
 *   - Returns a BuildResult with exit code + output, not just a boolean
 *   - Project path is passed in, not hardcoded
 *   - Stream draining happens in a background thread to prevent pipe buffer deadlock
 */
public class BuildRunner {

    private static final Logger LOG =
            Logger.getLogger(BuildRunner.class.getName());

    private static final int BUILD_TIMEOUT_MINUTES = 10;

    // ── Public API ────────────────────────────────────────────────

    public static BuildResult runBuild(String projectPath) {
        return runBuild(projectPath, List.of("clean", "compile", "-B", "--no-transfer-progress"));
    }

    public static BuildResult runBuild(String projectPath, List<String> goals) {
        String mvnCommand = isWindows() ? "mvn.cmd" : "mvn";

        List<String> command = new java.util.ArrayList<>();
        command.add(mvnCommand);
        command.addAll(goals);

        LOG.info("Running: " + String.join(" ", command)
                + " in " + projectPath);

        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.directory(new File(projectPath));

            // Separate stdout and stderr — don't merge them
            // so we can tell build errors from output
            pb.redirectErrorStream(false);

            Process process = pb.start();

            // Drain stdout and stderr in background threads.
            // Without this, the child process blocks when its pipe buffer fills
            // and waitFor() deadlocks.
            StringBuffer stdoutBuf = new StringBuffer();
            StringBuffer stderrBuf = new StringBuffer();

            Thread stdoutDrain = drainStream(
                    process.getInputStream(), stdoutBuf, "stdout");
            Thread stderrDrain = drainStream(
                    process.getErrorStream(), stderrBuf, "stderr");

            stdoutDrain.start();
            stderrDrain.start();

            // Wait with timeout — never block forever
            boolean finished = process.waitFor(
                    BUILD_TIMEOUT_MINUTES, TimeUnit.MINUTES);

            stdoutDrain.join(5000);
            stderrDrain.join(5000);

            if (!finished) {
                process.destroyForcibly();
                LOG.severe("Build timed out after " + BUILD_TIMEOUT_MINUTES + " minutes");
                return BuildResult.timeout();
            }

            int exitCode = process.exitValue();
            String stdout = stdoutBuf.toString();
            String stderr = stderrBuf.toString();

            if (exitCode != 0) {
                LOG.warning("Build FAILED (exit " + exitCode + ")");
                LOG.warning("STDERR:\n" + stderr);
            } else {
                LOG.info("Build PASSED");
            }

            return new BuildResult(exitCode, stdout, stderr);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.severe("Build interrupted");
            return BuildResult.error("Build interrupted: " + e.getMessage());

        } catch (IOException e) {
            LOG.severe("Failed to start Maven: " + e.getMessage()
                    + "\nMake sure 'mvn' is on your PATH.");
            return BuildResult.error("Failed to start Maven: " + e.getMessage());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────

    /** Background thread that reads a stream into a StringBuffer. */
    private static Thread drainStream(InputStream stream,
                                       StringBuffer buffer,
                                       String label) {
        return new Thread(() -> {
            try (var reader = new BufferedReader(
                    new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    buffer.append(line).append("\n");
                    // Also print to console so user sees live progress
                    System.out.println("[" + label + "] " + line);
                }
            } catch (IOException e) {
                LOG.fine("Stream drain ended: " + label + " — " + e.getMessage());
            }
        }, "drain-" + label);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "")
                     .toLowerCase().contains("win");
    }

    // ── Result type ───────────────────────────────────────────────

    public static class BuildResult {
        public final boolean success;
        public final int exitCode;
        public final String stdout;
        public final String stderr;
        public final boolean timedOut;
        public final String errorMessage;

        public BuildResult(int exitCode, String stdout, String stderr) {
            this.exitCode     = exitCode;
            this.success      = exitCode == 0;
            this.stdout       = stdout;
            this.stderr       = stderr;
            this.timedOut     = false;
            this.errorMessage = null;
        }

        private BuildResult(boolean timedOut, String errorMessage) {
            this.exitCode     = -1;
            this.success      = false;
            this.stdout       = "";
            this.stderr       = "";
            this.timedOut     = timedOut;
            this.errorMessage = errorMessage;
        }

        static BuildResult timeout() {
            return new BuildResult(true, "Build timed out");
        }

        static BuildResult error(String message) {
            return new BuildResult(false, message);
        }

        /** Extract failing test names from Maven Surefire output. */
        public List<String> getFailingTests() {
            List<String> failing = new java.util.ArrayList<>();
            for (String line : stdout.split("\n")) {
                if (line.contains("FAILED") || line.contains("ERROR")) {
                    failing.add(line.trim());
                }
            }
            return failing;
        }

        @Override
        public String toString() {
            return "BuildResult{success=" + success
                    + ", exitCode=" + exitCode
                    + ", timedOut=" + timedOut + "}";
        }
    }
}