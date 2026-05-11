package com.migration;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Walks a source tree and collects all .java files that should
 * be processed by migration rules.
 *
 * Fixes vs original:
 *   - dir.listFiles() null check (returns null on I/O error or non-directory)
 *   - Skips test directories (src/test) — never apply rules to test code
 *   - Skips build output (target/, build/, .mvn/)
 *   - Skips hidden directories (.git, .idea, etc.)
 */
public class ProjectScanner {

    private static final Logger LOG =
            Logger.getLogger(ProjectScanner.class.getName());

    // Directories we must never enter
    private static final List<String> SKIP_DIRS = List.of(
            "target", "build", ".git", ".idea", ".mvn",
            "node_modules", "out", ".gradle"
    );

    /**
     * Returns all production .java files under rootPath.
     * Test source files (src/test/**) are excluded.
     */
    public static List<File> getJavaFiles(String rootPath) {
        File root = new File(rootPath);

        if (!root.exists()) {
            LOG.severe("Source root does not exist: " + rootPath);
            return List.of();
        }
        if (!root.isDirectory()) {
            LOG.severe("Source root is not a directory: " + rootPath);
            return List.of();
        }

        List<File> javaFiles = new ArrayList<>();
        scanDirectory(root, javaFiles);
        LOG.info("ProjectScanner found " + javaFiles.size()
                + " Java files under " + rootPath);
        return javaFiles;
    }

    private static void scanDirectory(File dir, List<File> javaFiles) {
        File[] entries = dir.listFiles();   // FIX: was called without null check

        if (entries == null) {
            // Can happen on permission errors or if path is not a directory
            LOG.warning("Cannot list directory: " + dir.getAbsolutePath());
            return;
        }

        for (File entry : entries) {
            if (entry.isDirectory()) {
                if (shouldSkipDirectory(entry)) {
                    LOG.fine("Skipping directory: " + entry.getName());
                    continue;
                }
                scanDirectory(entry, javaFiles);

            } else if (entry.isFile()
                    && entry.getName().endsWith(".java")
                    && !isTestFile(entry)) {
                javaFiles.add(entry);
            }
        }
    }

    /**
     * Skip known build output and VCS directories.
     * These never contain production source that needs migration.
     */
    private static boolean shouldSkipDirectory(File dir) {
        String name = dir.getName();

        // Known skip list
        if (SKIP_DIRS.contains(name.toLowerCase())) return true;

        // Hidden directories (starts with dot)
        if (name.startsWith(".")) return true;

        // Skip src/test completely — NEVER apply rules to test code
        String absolutePath = dir.getAbsolutePath().replace('\\', '/');
        if (absolutePath.contains("/src/test/")) return true;
        if (absolutePath.contains("\\src\\test\\")) return true;

        return false;
    }

    /**
     * Additional safety check: skip files whose path contains test markers
     * even if the directory scan missed them.
     */
    private static boolean isTestFile(File file) {
        String path = file.getAbsolutePath().replace('\\', '/');
        return path.contains("/src/test/")
                || path.contains("/test/java/")
                || file.getName().endsWith("Test.java")
                || file.getName().endsWith("Tests.java")
                || file.getName().endsWith("TestCase.java")
                || file.getName().startsWith("Test");
    }
}