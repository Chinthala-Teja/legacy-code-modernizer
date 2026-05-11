package com.modernizer.graph.rag;

import com.modernizer.graph.model.*;
import com.modernizer.graph.store.GraphStore;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The RAG (Retrieval-Augmented Generation) layer.
 *
 * Given a target method or file, it queries all four graphs and assembles
 * a structured context bundle that gets sent to the LLM alongside the
 * source code to be transformed.
 *
 * What is retrieved per transformation request:
 *   1. The target method's AST structure (parameters, return type, annotations)
 *   2. Call graph neighbourhood (what calls it, what it calls, depth 2)
 *   3. Data flow summary (what variables flow in/out)
 *   4. Deprecated API usages in the method + their replacements
 *   5. Class hierarchy context (extends, implements)
 *   6. Test coverage (which test methods cover this code)
 *   7. Pre-transformation test snapshot for guardrail comparison
 */
public class RAGContextBuilder {

    // How many hops to include in the call graph neighbourhood
    private static final int CALL_GRAPH_DEPTH = 2;

    private final Map<CodeGraph.GraphType, CodeGraph> graphs;

    public RAGContextBuilder(Map<CodeGraph.GraphType, CodeGraph> graphs) {
        this.graphs = graphs;
    }

    /**
     * Build a complete context bundle for a given method node ID.
     * This is the main entry point called by the transformation pipeline.
     *
     * @param targetNodeId  The AST node ID of the method to transform
     *                      e.g. "method:com.example.OrderService#processOrder(Order)"
     * @param sourceCode    The raw source code of the method
     * @return              A ContextBundle ready to be serialised into the LLM prompt
     */
    public ContextBundle buildForMethod(String targetNodeId, String sourceCode) {
        ContextBundle bundle = new ContextBundle(targetNodeId, sourceCode);

        // 1. AST context
        bundle.setAstContext(buildASTContext(targetNodeId));

        // 2. Call graph context
        bundle.setCallGraphContext(buildCallGraphContext(targetNodeId));

        // 3. Deprecated API findings
        bundle.setDeprecations(buildDeprecationContext(targetNodeId));

        // 4. Class hierarchy
        bundle.setHierarchyContext(buildHierarchyContext(targetNodeId));

        // 5. Test coverage
        bundle.setTestContext(buildTestContext(targetNodeId));

        return bundle;
    }

    /**
     * Build context bundles for all methods in a file.
     * Used when transforming an entire file at once.
     */
    public List<ContextBundle> buildForFile(String filePath) {
        List<ContextBundle> bundles = new ArrayList<>();

        CodeGraph ast = graphs.get(CodeGraph.GraphType.AST);
        if (ast == null) return bundles;

        ast.getNodesInFile(filePath).stream()
           .filter(n -> n.getType() == GraphNode.NodeType.METHOD
                     || n.getType() == GraphNode.NodeType.CONSTRUCTOR)
           .forEach(node -> bundles.add(buildForMethod(node.getId(), "")));

        return bundles;
    }

    // ── Context builders ──────────────────────────────────────────

    private ASTContext buildASTContext(String methodId) {
        ASTContext ctx = new ASTContext();
        CodeGraph ast = graphs.get(CodeGraph.GraphType.AST);
        if (ast == null) return ctx;

        ast.getNode(methodId).ifPresent(methodNode -> {
            ctx.methodId       = methodId;
            ctx.methodName     = methodNode.getName();
            ctx.qualifiedName  = methodNode.getQualifiedName();
            ctx.filePath       = methodNode.getFilePath();
            ctx.startLine      = methodNode.getStartLine();
            ctx.endLine        = methodNode.getEndLine();
            ctx.returnType     = prop(methodNode, "returnType");
            ctx.modifiers      = prop(methodNode, "modifiers");
            ctx.annotations    = propList(methodNode, "annotations");
            ctx.parameters     = propList(methodNode, "parameters");
            ctx.isStatic       = Boolean.parseBoolean(prop(methodNode, "isStatic"));

            // Parent class info
            ast.getPredecessors(methodId).stream()
               .filter(n -> n.getType() == GraphNode.NodeType.CLASS
                         || n.getType() == GraphNode.NodeType.INTERFACE)
               .findFirst()
               .ifPresent(parent -> {
                   ctx.parentClass = parent.getQualifiedName();
                   ctx.parentAnnotations = propList(parent, "annotations");
               });
        });

        return ctx;
    }

    private CallGraphContext buildCallGraphContext(String methodId) {
        CallGraphContext ctx = new CallGraphContext();
        CodeGraph cg = graphs.get(CodeGraph.GraphType.CALL_GRAPH);
        if (cg == null) return ctx;

        // What this method calls (outgoing)
        ctx.calls = cg.getOutEdges(methodId).stream()
                .filter(e -> e.getType() == GraphEdge.EdgeType.CALLS)
                .map(e -> {
                    CallInfo ci = new CallInfo();
                    ci.targetId = e.getTargetId();
                    cg.getNode(e.getTargetId()).ifPresent(n -> {
                        ci.targetName = n.getName();
                        ci.line = (Integer) n.getProperty("line");
                    });
                    return ci;
                })
                .collect(Collectors.toList());

        // What calls this method (incoming, depth 1 only)
        ctx.calledBy = cg.getInEdges(methodId).stream()
                .filter(e -> e.getType() == GraphEdge.EdgeType.CALLS)
                .map(e -> {
                    CallInfo ci = new CallInfo();
                    ci.targetId = e.getSourceId();
                    cg.getNode(e.getSourceId()).ifPresent(n -> ci.targetName = n.getName());
                    return ci;
                })
                .collect(Collectors.toList());

        // Objects constructed inside this method
        ctx.constructs = cg.getOutEdges(methodId).stream()
                .filter(e -> e.getType() == GraphEdge.EdgeType.CONSTRUCTS)
                .map(e -> {
                    CallInfo ci = new CallInfo();
                    ci.targetId = e.getTargetId();
                    cg.getNode(e.getTargetId())
                      .ifPresent(n -> ci.targetName = (String) n.getProperty("constructedType"));
                    return ci;
                })
                .collect(Collectors.toList());

        // Neighbourhood up to depth 2 — IDs of affected nodes
        Set<GraphNode> neighbourhood = cg.getNeighbourhood(methodId, CALL_GRAPH_DEPTH);
        ctx.neighbourhoodSize = neighbourhood.size();
        ctx.neighbourhoodIds  = neighbourhood.stream()
                .map(GraphNode::getId)
                .collect(Collectors.toList());

        return ctx;
    }

    private List<DeprecationFinding> buildDeprecationContext(String methodId) {
        List<DeprecationFinding> findings = new ArrayList<>();
        CodeGraph kg = graphs.get(CodeGraph.GraphType.KNOWLEDGE_GRAPH);
        if (kg == null) return findings;

        // Find all usage nodes in this method
        kg.getOutEdges(methodId).stream()
          .filter(e -> e.getType() == GraphEdge.EdgeType.USES_API)
          .forEach(usageEdge -> {
              String usageId = usageEdge.getTargetId();
              kg.getNode(usageId).ifPresent(usageNode -> {
                  if (Boolean.TRUE.equals(usageNode.getProperty("deprecated"))) {
                      DeprecationFinding f = new DeprecationFinding();
                      f.usageId     = usageId;
                      f.pattern     = prop(usageNode, "pattern");
                      f.replacement = prop(usageNode, "replacement");
                      f.category    = prop(usageNode, "category");
                      f.since       = prop(usageNode, "since");
                      f.line        = (Integer) usageNode.getProperty("line");
                      findings.add(f);
                  }
              });
          });

        return findings;
    }

    private HierarchyContext buildHierarchyContext(String methodId) {
        HierarchyContext ctx = new HierarchyContext();
        CodeGraph kg = graphs.get(CodeGraph.GraphType.KNOWLEDGE_GRAPH);
        CodeGraph ast = graphs.get(CodeGraph.GraphType.AST);
        if (kg == null || ast == null) return ctx;

        // Find parent class from AST
        ast.getPredecessors(methodId).stream()
           .filter(n -> n.getType() == GraphNode.NodeType.CLASS)
           .findFirst()
           .ifPresent(parent -> {
               String classId = parent.getId();

               // Extends
               kg.getOutEdges(classId).stream()
                 .filter(e -> e.getType() == GraphEdge.EdgeType.EXTENDS)
                 .forEach(e -> {
                     ctx.extendsClasses.add(e.getTargetId()
                             .replace("class:", ""));
                 });

               // Implements
               kg.getOutEdges(classId).stream()
                 .filter(e -> e.getType() == GraphEdge.EdgeType.IMPLEMENTS)
                 .forEach(e -> ctx.implementsInterfaces.add(
                         e.getTargetId().replace("class:", "")));

               // Dependencies
               kg.getOutEdges(classId).stream()
                 .filter(e -> e.getType() == GraphEdge.EdgeType.DEPENDS_ON)
                 .limit(20)  // cap to avoid flooding the prompt
                 .forEach(e -> ctx.dependencies.add(
                         e.getTargetId().replace("class:", "")));
           });

        return ctx;
    }

    private TestContext buildTestContext(String methodId) {
        TestContext ctx = new TestContext();
        CodeGraph tg = graphs.get(CodeGraph.GraphType.TEST_GRAPH);
        if (tg == null) return ctx;

        // Find test methods that call this method
        tg.getEdgesByType(GraphEdge.EdgeType.TESTS).stream()
          .filter(e -> e.getTargetId().equals(methodId))
          .forEach(e -> tg.getNode(e.getSourceId()).ifPresent(testMethod -> {
              TestMethodInfo info = new TestMethodInfo();
              info.testMethodId    = testMethod.getId();
              info.testMethodName  = testMethod.getName();
              info.isDisabled      = Boolean.parseBoolean(prop(testMethod, "isDisabled"));
              info.totalAssertions = intProp(testMethod, "totalAssertions");
              info.annotations     = propList(testMethod, "annotations");
              ctx.coveringTests.add(info);
          }));

        return ctx;
    }

    // ── Prompt serialization ──────────────────────────────────────

    /**
     * Convert a context bundle to the structured text block
     * that gets injected into the LLM system prompt.
     *
     * Format is XML-tagged so the LLM can reliably parse each section.
     */
    public String toPromptString(ContextBundle bundle) {
        StringBuilder sb = new StringBuilder();
        sb.append("<code_context>\n\n");

        // ── AST section ──────────────────────────────────────────
        ASTContext ast = bundle.getAstContext();
        sb.append("<method_signature>\n");
        sb.append("  id:             ").append(ast.methodId).append("\n");
        sb.append("  qualified_name: ").append(ast.qualifiedName).append("\n");
        sb.append("  file:           ").append(ast.filePath).append("\n");
        sb.append("  lines:          ").append(ast.startLine)
          .append("-").append(ast.endLine).append("\n");
        sb.append("  return_type:    ").append(ast.returnType).append("\n");
        sb.append("  parameters:     ").append(String.join(", ", ast.parameters)).append("\n");
        sb.append("  annotations:    ").append(String.join(", ", ast.annotations)).append("\n");
        sb.append("  parent_class:   ").append(ast.parentClass).append("\n");
        sb.append("</method_signature>\n\n");

        // ── Call graph section ───────────────────────────────────
        CallGraphContext cg = bundle.getCallGraphContext();
        sb.append("<call_graph>\n");
        sb.append("  <calls_out count=\"").append(cg.calls.size()).append("\">\n");
        cg.calls.forEach(c -> sb.append("    - ").append(c.targetName)
                .append(" [").append(c.targetId).append("]\n"));
        sb.append("  </calls_out>\n");
        sb.append("  <called_by count=\"").append(cg.calledBy.size()).append("\">\n");
        cg.calledBy.forEach(c -> sb.append("    - ").append(c.targetName)
                .append(" [").append(c.targetId).append("]\n"));
        sb.append("  </called_by>\n");
        sb.append("  <constructs count=\"").append(cg.constructs.size()).append("\">\n");
        cg.constructs.forEach(c -> sb.append("    - ").append(c.targetName).append("\n"));
        sb.append("  </constructs>\n");
        sb.append("  neighbourhood_size: ").append(cg.neighbourhoodSize).append("\n");
        sb.append("</call_graph>\n\n");

        // ── Deprecation findings ─────────────────────────────────
        sb.append("<deprecated_apis count=\"").append(bundle.getDeprecations().size())
          .append("\">\n");
        bundle.getDeprecations().forEach(d -> {
            sb.append("  <finding>\n");
            sb.append("    pattern:     ").append(d.pattern).append("\n");
            sb.append("    replacement: ").append(d.replacement).append("\n");
            sb.append("    category:    ").append(d.category).append("\n");
            sb.append("    since:       ").append(d.since).append("\n");
            if (d.line != null) sb.append("    line:        ").append(d.line).append("\n");
            sb.append("  </finding>\n");
        });
        sb.append("</deprecated_apis>\n\n");

        // ── Hierarchy context ────────────────────────────────────
        HierarchyContext hier = bundle.getHierarchyContext();
        sb.append("<class_hierarchy>\n");
        if (!hier.extendsClasses.isEmpty())
            sb.append("  extends:    ").append(String.join(", ", hier.extendsClasses)).append("\n");
        if (!hier.implementsInterfaces.isEmpty())
            sb.append("  implements: ").append(String.join(", ", hier.implementsInterfaces)).append("\n");
        if (!hier.dependencies.isEmpty())
            sb.append("  key_dependencies: ").append(String.join(", ", hier.dependencies)).append("\n");
        sb.append("</class_hierarchy>\n\n");

        // ── Test coverage ────────────────────────────────────────
        TestContext tc = bundle.getTestContext();
        sb.append("<test_coverage covering_test_count=\"")
          .append(tc.coveringTests.size()).append("\">\n");
        tc.coveringTests.forEach(t -> {
            sb.append("  <test>\n");
            sb.append("    name:       ").append(t.testMethodName).append("\n");
            sb.append("    assertions: ").append(t.totalAssertions).append("\n");
            sb.append("    disabled:   ").append(t.isDisabled).append("\n");
            sb.append("  </test>\n");
        });
        sb.append("</test_coverage>\n\n");

        sb.append("</code_context>\n");
        return sb.toString();
    }

    // ── Helper methods ────────────────────────────────────────────

    private String prop(GraphNode node, String key) {
        Object val = node.getProperty(key);
        return val != null ? val.toString() : "";
    }

    @SuppressWarnings("unchecked")
    private List<String> propList(GraphNode node, String key) {
        Object val = node.getProperty(key);
        if (val instanceof List) return (List<String>) val;
        return Collections.emptyList();
    }

    private int intProp(GraphNode node, String key) {
        Object val = node.getProperty(key);
        if (val instanceof Integer i) return i;
        if (val instanceof String s)  { try { return Integer.parseInt(s); } catch (Exception ignored) {} }
        return 0;
    }

    // ── Data classes ──────────────────────────────────────────────

    public static class ContextBundle {
        private final String targetNodeId;
        private final String sourceCode;
        private ASTContext astContext = new ASTContext();
        private CallGraphContext callGraphContext = new CallGraphContext();
        private List<DeprecationFinding> deprecations = new ArrayList<>();
        private HierarchyContext hierarchyContext = new HierarchyContext();
        private TestContext testContext = new TestContext();

        public ContextBundle(String targetNodeId, String sourceCode) {
            this.targetNodeId = targetNodeId;
            this.sourceCode   = sourceCode;
        }

        public String getTargetNodeId()  { return targetNodeId; }
        public String getSourceCode()    { return sourceCode; }
        public ASTContext getAstContext()                   { return astContext; }
        public CallGraphContext getCallGraphContext()        { return callGraphContext; }
        public List<DeprecationFinding> getDeprecations()  { return deprecations; }
        public HierarchyContext getHierarchyContext()       { return hierarchyContext; }
        public TestContext getTestContext()                  { return testContext; }

        public void setAstContext(ASTContext c)             { this.astContext = c; }
        public void setCallGraphContext(CallGraphContext c) { this.callGraphContext = c; }
        public void setDeprecations(List<DeprecationFinding> d) { this.deprecations = d; }
        public void setHierarchyContext(HierarchyContext c) { this.hierarchyContext = c; }
        public void setTestContext(TestContext c)            { this.testContext = c; }
    }

    public static class ASTContext {
        public String methodId, methodName, qualifiedName, filePath;
        public String returnType, modifiers;
        public String parentClass;
        public int startLine, endLine;
        public boolean isStatic;
        public List<String> annotations = new ArrayList<>();
        public List<String> parameters  = new ArrayList<>();
        public List<String> parentAnnotations = new ArrayList<>();
    }

    public static class CallGraphContext {
        public List<CallInfo> calls      = new ArrayList<>();
        public List<CallInfo> calledBy   = new ArrayList<>();
        public List<CallInfo> constructs = new ArrayList<>();
        public int neighbourhoodSize;
        public List<String> neighbourhoodIds = new ArrayList<>();
    }

    public static class CallInfo {
        public String targetId;
        public String targetName;
        public Integer line;
    }

    public static class DeprecationFinding {
        public String usageId, pattern, replacement, category, since;
        public Integer line;
    }

    public static class HierarchyContext {
        public List<String> extendsClasses      = new ArrayList<>();
        public List<String> implementsInterfaces = new ArrayList<>();
        public List<String> dependencies         = new ArrayList<>();
    }

    public static class TestContext {
        public List<TestMethodInfo> coveringTests = new ArrayList<>();
    }

    public static class TestMethodInfo {
        public String testMethodId, testMethodName;
        public boolean isDisabled;
        public int totalAssertions;
        public List<String> annotations = new ArrayList<>();
    }
}
