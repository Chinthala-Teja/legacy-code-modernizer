package com.modernizer.graph.builder;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import com.modernizer.graph.model.*;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.logging.Logger;

/**
 * Builds the Test Graph — the foundation for test preservation guardrails.
 */
public class TestGraphBuilder {

    private static final Logger LOG = Logger.getLogger(TestGraphBuilder.class.getName());

    // Annotation markers for test methods
    private static final Set<String> TEST_ANNOTATIONS = Set.of(
            "Test", "ParameterizedTest", "RepeatedTest",
            "TestFactory", "TestTemplate"
    );

    private static final Set<String> LIFECYCLE_ANNOTATIONS = Set.of(
            "BeforeEach", "AfterEach", "BeforeAll", "AfterAll",
            "Before", "After", "BeforeClass", "AfterClass"
    );

    // Assertion methods ranked by strength (higher = stronger)
    private static final Map<String, Integer> ASSERTION_STRENGTH = Map.ofEntries(
            Map.entry("assertEquals",      10),
            Map.entry("assertSame",        10),
            Map.entry("assertArrayEquals", 10),
            Map.entry("assertThrows",      10),
            Map.entry("assertThat",         8),
            Map.entry("assertNotNull",      5),
            Map.entry("assertNull",         5),
            Map.entry("assertTrue",         3),
            Map.entry("assertFalse",        3),
            Map.entry("assertNotEquals",    7),
            Map.entry("fail",              10)
    );

    private final String projectRoot;
    private final JavaParser parser;
    private final CodeGraph testGraph;

    public TestGraphBuilder(String projectRoot) {
        this.projectRoot = projectRoot;
        this.parser = new JavaParser();
        this.testGraph = new CodeGraph(CodeGraph.GraphType.TEST_GRAPH, projectRoot);
    }

    // ── Public API ────────────────────────────────────────────────

    public CodeGraph build() throws IOException {
        LOG.info("Building test graph for: " + projectRoot);

        Files.walkFileTree(Paths.get(projectRoot), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.toString().endsWith(".java")) {
                    try { processFile(file.toAbsolutePath().toString()); }
                    catch (IOException e) { LOG.warning("Failed: " + file); }
                }
                return FileVisitResult.CONTINUE;
            }
        });

        LOG.info("Test graph built: " + testGraph);
        return testGraph;
    }

    // ── File processing ───────────────────────────────────────────

    private void processFile(String filePath) throws IOException {
        ParseResult<CompilationUnit> result = parser.parse(Paths.get(filePath));
        if (!result.isSuccessful() || result.getResult().isEmpty()) return;

        CompilationUnit cu = result.getResult().get();
        String packageName = cu.getPackageDeclaration()
                               .map(pd -> pd.getNameAsString()).orElse("");

        cu.findAll(ClassOrInterfaceDeclaration.class).forEach(classDecl -> {
            // Only process test classes
            if (isTestClass(classDecl)) {
                processTestClass(classDecl, packageName, filePath);
            }
        });
    }

    private boolean isTestClass(ClassOrInterfaceDeclaration classDecl) {
        // Has any @Test method, or class name ends with Test/Tests/TestCase
        boolean hasTestMethod = classDecl.getMethods().stream()
                .anyMatch(m -> m.getAnnotations().stream()
                        .anyMatch(a -> TEST_ANNOTATIONS.contains(a.getNameAsString())));
        String name = classDecl.getNameAsString();
        boolean testNaming = name.endsWith("Test") || name.endsWith("Tests")
                || name.endsWith("TestCase") || name.startsWith("Test");
        return hasTestMethod || testNaming;
    }

    // ── Test class processing ─────────────────────────────────────

    private void processTestClass(ClassOrInterfaceDeclaration classDecl,
                                   String packageName, String filePath) {
        String className = packageName.isEmpty()
                ? classDecl.getNameAsString()
                : packageName + "." + classDecl.getNameAsString();
        String classId = "testclass:" + className;

        GraphNode classNode = new GraphNode(classId, GraphNode.NodeType.CLASS,
                classDecl.getNameAsString(), className, filePath,
                classDecl.getBegin().map(p -> p.line).orElse(0),
                classDecl.getEnd().map(p -> p.line).orElse(0));

        classNode.addProperty("isTestClass",  true);
        classNode.addProperty("annotations",  extractAnnotations(classDecl));
        testGraph.addNode(classNode);

        // Lifecycle methods
        classDecl.getMethods().forEach(method -> {
            List<String> annotations = extractAnnotations(method);
            boolean isLifecycle = annotations.stream()
                    .anyMatch(LIFECYCLE_ANNOTATIONS::contains);
            if (isLifecycle) {
                processLifecycleMethod(method, classId, className, filePath);
            }
        });

        // Test methods
        classDecl.getMethods().forEach(method -> {
            List<String> annotations = extractAnnotations(method);
            boolean isTest = annotations.stream()
                    .anyMatch(TEST_ANNOTATIONS::contains);
            if (isTest) {
                processTestMethod(method, classId, className, filePath);
            }
        });

        // Mock fields (class-level)
        classDecl.getFields().forEach(field -> {
            List<String> annotations = extractAnnotations(field);
            if (annotations.contains("Mock") || annotations.contains("MockBean")
                    || annotations.contains("Spy") || annotations.contains("InjectMocks")) {
                processMockField(field, classId, className, filePath);
            }
        });
    }

    private void processLifecycleMethod(MethodDeclaration method,
                                          String classId, String className,
                                          String filePath) {
        String methodId = "lifecycle:" + className + "#" + method.getNameAsString();
        GraphNode node = new GraphNode(methodId, GraphNode.NodeType.METHOD,
                method.getNameAsString(),
                className + "." + method.getNameAsString(),
                filePath,
                method.getBegin().map(p -> p.line).orElse(0),
                method.getEnd().map(p -> p.line).orElse(0));
        node.addProperty("isLifecycle",  true);
        node.addProperty("annotations",  extractAnnotations(method));
        testGraph.addNode(node);
        testGraph.addEdge(new GraphEdge(classId, methodId,
                GraphEdge.EdgeType.HAS_METHOD));
    }

    // ── Test method processing ────────────────────────────────────

    private void processTestMethod(MethodDeclaration method,
                                    String classId, String className,
                                    String filePath) {
        String methodId = "testmethod:" + className + "#" + method.getNameAsString();
        List<String> annotations = extractAnnotations(method);

        GraphNode methodNode = new GraphNode(methodId, GraphNode.NodeType.METHOD,
                method.getNameAsString(),
                className + "." + method.getNameAsString(),
                filePath,
                method.getBegin().map(p -> p.line).orElse(0),
                method.getEnd().map(p -> p.line).orElse(0));

        methodNode.addProperty("isTest",         true);
        methodNode.addProperty("annotations",    annotations);
        methodNode.addProperty("isDisabled",     annotations.contains("Disabled")
                                               || annotations.contains("Ignore"));
        methodNode.addProperty("isParameterized",annotations.contains("ParameterizedTest"));
        methodNode.addProperty("contentHash",    hashContent(method.toString()));

        testGraph.addNode(methodNode);
        testGraph.addEdge(new GraphEdge(classId, methodId,
                GraphEdge.EdgeType.HAS_METHOD));

        if (method.getBody().isEmpty()) return;

        String methodSource = method.toString();

        // Scan assertions
        scanAssertions(methodSource, methodId, className, filePath, method);

        // Scan mock verifications
        scanMockVerifications(methodSource, methodId, className, filePath, method);

        // Record expected exception from @Test(expected=...) or assertThrows
        if (methodSource.contains("assertThrows")) {
            methodNode.addProperty("hasExceptionAssertion", true);
        }

        // Count parameterized test cases from @MethodSource / @CsvSource
        countParameterizedCases(method, methodNode, methodSource);
    }

    // ── Assertion scanning ────────────────────────────────────────

    private void scanAssertions(String methodSource, String methodId,
                                 String className, String filePath,
                                 MethodDeclaration method) {
        int assertionIndex = 0;
        for (Map.Entry<String, Integer> entry : ASSERTION_STRENGTH.entrySet()) {
            String assertName = entry.getKey();
            int strength = entry.getValue();

            if (methodSource.contains(assertName + "(")) {
                // Count occurrences
                int count = countOccurrences(methodSource, assertName + "(");

                for (int i = 0; i < count; i++) {
                    String assertId = "assert:" + methodId + ":" + assertName + "@" + i;
                    GraphNode assertNode = new GraphNode(assertId,
                            GraphNode.NodeType.API_CALL,
                            assertName, className + "." + assertName,
                            filePath,
                            method.getBegin().map(p -> p.line).orElse(0), 0);

                    assertNode.addProperty("assertionType", assertName);
                    assertNode.addProperty("strength",      strength);
                    assertNode.addProperty("count",         count);
                    assertNode.addProperty("isTrivial",
                            assertName.equals("assertTrue")
                            && methodSource.contains("assertTrue(true)"));

                    testGraph.addNode(assertNode);
                    testGraph.addEdge(new GraphEdge(methodId, assertId,
                            GraphEdge.EdgeType.ASSERTS));
                    assertionIndex++;
                }
            }
        }

        // FIX: Copy to a final variable so the lambda can use it without complaining
        final int finalAssertionIndex = assertionIndex;
        
        // Store aggregate on method node
        testGraph.getNode(methodId).ifPresent(n ->
                n.addProperty("totalAssertions", finalAssertionIndex));
    }

    // ── Mock verification scanning ────────────────────────────────

    private void scanMockVerifications(String methodSource, String methodId,
                                        String className, String filePath,
                                        MethodDeclaration method) {
        // Look for verify(mockName, ...) patterns
        if (!methodSource.contains("verify(")) return;

        int verifyCount = countOccurrences(methodSource, "verify(");
        String verifyId = "verify:" + methodId;

        GraphNode verifyNode = new GraphNode(verifyId,
                GraphNode.NodeType.API_CALL,
                "verify", className + ".verify",
                filePath,
                method.getBegin().map(p -> p.line).orElse(0), 0);

        verifyNode.addProperty("verifyCallCount", verifyCount);
        verifyNode.addProperty("hasNeverVerify",  methodSource.contains("never()"));
        verifyNode.addProperty("hasTimesVerify",  methodSource.contains("times("));
        verifyNode.addProperty("hasAtLeastVerify",methodSource.contains("atLeast("));

        testGraph.addNode(verifyNode);
        testGraph.addEdge(new GraphEdge(methodId, verifyId,
                GraphEdge.EdgeType.VERIFIES));
    }

    // ── Mock field processing ─────────────────────────────────────

    private void processMockField(FieldDeclaration field,
                                   String classId, String className,
                                   String filePath) {
        field.getVariables().forEach(var -> {
            String mockId = "mock:" + className + "#" + var.getNameAsString();
            GraphNode mockNode = new GraphNode(mockId,
                    GraphNode.NodeType.FIELD,
                    var.getNameAsString(),
                    className + "." + var.getNameAsString(),
                    filePath,
                    field.getBegin().map(p -> p.line).orElse(0),
                    field.getEnd().map(p -> p.line).orElse(0));

            mockNode.addProperty("type",        field.getElementType().asString());
            mockNode.addProperty("annotations", extractAnnotations(field));
            mockNode.addProperty("isMock",      true);

            testGraph.addNode(mockNode);
            testGraph.addEdge(new GraphEdge(classId, mockId,
                    GraphEdge.EdgeType.MOCKS));
        });
    }

    // ── Parameterized test case counting ─────────────────────────

    private void countParameterizedCases(MethodDeclaration method,
                                          GraphNode methodNode,
                                          String methodSource) {
        // Count rows in @CsvSource
        if (methodSource.contains("@CsvSource")) {
            long csvRows = Arrays.stream(methodSource.split("\n"))
                    .filter(line -> line.trim().startsWith("\"")
                            && !line.contains("@CsvSource"))
                    .count();
            methodNode.addProperty("csvSourceRows", csvRows);
        }

        // @ValueSource elements
        if (methodSource.contains("@ValueSource")) {
            int braceStart = methodSource.indexOf("@ValueSource");
            int braceEnd   = methodSource.indexOf("}", braceStart);
            if (braceEnd > braceStart) {
                String valueBlock = methodSource.substring(braceStart, braceEnd);
                long count = Arrays.stream(valueBlock.split(",")).count();
                methodNode.addProperty("valueSourceCount", count);
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────

    private List<String> extractAnnotations(MethodDeclaration method) {
        List<String> result = new ArrayList<>();
        method.getAnnotations().forEach(a -> result.add(a.getNameAsString()));
        return result;
    }

    private List<String> extractAnnotations(ClassOrInterfaceDeclaration classDecl) {
        List<String> result = new ArrayList<>();
        classDecl.getAnnotations().forEach(a -> result.add(a.getNameAsString()));
        return result;
    }

    private List<String> extractAnnotations(FieldDeclaration field) {
        List<String> result = new ArrayList<>();
        field.getAnnotations().forEach(a -> result.add(a.getNameAsString()));
        return result;
    }

    private int countOccurrences(String text, String pattern) {
        int count = 0, idx = 0;
        while ((idx = text.indexOf(pattern, idx)) != -1) { count++; idx++; }
        return count;
    }

    private String hashContent(String content) {
        return Integer.toHexString(content.hashCode());
    }
}