package com.migration;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.migration.ai.AIClient;
import com.migration.backup.BackupManager;
import com.migration.guardrail.GuardrailValidator;
import com.migration.guardrail.GuardrailValidator.*;
import com.migration.rules.JaxbRule;
import com.migration.rules.MigrationRule;
import com.modernizer.graph.GraphPipelineOrchestrator;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.logging.*;

public class MigrationEngine {

    private static final Logger LOG = Logger.getLogger(MigrationEngine.class.getName());

    private static final String SOURCE_ROOT = "C:/Users/knkul/Desktop/minimigration/legacy-app/src/main";
    private static final String TEST_ROOT = "C:/Users/knkul/Desktop/minimigration/legacy-app/src/test";
    private static final String PROJECT_ROOT = "C:/Users/knkul/Desktop/minimigration/legacy-app";
    private static final String BACKUP_DIR = "C:/Users/knkul/Desktop/minimigration/.backups";

    private static final boolean ENABLE_AI = true;

    public static void main(String[] args) throws Exception {
        configureLogging();
        new MigrationEngine().run();
    }

    private final MigrationReport report = new MigrationReport();
    private BackupManager backup;

    public void run() throws Exception {
        LOG.info("=== Java Migration Engine Starting (Safe-Retry Mode) ===");
        
        LOG.info("\n--- Step 1: Pre-flight build ---");
        BuildRunner.runBuild(PROJECT_ROOT);

        backup = new BackupManager(BACKUP_DIR, PROJECT_ROOT);

        LOG.info("\n--- Step 3.5: Building Code Graphs ---");
        GraphPipelineOrchestrator graphOrchestrator = new GraphPipelineOrchestrator(PROJECT_ROOT, BACKUP_DIR + "/graphs");
        graphOrchestrator.smartBuildAndStore();

       LOG.info("\n--- Step 4: Applying migration rules ---");
        List<MigrationRule> rules = RuleRegistry.getRules();
        
        // Grab files from BOTH the main source and the test source
        List<File> javaFiles = new ArrayList<>();
        javaFiles.addAll(ProjectScanner.getJavaFiles(SOURCE_ROOT));
        // javaFiles.addAll(ProjectScanner.getJavaFiles(TEST_ROOT));
        
        Set<String> jaxbDetectedIn = new LinkedHashSet<>();
        AIClient aiClient = ENABLE_AI ? buildAIClient() : null;

        // THE LOOP: This must happen BEFORE Step 5
        for (File file : javaFiles) {
            if (!isWithinContextWindow(file)) {
                LOG.warning("SKIPPING (Size): " + file.getName());
                continue;
            }
            processFile(file, rules, jaxbDetectedIn, aiClient, graphOrchestrator);
        }

        // --- Step 5: Modifying pom.xml ---
        LOG.info("\n--- Step 5: Modifying pom.xml ---");
        PomModifier pomModifier = new PomModifier(PROJECT_ROOT + "/pom.xml");

        // 1. Automatically upgrade the Java Compiler version to 17
        LOG.info("Upgrading Maven compiler to Java 17...");
        pomModifier.updateProperty("maven.compiler.source", "17");
        pomModifier.updateProperty("maven.compiler.target", "17");

        // 2. Automatically swap legacy dependencies for modern ones
        if (!jaxbDetectedIn.isEmpty()) {
            LOG.info("JAXB detected in " + jaxbDetectedIn.size() + " files. Upgrading dependencies...");
            
            // Remove the legacy Java 8 dependencies
            pomModifier.removeDependency("javax.xml.bind", "jaxb-api");
            pomModifier.removeDependency("org.glassfish.jaxb", "jaxb-runtime");
            
            // Inject the modern Java 17 Jakarta dependencies
            pomModifier.addDependency(JaxbRule.JAXB_GROUP_ID, JaxbRule.JAXB_ARTIFACT_ID, JaxbRule.JAXB_VERSION);
            pomModifier.addDependency(JaxbRule.JAXB_IMPL_GROUP, JaxbRule.JAXB_IMPL_ARTIFACT, JaxbRule.JAXB_IMPL_VERSION);
        }
        // ---------------------------------------------------------------

        LOG.info("\n--- Step 7: Final build and Verification ---");
        BuildRunner.BuildResult finalBuild = BuildRunner.runBuild(PROJECT_ROOT);

        // If the build failed, we rollback everything for now to maintain a "Green Build" 
        // while printing the names of the files that were attempted.
        if (!finalBuild.success) {
            LOG.severe("Final build failed. Rolling back all changes to restore stability.");
            backup.rollbackAll();
            report.rolledBack = true;
            report.buildPassed = false;
        } else {
            report.buildPassed = true;
        }

        printReport(report);
    }

    private boolean isWithinContextWindow(File file) {
        try {
            return Files.readString(file.toPath()).length() < 25000;
        } catch (Exception e) { return false; }
    }

private void processFile(File file, List<MigrationRule> rules, Set<String> jaxbDetectedIn, AIClient aiClient, GraphPipelineOrchestrator orchestrator) {
        try {
            String originalSource = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            CompilationUnit cu = StaticJavaParser.parse(file);
            boolean modified = false;

            // 1. PRE-SCAN: Check the original file to see what POM dependencies we need
            for (MigrationRule rule : rules) {
                if (rule.detect(cu)) {
                    jaxbDetectedIn.add(file.getName());
                }
            }

            // 2. AI REWRITE: Let the AI attempt the complex modernizations
            if (ENABLE_AI && aiClient != null) {
                CompilationUnit aiCu = tryAIEnhancement(file, originalSource, aiClient, orchestrator);
                if (aiCu != null) {
                    cu = aiCu;
                    modified = true;
                }
            }

            // 3. POST-PROCESSOR ENFORCEMENT: Run manual rules over the AI's output!
            for (MigrationRule rule : rules) {
                if (rule.detect(cu)) {
                    rule.apply(cu);
                    modified = true;
                }
            }

            // 4. Save the file if anything changed
            if (modified) {
                Files.writeString(file.toPath(), cu.toString(), StandardCharsets.UTF_8);
                LOG.info("Modernized: " + file.getName());
            }

        } catch (Exception e) {
            LOG.severe("Error processing file " + file.getName() + ": " + e.getMessage());
        }
    }

    private CompilationUnit tryAIEnhancement(File file, String originalSource, AIClient aiClient, GraphPipelineOrchestrator orchestrator) {
        try {
            List<String> methodIds = orchestrator.getMethodIdsForFile(file.getAbsolutePath());
            String context = methodIds.isEmpty() ? "" : orchestrator.getContextForMethod(methodIds.get(0), "");
            String enrichedPrompt = "ORIGINAL CODE:\n" + originalSource + "\n\nGRAPH CONTEXT:\n" + context;
            String aiResult = aiClient.modernizeSimple(enrichedPrompt);
            return StaticJavaParser.parse(aiResult);
        } catch (Exception e) { return null; }
    }

    private static AIClient buildAIClient() {
        return AIClient.github(System.getenv("GITHUB_TOKEN")); 
    }

    private static void configureLogging() {
        Logger root = Logger.getLogger("");
        root.setLevel(Level.INFO);
        for (Handler h : root.getHandlers()) h.setFormatter(new SimpleFormatter());
    }

    private void printReport(MigrationReport r) {
        System.out.println("\n╔══════════════════════════════════════════════╗");
        System.out.println("║             Migration Report                 ║");
        System.out.println("╠══════════════════════════════════════════════╣");
        System.out.printf("║  Final Build Passed: %-24s║%n", r.buildPassed);
        System.out.printf("║  Modified Files:     %-24d║%n", r.modified.size());
        System.out.printf("║  State Rolled Back:  %-24s║%n", r.rolledBack);
        System.out.println("╠══════════════════════════════════════════════╣");
        if (!r.modified.isEmpty()) {
            System.out.println("║  Files Processed:                            ║");
            for(String f : r.modified) System.out.printf("║  - %-42s║%n", f);
        }
        System.out.println("╚══════════════════════════════════════════════╝");
    }

    private static class MigrationReport {
        boolean buildPassed = false, rolledBack = false;
        List<String> modified = new ArrayList<>();
    }
}