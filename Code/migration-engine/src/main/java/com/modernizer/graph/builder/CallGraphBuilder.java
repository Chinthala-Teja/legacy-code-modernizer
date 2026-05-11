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
 * Builds the Call Graph by resolving method call expressions
 * and constructor calls in every method body.
 *
 * What it captures:
 *   - method A calls method B  (CALLS edge)
 *   - method A constructs class B  (CONSTRUCTS edge)
 *   - method A accesses field B  (ACCESSES_FIELD edge)
 *
 * The call graph is critical for the AI context bundle:
 * it tells the LLM what a change to method A affects downstream.
 */
public class CallGraphBuilder {

    private static final Logger LOG = Logger.getLogger(CallGraphBuilder.class.getName());

    private final String projectRoot;
    private final JavaParser parser;
    private final CodeGraph astGraph;      // reference to resolve node IDs
    private final CodeGraph callGraph;

    public CallGraphBuilder(String projectRoot, CodeGraph astGraph) {
        this.projectRoot = projectRoot;
        this.parser = new JavaParser();
        this.astGraph = astGraph;
        this.callGraph = new CodeGraph(CodeGraph.GraphType.CALL_GRAPH, projectRoot);
    }

    // ── Public API ────────────────────────────────────────────────

    public CodeGraph build() throws IOException {
        LOG.info("Building call graph for: " + projectRoot);

        // Copy all method/constructor nodes from AST graph
        astGraph.getNodesByType(GraphNode.NodeType.METHOD)
                .forEach(callGraph::addNode);
        astGraph.getNodesByType(GraphNode.NodeType.CONSTRUCTOR)
                .forEach(callGraph::addNode);
        astGraph.getNodesByType(GraphNode.NodeType.CLASS)
                .forEach(callGraph::addNode);

        Files.walkFileTree(Paths.get(projectRoot), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.toString().endsWith(".java")) {
                    try {
                        processFile(file.toAbsolutePath().toString());
                    } catch (IOException e) {
                        LOG.warning("Failed: " + file);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });

        LOG.info("Call graph built: " + callGraph);
        return callGraph;
    }

    // ── File processing ───────────────────────────────────────────

    private void processFile(String filePath) throws IOException {
        ParseResult<CompilationUnit> result = parser.parse(Paths.get(filePath));
        if (!result.isSuccessful() || result.getResult().isEmpty()) return;

        CompilationUnit cu = result.getResult().get();
        String packageName = cu.getPackageDeclaration()
                               .map(pd -> pd.getNameAsString()).orElse("");

        cu.findAll(ClassOrInterfaceDeclaration.class).forEach(classDecl -> {
            String className = packageName.isEmpty()
                    ? classDecl.getNameAsString()
                    : packageName + "." + classDecl.getNameAsString();

            classDecl.getMethods().forEach(method ->
                    processMethodBody(method, className, filePath));

            classDecl.getConstructors().forEach(ctor ->
                    processConstructorBody(ctor, className, filePath));
        });
    }

    // ── Method body visitor ───────────────────────────────────────

    private void processMethodBody(MethodDeclaration method,
                                    String className, String filePath) {
        if (method.getBody().isEmpty()) return;

        String callerSignature = className + "#"
                + method.getNameAsString() + "("
                + method.getParameters().stream()
                        .map(p -> p.getTypeAsString())
                        .reduce("", (a, b) -> a.isEmpty() ? b : a + "," + b)
                + ")";
        String callerId = "method:" + callerSignature;

        method.getBody().get().accept(new CallVisitor(callerId, filePath), null);
    }

    private void processConstructorBody(ConstructorDeclaration ctor,
                                         String className, String filePath) {
        String callerId = "ctor:" + className + "#"
                + ctor.getNameAsString() + "("
                + ctor.getParameters().stream()
                      .map(p -> p.getTypeAsString())
                      .reduce("", (a, b) -> a.isEmpty() ? b : a + "," + b)
                + ")";

        ctor.getBody().accept(new CallVisitor(callerId, filePath), null);
    }

    // ── AST visitor for call expressions ─────────────────────────

    private class CallVisitor extends VoidVisitorAdapter<Void> {

        private final String callerId;
        private final String filePath;

        CallVisitor(String callerId, String filePath) {
            this.callerId = callerId;
            this.filePath = filePath;
        }

        /** Regular method calls: obj.method(args) or method(args) */
        @Override
        public void visit(MethodCallExpr expr, Void arg) {
            super.visit(expr, arg);

            String methodName = expr.getNameAsString();
            int line = expr.getBegin().map(p -> p.line).orElse(0);

            // Build a best-effort callee ID
            // Full resolution would require symbol resolution (JavaSymbolSolver)
            // Here we record the call with what we know and enrich later
            String calleeId = resolveCalleeId(expr);

            GraphNode callSiteNode = new GraphNode(
                    "callsite:" + callerId + ":" + methodName + "@" + line,
                    GraphNode.NodeType.API_CALL,
                    methodName,
                    methodName,
                    filePath, line, line);

            callSiteNode.addProperty("callerMethod", callerId);
            callSiteNode.addProperty("calleeName", methodName);
            callSiteNode.addProperty("scope", expr.getScope()
                    .map(Object::toString).orElse("this"));
            callSiteNode.addProperty("argCount",
                    expr.getArguments().size());
            callSiteNode.addProperty("line", line);

            callGraph.addNode(callSiteNode);

            // Edge from caller method to call site
            callGraph.addEdge(new GraphEdge(callerId, callSiteNode.getId(),
                    GraphEdge.EdgeType.CALLS));

            // Edge from call site to resolved callee (if found in AST graph)
            if (calleeId != null) {
                callGraph.addEdge(new GraphEdge(callSiteNode.getId(), calleeId,
                        GraphEdge.EdgeType.CALLS));
            }
        }

        /** Object construction: new Foo(args) */
        @Override
        public void visit(ObjectCreationExpr expr, Void arg) {
            super.visit(expr, arg);

            String constructedType = expr.getTypeAsString();
            int line = expr.getBegin().map(p -> p.line).orElse(0);

            GraphNode constructionNode = new GraphNode(
                    "construct:" + callerId + ":" + constructedType + "@" + line,
                    GraphNode.NodeType.API_CALL,
                    constructedType,
                    "new " + constructedType,
                    filePath, line, line);

            constructionNode.addProperty("constructedType", constructedType);
            constructionNode.addProperty("line", line);

            callGraph.addNode(constructionNode);
            callGraph.addEdge(new GraphEdge(callerId, constructionNode.getId(),
                    GraphEdge.EdgeType.CONSTRUCTS));
        }

        /** Field accesses: this.field or obj.field */
        @Override
        public void visit(FieldAccessExpr expr, Void arg) {
            super.visit(expr, arg);

            String fieldName = expr.getNameAsString();
            int line = expr.getBegin().map(p -> p.line).orElse(0);

            callGraph.addEdge(new GraphEdge(callerId,
                    "fieldref:" + expr.getScope() + "." + fieldName,
                    GraphEdge.EdgeType.ACCESSES_FIELD));
        }
    }

    // ── Callee resolution (best-effort without full symbol solver) ──

    /**
     * Attempts to resolve a method call to a known AST graph node ID.
     * Falls back to a partial ID that the knowledge graph enrichment can complete.
     */
    private String resolveCalleeId(MethodCallExpr expr) {
        String methodName = expr.getNameAsString();

        // Try to find by method name in AST graph
        // A full implementation would use JavaSymbolSolver for precise resolution
        return astGraph.getNodesByType(GraphNode.NodeType.METHOD)
                       .stream()
                       .filter(n -> n.getName().equals(methodName))
                       .map(GraphNode::getId)
                       .findFirst()
                       .orElse(null);
    }
}
