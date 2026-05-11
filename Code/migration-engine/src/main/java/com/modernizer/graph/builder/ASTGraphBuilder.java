package com.modernizer.graph.builder;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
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
 * Builds the AST graph for an entire Java project.
 *
 * What it captures:
 *   - Every class, interface, enum
 *   - Every method and constructor with their parameters
 *   - Every field
 *   - Import statements
 *   - Parent–child structural relationships (HAS_METHOD, HAS_FIELD, etc.)
 *
 * The AST graph is the foundation — all other graphs reference its node IDs.
 */
public class ASTGraphBuilder {

    private static final Logger LOG = Logger.getLogger(ASTGraphBuilder.class.getName());

    private final String projectRoot;
    private final JavaParser parser;
    private final CodeGraph graph;

    public ASTGraphBuilder(String projectRoot) {
        this.projectRoot = projectRoot;
        this.parser = new JavaParser();
        this.graph = new CodeGraph(CodeGraph.GraphType.AST, projectRoot);
    }

    // ── Public API ────────────────────────────────────────────────

    /**
     * Walk every .java file under projectRoot and build the full AST graph.
     */
    public CodeGraph build() throws IOException {
        LOG.info("Building AST graph for: " + projectRoot);

        Files.walkFileTree(Paths.get(projectRoot), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.toString().endsWith(".java")) {
                    try {
                        processFile(file.toAbsolutePath().toString());
                    } catch (IOException e) {
                        LOG.warning("Failed to parse: " + file + " — " + e.getMessage());
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });

        LOG.info("AST graph built: " + graph);
        return graph;
    }

    // ── File processing ───────────────────────────────────────────

    private void processFile(String filePath) throws IOException {
        ParseResult<CompilationUnit> result = parser.parse(Paths.get(filePath));

        if (!result.isSuccessful() || result.getResult().isEmpty()) {
            LOG.warning("Parse failed: " + filePath);
            return;
        }

        CompilationUnit cu = result.getResult().get();
        String packageName = cu.getPackageDeclaration()
                               .map(pd -> pd.getNameAsString())
                               .orElse("");

        // Package node
        if (!packageName.isEmpty()) {
            GraphNode pkgNode = new GraphNode(
                    "pkg:" + packageName,
                    GraphNode.NodeType.PACKAGE,
                    packageName, packageName, filePath, 0, 0);
            graph.addNode(pkgNode);
        }

        // Imports
        for (ImportDeclaration imp : cu.getImports()) {
            String importName = imp.getNameAsString();
            GraphNode importNode = new GraphNode(
                    "import:" + filePath + ":" + importName,
                    GraphNode.NodeType.IMPORT,
                    importName, importName, filePath,
                    imp.getBegin().map(p -> p.line).orElse(0),
                    imp.getEnd().map(p -> p.line).orElse(0));
            importNode.addProperty("isStatic", imp.isStatic());
            importNode.addProperty("isAsterisk", imp.isAsterisk());
            graph.addNode(importNode);
        }

        // Top-level type declarations
        cu.findAll(ClassOrInterfaceDeclaration.class).forEach(decl ->
                processClassDeclaration(decl, filePath, packageName));

        cu.findAll(EnumDeclaration.class).forEach(decl ->
                processEnumDeclaration(decl, filePath, packageName));
    }

    // ── Class/Interface processing ────────────────────────────────

    private void processClassDeclaration(ClassOrInterfaceDeclaration decl,
                                          String filePath, String packageName) {
        String simpleName = decl.getNameAsString();
        String qualifiedName = packageName.isEmpty()
                ? simpleName : packageName + "." + simpleName;
        String classId = "class:" + qualifiedName;

        GraphNode.NodeType nodeType = decl.isInterface()
                ? GraphNode.NodeType.INTERFACE : GraphNode.NodeType.CLASS;

        GraphNode classNode = new GraphNode(classId, nodeType, simpleName,
                qualifiedName, filePath,
                decl.getBegin().map(p -> p.line).orElse(0),
                decl.getEnd().map(p -> p.line).orElse(0));

        classNode.addProperty("isAbstract", decl.isAbstract());
        classNode.addProperty("modifiers", decl.getModifiers().toString());
        classNode.addProperty("annotations", extractAnnotations(decl.getAnnotations()));

        // Extended / implemented types
        decl.getExtendedTypes().forEach(ext ->
                classNode.addProperty("extends", ext.getNameAsString()));
        decl.getImplementedTypes().forEach(impl ->
                graph.addEdge(new GraphEdge(classId,
                        "class:" + impl.getNameAsString(),
                        GraphEdge.EdgeType.IMPLEMENTS)));

        graph.addNode(classNode);

        // Fields
        decl.getFields().forEach(field -> processField(field, classId, qualifiedName, filePath));

        // Methods
        decl.getMethods().forEach(method -> processMethod(method, classId, qualifiedName, filePath));

        // Constructors
        decl.getConstructors().forEach(ctor -> processConstructor(ctor, classId, qualifiedName, filePath));

        // Inner classes (recursive)
        decl.findAll(ClassOrInterfaceDeclaration.class).stream()
            .filter(inner -> inner != decl)
            .forEach(inner -> processClassDeclaration(inner, filePath, qualifiedName));
    }

    private void processEnumDeclaration(EnumDeclaration decl,
                                         String filePath, String packageName) {
        String simpleName = decl.getNameAsString();
        String qualifiedName = packageName.isEmpty()
                ? simpleName : packageName + "." + simpleName;
        String enumId = "enum:" + qualifiedName;

        GraphNode enumNode = new GraphNode(enumId, GraphNode.NodeType.ENUM,
                simpleName, qualifiedName, filePath,
                decl.getBegin().map(p -> p.line).orElse(0),
                decl.getEnd().map(p -> p.line).orElse(0));

        List<String> entries = new ArrayList<>();
        decl.getEntries().forEach(e -> entries.add(e.getNameAsString()));
        enumNode.addProperty("entries", entries);

        graph.addNode(enumNode);
        decl.getMethods().forEach(m -> processMethod(m, enumId, qualifiedName, filePath));
    }

    // ── Method / Field processing ─────────────────────────────────

    private void processMethod(MethodDeclaration method,
                                String parentId, String parentQName,
                                String filePath) {
        String signature = buildSignature(method.getNameAsString(),
                method.getParameters().stream()
                      .map(p -> p.getTypeAsString())
                      .toList());
        String methodId = "method:" + parentQName + "#" + signature;

        GraphNode methodNode = new GraphNode(methodId, GraphNode.NodeType.METHOD,
                method.getNameAsString(),
                parentQName + "." + method.getNameAsString(),
                filePath,
                method.getBegin().map(p -> p.line).orElse(0),
                method.getEnd().map(p -> p.line).orElse(0));

        methodNode.addProperty("returnType",  method.getTypeAsString());
        methodNode.addProperty("modifiers",   method.getModifiers().toString());
        methodNode.addProperty("annotations", extractAnnotations(method.getAnnotations()));
        methodNode.addProperty("isStatic",    method.isStatic());
        methodNode.addProperty("signature",   signature);

        List<String> params = new ArrayList<>();
        method.getParameters().forEach(p -> {
            params.add(p.getTypeAsString() + " " + p.getNameAsString());
            GraphNode paramNode = new GraphNode(
                    "param:" + methodId + ":" + p.getNameAsString(),
                    GraphNode.NodeType.PARAMETER,
                    p.getNameAsString(),
                    parentQName + "." + method.getNameAsString() + "." + p.getNameAsString(),
                    filePath,
                    p.getBegin().map(pos -> pos.line).orElse(0),
                    p.getEnd().map(pos -> pos.line).orElse(0));
            paramNode.addProperty("type", p.getTypeAsString());
            graph.addNode(paramNode);
            graph.addEdge(new GraphEdge(methodId, paramNode.getId(),
                    GraphEdge.EdgeType.HAS_PARAMETER));
        });
        methodNode.addProperty("parameters", params);

        graph.addNode(methodNode);
        graph.addEdge(new GraphEdge(parentId, methodId, GraphEdge.EdgeType.HAS_METHOD));
    }

    private void processConstructor(ConstructorDeclaration ctor,
                                     String parentId, String parentQName,
                                     String filePath) {
        String signature = buildSignature(ctor.getNameAsString(),
                ctor.getParameters().stream()
                    .map(p -> p.getTypeAsString())
                    .toList());
        String ctorId = "ctor:" + parentQName + "#" + signature;

        GraphNode ctorNode = new GraphNode(ctorId, GraphNode.NodeType.CONSTRUCTOR,
                ctor.getNameAsString(), parentQName + ".<init>", filePath,
                ctor.getBegin().map(p -> p.line).orElse(0),
                ctor.getEnd().map(p -> p.line).orElse(0));

        ctorNode.addProperty("modifiers", ctor.getModifiers().toString());
        ctorNode.addProperty("annotations", extractAnnotations(ctor.getAnnotations()));

        graph.addNode(ctorNode);
        graph.addEdge(new GraphEdge(parentId, ctorId, GraphEdge.EdgeType.HAS_METHOD));
    }

    private void processField(FieldDeclaration field,
                               String parentId, String parentQName,
                               String filePath) {
        field.getVariables().forEach(var -> {
            String fieldId = "field:" + parentQName + "#" + var.getNameAsString();

            GraphNode fieldNode = new GraphNode(fieldId, GraphNode.NodeType.FIELD,
                    var.getNameAsString(),
                    parentQName + "." + var.getNameAsString(),
                    filePath,
                    field.getBegin().map(p -> p.line).orElse(0),
                    field.getEnd().map(p -> p.line).orElse(0));

            fieldNode.addProperty("type",        field.getElementType().asString());
            fieldNode.addProperty("modifiers",   field.getModifiers().toString());
            fieldNode.addProperty("annotations", extractAnnotations(field.getAnnotations()));
            fieldNode.addProperty("isStatic",    field.isStatic());
            fieldNode.addProperty("isFinal",     field.isFinal());

            graph.addNode(fieldNode);
            graph.addEdge(new GraphEdge(parentId, fieldId, GraphEdge.EdgeType.HAS_FIELD));
        });
    }

    // ── Helpers ───────────────────────────────────────────────────

    private String buildSignature(String name, List<String> paramTypes) {
        return name + "(" + String.join(",", paramTypes) + ")";
    }

    private List<String> extractAnnotations(
            com.github.javaparser.ast.NodeList<AnnotationExpr> annotations) {
        List<String> result = new ArrayList<>();
        annotations.forEach(a -> result.add(a.getNameAsString()));
        return result;
    }
}
