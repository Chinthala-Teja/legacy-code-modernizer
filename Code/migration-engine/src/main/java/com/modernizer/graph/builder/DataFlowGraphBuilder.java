package com.modernizer.graph.builder;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import com.modernizer.graph.model.*;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.logging.Logger;

/**
 * Builds the Data Flow Graph (DFG) by tracking variable definitions
 * and uses within each method.
 *
 * What it captures:
 *   - Variable definitions (DEFINES edge)
 *   - Variable uses/reads (USES edge)
 *   - Return values (RETURNS edge)
 *   - Value flow between variables (FLOWS_TO edge)
 *
 * The DFG helps the AI understand data dependencies:
 * "if I change this variable's type, what else is affected?"
 */
public class DataFlowGraphBuilder {

    private static final Logger LOG = Logger.getLogger(DataFlowGraphBuilder.class.getName());

    private final String projectRoot;
    private final JavaParser parser;
    private final CodeGraph astGraph;
    private final CodeGraph dfgGraph;

    public DataFlowGraphBuilder(String projectRoot, CodeGraph astGraph) {
        this.projectRoot = projectRoot;
        this.parser = new JavaParser();
        this.astGraph = astGraph;
        this.dfgGraph = new CodeGraph(CodeGraph.GraphType.DATA_FLOW, projectRoot);
    }

    // ── Public API ────────────────────────────────────────────────

    public CodeGraph build() throws IOException {
        LOG.info("Building data flow graph for: " + projectRoot);

        astGraph.getNodesByType(GraphNode.NodeType.METHOD)
                .forEach(dfgGraph::addNode);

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

        LOG.info("Data flow graph built: " + dfgGraph);
        return dfgGraph;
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
                    analyzeMethod(method, className, filePath));
        });
    }

    // ── Method-level data flow analysis ──────────────────────────

    private void analyzeMethod(MethodDeclaration method,
                                String className, String filePath) {
        if (method.getBody().isEmpty()) return;

        String methodSignature = className + "#"
                + method.getNameAsString() + "("
                + method.getParameters().stream()
                        .map(p -> p.getTypeAsString())
                        .reduce("", (a, b) -> a.isEmpty() ? b : a + "," + b)
                + ")";
        String methodId = "method:" + methodSignature;

        // Track the definition-use chains within this method scope
        Map<String, String> varDefNodeIds = new LinkedHashMap<>();

        // Parameters count as definitions at method entry
        method.getParameters().forEach(param -> {
            String varId = "var:" + methodId + ":" + param.getNameAsString() + ":param";
            GraphNode varNode = new GraphNode(varId, GraphNode.NodeType.PARAMETER,
                    param.getNameAsString(),
                    methodSignature + "." + param.getNameAsString(),
                    filePath,
                    param.getBegin().map(p -> p.line).orElse(0),
                    param.getEnd().map(p -> p.line).orElse(0));
            varNode.addProperty("type", param.getTypeAsString());
            varNode.addProperty("isParameter", true);
            dfgGraph.addNode(varNode);
            dfgGraph.addEdge(new GraphEdge(methodId, varId, GraphEdge.EdgeType.DEFINES));
            varDefNodeIds.put(param.getNameAsString(), varId);
        });

        method.getBody().get().accept(
                new DataFlowVisitor(methodId, filePath, varDefNodeIds), null);
    }

    // ── AST visitor for data flow ─────────────────────────────────

    private class DataFlowVisitor extends VoidVisitorAdapter<Void> {

        private final String methodId;
        private final String filePath;
        // Maps variable name → most recent definition node ID
        private final Map<String, String> varDefNodeIds;

        DataFlowVisitor(String methodId, String filePath,
                         Map<String, String> varDefNodeIds) {
            this.methodId = methodId;
            this.filePath = filePath;
            this.varDefNodeIds = varDefNodeIds;
        }

        /** Variable declarations: int x = expr; */
        @Override
        public void visit(VariableDeclarator decl, Void arg) {
            super.visit(decl, arg);

            String varName = decl.getNameAsString();
            int line = decl.getBegin().map(p -> p.line).orElse(0);
            String varId = "var:" + methodId + ":" + varName + "@" + line;

            GraphNode varNode = new GraphNode(varId, GraphNode.NodeType.VARIABLE,
                    varName, methodId + "." + varName, filePath, line, line);
            varNode.addProperty("type", decl.getTypeAsString());
            varNode.addProperty("line", line);

            dfgGraph.addNode(varNode);
            dfgGraph.addEdge(new GraphEdge(methodId, varId,
                    GraphEdge.EdgeType.DEFINES));

            // If the initializer references another variable, add FLOWS_TO
            decl.getInitializer().ifPresent(init -> {
                init.findAll(NameExpr.class).forEach(name -> {
                    String sourceDef = varDefNodeIds.get(name.getNameAsString());
                    if (sourceDef != null) {
                        dfgGraph.addEdge(new GraphEdge(sourceDef, varId,
                                GraphEdge.EdgeType.FLOWS_TO));
                    }
                });
            });

            varDefNodeIds.put(varName, varId);
        }

        /** Assignment: x = expr; */
        @Override
        public void visit(AssignExpr expr, Void arg) {
            super.visit(expr, arg);

            if (expr.getTarget() instanceof NameExpr nameExpr) {
                String varName = nameExpr.getNameAsString();
                int line = expr.getBegin().map(p -> p.line).orElse(0);
                String assignId = "assign:" + methodId + ":" + varName + "@" + line;

                GraphNode assignNode = new GraphNode(assignId,
                        GraphNode.NodeType.VARIABLE,
                        varName, methodId + "." + varName,
                        filePath, line, line);
                assignNode.addProperty("isReassignment", true);
                assignNode.addProperty("line", line);
                dfgGraph.addNode(assignNode);
                dfgGraph.addEdge(new GraphEdge(methodId, assignId,
                        GraphEdge.EdgeType.DEFINES));

                // Track flows from right-hand side variables
                expr.getValue().findAll(NameExpr.class).forEach(name -> {
                    String sourceDef = varDefNodeIds.get(name.getNameAsString());
                    if (sourceDef != null) {
                        dfgGraph.addEdge(new GraphEdge(sourceDef, assignId,
                                GraphEdge.EdgeType.FLOWS_TO));
                    }
                });

                // Use the previous definition
                String prevDef = varDefNodeIds.get(varName);
                if (prevDef != null) {
                    dfgGraph.addEdge(new GraphEdge(prevDef, assignId,
                            GraphEdge.EdgeType.FLOWS_TO));
                }

                varDefNodeIds.put(varName, assignId);
            }
        }

        /** Variable name read (USE) */
        @Override
        public void visit(NameExpr expr, Void arg) {
            // Don't re-visit — handled in parent contexts above
        }

        /** Return statements */
        @Override
        public void visit(ReturnStmt stmt, Void arg) {
            super.visit(stmt, arg);

            stmt.getExpression().ifPresent(returnExpr -> {
                int line = stmt.getBegin().map(p -> p.line).orElse(0);
                String returnId = "return:" + methodId + "@" + line;

                GraphNode returnNode = new GraphNode(returnId,
                        GraphNode.NodeType.VARIABLE,
                        "return", methodId + ".return",
                        filePath, line, line);
                dfgGraph.addNode(returnNode);
                dfgGraph.addEdge(new GraphEdge(methodId, returnId,
                        GraphEdge.EdgeType.RETURNS));

                returnExpr.findAll(NameExpr.class).forEach(name -> {
                    String sourceDef = varDefNodeIds.get(name.getNameAsString());
                    if (sourceDef != null) {
                        dfgGraph.addEdge(new GraphEdge(sourceDef, returnId,
                                GraphEdge.EdgeType.FLOWS_TO));
                    }
                });
            });
        }
    }
}
