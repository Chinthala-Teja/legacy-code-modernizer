package com.migration.guardrail;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;

/**
 * Pre/post transformation test suite guardrail.
 *
 * Captures a snapshot of the test suite BEFORE transformation,
 * then compares it AFTER transformation and reports any violations.
 *
 * Checks performed:
 *   1. Test method count — no test may disappear
 *   2. @Disabled / @Ignore — no test may be silently disabled
 *   3. Assertion count per method — no assertions may be removed
 *   4. assertTrue(true) detection — trivial assertion introduced
 *   5. assertThrows / expected exception — exception assertions preserved
 *   6. verify() mock calls — mock verifications preserved
 */
public class GuardrailValidator {

    private static final Logger LOG =
            Logger.getLogger(GuardrailValidator.class.getName());

    private static final Set<String> TEST_ANNOTATIONS = Set.of(
            "Test", "ParameterizedTest", "RepeatedTest",
            "TestFactory", "TestTemplate"
    );

    private static final Set<String> DISABLE_ANNOTATIONS = Set.of(
            "Disabled", "Ignore"
    );

    private static final List<String> ASSERTION_METHODS = List.of(
            "assertEquals", "assertSame", "assertArrayEquals",
            "assertThrows", "assertThat", "assertNotNull",
            "assertNull", "assertTrue", "assertFalse",
            "assertNotEquals", "fail"
    );

    // ── Snapshot capture ──────────────────────────────────────────

    /**
     * Capture a full snapshot of the test suite at a given source root.
     * Call this BEFORE any transformations.
     */
    public static TestSuiteSnapshot captureSnapshot(String testSourceRoot) {
        TestSuiteSnapshot snapshot = new TestSuiteSnapshot();

        List<File> testFiles = collectTestFiles(testSourceRoot);

        for (File file : testFiles) {
            try {
                CompilationUnit cu = StaticJavaParser.parse(file);

                cu.findAll(MethodDeclaration.class).forEach(method -> {
                    boolean isTest = method.getAnnotations().stream()
                            .anyMatch(a -> TEST_ANNOTATIONS.contains(
                                    a.getNameAsString()));
                    if (!isTest) return;

                    String methodId = file.getName() + "#"
                            + method.getNameAsString();
                    String body     = method.toString();

                    TestMethodRecord rec = new TestMethodRecord();
                    rec.methodId         = methodId;
                    rec.fileName         = file.getName();
                    rec.methodName       = method.getNameAsString();
                    rec.annotations      = extractAnnotations(method);
                    rec.isDisabled       = rec.annotations.stream()
                            .anyMatch(DISABLE_ANNOTATIONS::contains);
                    rec.assertionCount   = countAssertions(body);
                    rec.hasThrowsAssertion   = body.contains("assertThrows")
                            || body.contains("expectedException")
                            || body.contains("expected =");
                    rec.hasEmptyCatch     = body.contains("catch")
                            && body.contains("{}");
                    rec.hasTrivialAssert  = body.contains("assertTrue(true)");
                    rec.verifyCallCount   = countOccurrences(body, "verify(");
                    rec.contentHash       = Integer.toHexString(body.hashCode());

                    snapshot.methods.put(methodId, rec);
                });

            } catch (Exception e) {
                LOG.warning("Could not parse test file: "
                        + file.getName() + " — " + e.getMessage());
            }
        }

        LOG.info("Snapshot captured: " + snapshot.methods.size()
                + " test methods across " + testFiles.size() + " files");
        return snapshot;
    }

    // ── Validation ────────────────────────────────────────────────

    /**
     * Compare before/after snapshots and return a list of violations.
     * An empty list means the guardrail passed.
     */
    public static List<GuardrailViolation> validate(
            TestSuiteSnapshot before, TestSuiteSnapshot after) {

        List<GuardrailViolation> violations = new ArrayList<>();

        // 1. Test methods removed entirely
        for (String methodId : before.methods.keySet()) {
            if (!after.methods.containsKey(methodId)) {
                violations.add(new GuardrailViolation(
                        GuardrailViolation.Type.TEST_REMOVED,
                        "Test method removed: " + methodId,
                        methodId));
            }
        }

        // 2. Test methods modified (detailed check)
        for (Map.Entry<String, TestMethodRecord> entry
                : before.methods.entrySet()) {
            String id     = entry.getKey();
            TestMethodRecord bef = entry.getValue();
            TestMethodRecord aft = after.methods.get(id);

            if (aft == null) continue; // Already reported above

            // Was enabled before, now disabled
            if (!bef.isDisabled && aft.isDisabled) {
                violations.add(new GuardrailViolation(
                        GuardrailViolation.Type.TEST_DISABLED,
                        "Test silently disabled: " + id,
                        id));
            }

            // Assertion count dropped
            if (aft.assertionCount < bef.assertionCount) {
                violations.add(new GuardrailViolation(
                        GuardrailViolation.Type.ASSERTIONS_REMOVED,
                        String.format("Assertion count dropped %d→%d in: %s",
                                bef.assertionCount, aft.assertionCount, id),
                        id));
            }

            // assertThrows removed
            if (bef.hasThrowsAssertion && !aft.hasThrowsAssertion) {
                violations.add(new GuardrailViolation(
                        GuardrailViolation.Type.EXCEPTION_ASSERTION_REMOVED,
                        "Exception assertion removed in: " + id,
                        id));
            }

            // Trivial assertion introduced
            if (!bef.hasTrivialAssert && aft.hasTrivialAssert) {
                violations.add(new GuardrailViolation(
                        GuardrailViolation.Type.TRIVIAL_ASSERTION,
                        "assertTrue(true) introduced in: " + id,
                        id));
            }

            // Empty catch block introduced
            if (!bef.hasEmptyCatch && aft.hasEmptyCatch) {
                violations.add(new GuardrailViolation(
                        GuardrailViolation.Type.EMPTY_CATCH,
                        "Empty catch block introduced in: " + id,
                        id));
            }

            // verify() calls removed
            if (aft.verifyCallCount < bef.verifyCallCount) {
                violations.add(new GuardrailViolation(
                        GuardrailViolation.Type.MOCK_VERIFICATION_REMOVED,
                        String.format("verify() count dropped %d→%d in: %s",
                                bef.verifyCallCount, aft.verifyCallCount, id),
                        id));
            }
        }

        // 3. Total count summary
        int countBefore = before.methods.size();
        int countAfter  = after.methods.size();

        if (countAfter < countBefore) {
            violations.add(0, new GuardrailViolation(
                    GuardrailViolation.Type.TEST_COUNT_REDUCED,
                    String.format("Total test count dropped %d→%d",
                            countBefore, countAfter),
                    "GLOBAL"));
        }

        return violations;
    }

    /**
     * Legacy helper — kept for compatibility with simple count checks.
     */
    public static int countTestMethods(String testSourceRoot) {
        return captureSnapshot(testSourceRoot).methods.size();
    }

    // ── File collection ───────────────────────────────────────────

    private static List<File> collectTestFiles(String rootPath) {
        List<File> files = new ArrayList<>();
        walkForTests(new File(rootPath), files);
        return files;
    }

    private static void walkForTests(File dir, List<File> files) {
        File[] entries = dir.listFiles();
        if (entries == null) return;

        for (File entry : entries) {
            if (entry.isDirectory()) {
                String name = entry.getName();
                if (!name.equals("target") && !name.equals(".git")) {
                    walkForTests(entry, files);
                }
            } else if (entry.isFile() && entry.getName().endsWith(".java")) {
                String path = entry.getAbsolutePath().replace('\\', '/');
                // Only test source
                if (path.contains("/src/test/")
                        || entry.getName().endsWith("Test.java")
                        || entry.getName().endsWith("Tests.java")) {
                    files.add(entry);
                }
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────

    private static int countAssertions(String body) {
        return ASSERTION_METHODS.stream()
                .mapToInt(a -> countOccurrences(body, a + "("))
                .sum();
    }

    private static int countOccurrences(String text, String pattern) {
        int count = 0, idx = 0;
        while ((idx = text.indexOf(pattern, idx)) != -1) { count++; idx++; }
        return count;
    }

    private static List<String> extractAnnotations(MethodDeclaration m) {
        List<String> result = new ArrayList<>();
        m.getAnnotations().forEach(a -> result.add(a.getNameAsString()));
        return result;
    }

    // ── Data classes ──────────────────────────────────────────────

    public static class TestSuiteSnapshot {
        public final Map<String, TestMethodRecord> methods = new LinkedHashMap<>();
    }

    public static class TestMethodRecord {
        public String methodId;
        public String fileName;
        public String methodName;
        public List<String> annotations;
        public boolean isDisabled;
        public int assertionCount;
        public boolean hasThrowsAssertion;
        public boolean hasEmptyCatch;
        public boolean hasTrivialAssert;
        public int verifyCallCount;
        public String contentHash;
    }

    public static class GuardrailViolation {
        public enum Type {
            TEST_REMOVED, TEST_DISABLED, TEST_COUNT_REDUCED,
            ASSERTIONS_REMOVED, EXCEPTION_ASSERTION_REMOVED,
            TRIVIAL_ASSERTION, EMPTY_CATCH,
            MOCK_VERIFICATION_REMOVED
        }

        public final Type type;
        public final String message;
        public final String methodId;

        public GuardrailViolation(Type type, String message, String methodId) {
            this.type     = type;
            this.message  = message;
            this.methodId = methodId;
        }

        @Override
        public String toString() {
            return "[" + type + "] " + message;
        }
    }
}