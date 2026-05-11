package com.migration.backup;

import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.logging.Logger;

/**
 * Creates and restores per-file backups before any transformation.
 *
 * Every file that is about to be written gets a backup copy in:
 *   {backupRoot}/{timestamp}/{relative/path/to/File.java}
 *
 * If the final build fails, call rollbackAll() to restore every
 * file to its pre-transformation state.
 */
public class BackupManager {

    private static final Logger LOG =
            Logger.getLogger(BackupManager.class.getName());

    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final Path backupRoot;
    private final String sessionId;
    private final String projectRoot;

    // Files backed up in this session: originalPath → backupPath
    private final Map<Path, Path> backups = new LinkedHashMap<>();

    public BackupManager(String backupDirectory, String projectRoot) throws IOException {
        this.projectRoot = new File(projectRoot).getCanonicalPath();
        this.sessionId   = LocalDateTime.now().format(TS_FMT);
        this.backupRoot  = Paths.get(backupDirectory, sessionId);
        Files.createDirectories(backupRoot);
        LOG.info("Backup session started: " + backupRoot);
    }

    /**
     * Back up a file before it is modified.
     * Safe to call multiple times on the same file — only the first call
     * creates the backup (preserving the true original).
     */
    public void backup(File file) throws IOException {
        Path original = file.toPath().toAbsolutePath().normalize();

        if (backups.containsKey(original)) {
            return; 
        }

        // Compute relative path from project root to preserve directory structure
        Path projectRootPath = Paths.get(projectRoot).toAbsolutePath().normalize();
        Path relativePath;
        try {
            relativePath = projectRootPath.relativize(original);
        } catch (IllegalArgumentException e) {
            // File is outside project root — use just the filename
            relativePath = Paths.get(file.getName());
        }

        Path backupPath = backupRoot.resolve(relativePath);
        Files.createDirectories(backupPath.getParent());
        Files.copy(original, backupPath, StandardCopyOption.REPLACE_EXISTING);

        backups.put(original, backupPath);
        LOG.fine("Backed up: " + original + " → " + backupPath);
    }

    /**
     * Restore all backed-up files to their original state.
     * Called when the post-transformation build fails.
     */
    public void rollbackAll() {
        LOG.warning("Rolling back all " + backups.size() + " modified files...");
        int restored = 0;
        int failed   = 0;

        for (Map.Entry<Path, Path> entry : backups.entrySet()) {
            Path original = entry.getKey();
            Path backup   = entry.getValue();
            try {
                Files.copy(backup, original, StandardCopyOption.REPLACE_EXISTING);
                LOG.info("Restored: " + original);
                restored++;
            } catch (IOException e) {
                LOG.severe("FAILED to restore: " + original
                        + " from backup " + backup
                        + " — MANUAL RESTORE REQUIRED. Error: " + e.getMessage());
                failed++;
            }
        }

        LOG.warning("Rollback complete: " + restored + " restored, "
                + failed + " failed.");

        if (failed > 0) {
            LOG.severe("ATTENTION: " + failed + " file(s) could not be restored. "
                    + "Backups are in: " + backupRoot);
        }
    }

    /**
     * Restore a single file. Used for per-file rollback when one
     * rule fails but others succeeded.
     */
    public boolean rollback(File file) {
        Path original = file.toPath().toAbsolutePath().normalize();
        Path backup   = backups.get(original);

        if (backup == null) {
            LOG.warning("No backup found for: " + original);
            return false;
        }

        try {
            Files.copy(backup, original, StandardCopyOption.REPLACE_EXISTING);
            LOG.info("Rolled back: " + original);
            return true;
        } catch (IOException e) {
            LOG.severe("Failed to rollback: " + original + " — " + e.getMessage());
            return false;
        }
    }

    public int backedUpCount()  { return backups.size(); }
    public Path getBackupRoot() { return backupRoot; }
    public String getSessionId(){ return sessionId; }
}