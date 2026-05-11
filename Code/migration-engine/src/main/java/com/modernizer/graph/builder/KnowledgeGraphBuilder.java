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
 * Builds the Knowledge Graph — the semantic layer on top of the structural graphs.
 *
 * What it captures:
 *   - Class hierarchy (EXTENDS, IMPLEMENTS edges)
 *   - Package dependencies (DEPENDS_ON edges)
 *   - Deprecated API usages with their modern replacements (DEPRECATED_API, MODERN_REPLACEMENT)
 *   - API usage patterns per method (USES_API edges)
 *
 * The knowledge graph is the primary source of modernization intelligence:
 * it directly tells the AI "this method uses deprecated API X, the replacement is Y".
 */
public class KnowledgeGraphBuilder {

    private static final Logger LOG = Logger.getLogger(KnowledgeGraphBuilder.class.getName());

    // ── Deprecated API registry ───────────────────────────────────
    // Maps deprecated API call pattern → DeprecationRecord
    // In production: load this from a JSON/YAML config file so it's maintainable
    private static final Map<String, DeprecationRecord> DEPRECATED_APIS = new LinkedHashMap<>();

    static {
        // Java core deprecations
        reg("new Integer(",         "Integer.valueOf(",      "Java 9", "Boxing");
        reg("new Double(",          "Double.valueOf(",       "Java 9", "Boxing");
        reg("new Boolean(",         "Boolean.valueOf(",      "Java 9", "Boxing");
        reg("new Long(",            "Long.valueOf(",         "Java 9", "Boxing");
        reg(".stop()",              ".interrupt()",          "Java 1.2", "Thread safety");
        reg(".suspend()",           "Thread coordination",   "Java 1.2", "Thread safety");
        reg("Runtime.getRuntime().exec(", "ProcessBuilder", "Java 5", "Process API");
        reg("new StringBuffer(",    "new StringBuilder(",    "Java 5", "Performance");
        reg("Vector<",              "ArrayList<",            "Java 2", "Collections");
        reg("Hashtable<",           "HashMap<",              "Java 2", "Collections");
        reg("Date(",                "LocalDate/LocalDateTime","Java 8", "Date-Time API");
        reg("Calendar.getInstance()","LocalDateTime.now()",  "Java 8", "Date-Time API");
        reg("new Random(",          "ThreadLocalRandom",     "Java 7", "Concurrency");

        // Testing deprecations
        reg("@RunWith(JUnit4.class)","@ExtendWith",          "JUnit 5", "JUnit migration");
        reg("@RunWith(MockitoJUnitRunner.class)","@ExtendWith(MockitoExtension.class)","JUnit 5","Mockito+JUnit5");
        reg("@Before",              "@BeforeEach",           "JUnit 5", "JUnit migration");
        reg("@After",               "@AfterEach",            "JUnit 5", "JUnit migration");
        reg("@BeforeClass",         "@BeforeAll",            "JUnit 5", "JUnit migration");
        reg("@AfterClass",          "@AfterAll",             "JUnit 5", "JUnit migration");
        reg("@Ignore",              "@Disabled",             "JUnit 5", "JUnit migration");
        reg("Assert.assertEquals(", "Assertions.assertEquals(","JUnit 5","JUnit migration");
        reg("Assert.assertTrue(",   "Assertions.assertTrue(","JUnit 5", "JUnit migration");

        // Spring deprecations
        reg("SpringJUnit4ClassRunner","SpringExtension",     "Spring 5", "Spring migration");
        reg("MockMvcResultMatchers.content().string(",
            "MockMvcResultMatchers.content().json(",         "Spring 5", "Spring REST");

        // Logging
        reg("System.out.println(",  "Logger.info(",          "General", "Logging best practice");
        reg("e.printStackTrace()",  "log.error(",            "General", "Logging best practice");
    }

    private static void reg(String pattern, String replacement,
                             String since, String category) {
        DEPRECATED_APIS.put(pattern, new DeprecationRecord(pattern, replacement, since, category));
    }

    // ── Instance fields ───────────────────────────────────────────

    private final String projectRoot;
    private final JavaParser parser;
    private final CodeGraph astGraph;
    private final CodeGraph knowledgeGraph;

    public KnowledgeGraphBuilder(String projectRoot, CodeGraph astGraph) {
        this.projectRoot = projectRoot;
        this.parser = new JavaParser();
        this.astGraph = astGraph;
        this.knowledgeGraph = new CodeGraph(CodeGraph.GraphType.KNOWLEDGE_GRAPH, projectRoot);
    }

    // ── Public API ────────────────────────────────────────────────

    public CodeGraph build() throws IOException {
        LOG.info("Building knowledge graph for: " + projectRoot);

        // Seed deprecated API nodes (these are reference nodes, not in source)
        DEPRECATED_APIS.forEach((pattern, record) -> {
            GraphNode deprecatedNode = new GraphNode(
                    "deprecated:" + pattern,
                    GraphNode.NodeType.API_CALL,
                    pattern, pattern, "EXTERNAL", 0, 0);
            deprecatedNode.addProperty("replacement", record.replacement);
            deprecatedNode.addProperty("since",       record.since);
            deprecatedNode.addProperty("category",    record.category);
            deprecatedNode.addProperty("isDeprecated", true);
            knowledgeGraph.addNode(deprecatedNode);

            GraphNode replacementNode = new GraphNode(
                    "replacement:" + record.replacement,
                    GraphNode.NodeType.API_CALL,
                    record.replacement, record.replacement, "EXTERNAL", 0, 0);
            replacementNode.addProperty("isModernReplacement", true);
            knowledgeGraph.addNode(replacementNode);

            knowledgeGraph.addEdge(new GraphEdge(
                    "deprecated:" + pattern,
                    "replacement:" + record.replacement,
                    GraphEdge.EdgeType.MODERN_REPLACEMENT,
                    record.category, 1.0));
        });

        // Copy class/interface nodes from AST for hierarchy building
        astGraph.getNodesByType(GraphNode.NodeType.CLASS).forEach(knowledgeGraph::addNode);
        astGraph.getNodesByType(GraphNode.NodeType.INTERFACE).forEach(knowledgeGraph::addNode);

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

        LOG.info("Knowledge graph built: " + knowledgeGraph);
        logDeprecationSummary();
        return knowledgeGraph;
    }

    // ── File processing ───────────────────────────────────────────

    private void processFile(String filePath) throws IOException {
        ParseResult<CompilationUnit> result = parser.parse(Paths.get(filePath));
        if (!result.isSuccessful() || result.getResult().isEmpty()) return;

        CompilationUnit cu = result.getResult().get();
        String packageName = cu.getPackageDeclaration()
                               .map(pd -> pd.getNameAsString()).orElse("");

        // Class hierarchy edges from extends/implements
        cu.findAll(ClassOrInterfaceDeclaration.class).forEach(classDecl -> {
            String className = packageName.isEmpty()
                    ? classDecl.getNameAsString()
                    : packageName + "." + classDecl.getNameAsString();
            String classId = "class:" + className;

            classDecl.getExtendedTypes().forEach(ext ->
                    knowledgeGraph.addEdge(new GraphEdge(classId,
                            "class:" + ext.getNameAsString(),
                            GraphEdge.EdgeType.EXTENDS)));

            classDecl.getImplementedTypes().forEach(impl ->
                    knowledgeGraph.addEdge(new GraphEdge(classId,
                            "class:" + impl.getNameAsString(),
                            GraphEdge.EdgeType.IMPLEMENTS)));

            // Dependency edges from imports
            cu.getImports().forEach(imp -> {
                String importedClass = imp.getNameAsString();
                knowledgeGraph.addEdge(new GraphEdge(classId,
                        "class:" + importedClass,
                        GraphEdge.EdgeType.DEPENDS_ON));
            });

            // Deprecated API scan in methods
            classDecl.getMethods().forEach(method ->
                    scanForDeprecatedAPIs(method, className, filePath));
        });
    }

    // ── Deprecated API scanning ───────────────────────────────────

    private void scanForDeprecatedAPIs(MethodDeclaration method,
                                        String className, String filePath) {
        if (method.getBody().isEmpty()) return;

        String methodSignature = className + "#" + method.getNameAsString() + "("
                + method.getParameters().stream()
                        .map(p -> p.getTypeAsString())
                        .reduce("", (a, b) -> a.isEmpty() ? b : a + "," + b)
                + ")";
        String methodId = "method:" + methodSignature;

        // Ensure method node exists in this graph
        astGraph.getNode(methodId).ifPresent(knowledgeGraph::addNode);

        // Text-based scan for deprecated patterns
        // A more precise approach would use symbol resolution
        String methodSource = method.toString();

        DEPRECATED_APIS.forEach((pattern, record) -> {
            if (methodSource.contains(pattern)) {
                int approxLine = estimateLine(method, pattern);

                // Create a usage node
                String usageId = "usage:" + methodId + ":" + escapeId(pattern) + "@" + approxLine;
                GraphNode usageNode = new GraphNode(usageId,
                        GraphNode.NodeType.API_CALL,
                        pattern, pattern, filePath, approxLine, approxLine);
                usageNode.addProperty("deprecated",   true);
                usageNode.addProperty("pattern",      pattern);
                usageNode.addProperty("replacement",  record.replacement);
                usageNode.addProperty("category",     record.category);
                usageNode.addProperty("since",        record.since);
                usageNode.addProperty("line",         approxLine);
                usageNode.addProperty("methodContext", methodSignature);
                knowledgeGraph.addNode(usageNode);

                // method → usage
                knowledgeGraph.addEdge(new GraphEdge(methodId, usageId,
                        GraphEdge.EdgeType.USES_API));

                // usage → deprecated API reference node
                knowledgeGraph.addEdge(new GraphEdge(usageId,
                        "deprecated:" + pattern,
                        GraphEdge.EdgeType.DEPRECATED_API));
            }
        });
    }

    // ── Helpers ───────────────────────────────────────────────────

    private int estimateLine(MethodDeclaration method, String pattern) {
        // Walk lines of the method source to find the approximate line
        String[] lines = method.toString().split("\n");
        int startLine = method.getBegin().map(p -> p.line).orElse(0);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(pattern)) return startLine + i;
        }
        return startLine;
    }

    private String escapeId(String pattern) {
        return pattern.replaceAll("[^a-zA-Z0-9._]", "_");
    }

    private void logDeprecationSummary() {
        long totalUsages = knowledgeGraph.getEdgesByType(
                GraphEdge.EdgeType.DEPRECATED_API).size();
        LOG.info(String.format(
                "Knowledge graph: %d deprecated API usages found across %d categories",
                totalUsages,
                knowledgeGraph.getEdgesByType(GraphEdge.EdgeType.MODERN_REPLACEMENT).size()));
    }

    // ── Deprecation record ────────────────────────────────────────

    public record DeprecationRecord(String pattern, String replacement,
                                     String since, String category) {}

    public static Map<String, DeprecationRecord> getDeprecatedApis() {
        return Collections.unmodifiableMap(DEPRECATED_APIS);
    }
}
