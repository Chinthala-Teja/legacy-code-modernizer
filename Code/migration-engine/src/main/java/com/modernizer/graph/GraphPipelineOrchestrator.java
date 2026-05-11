package com.modernizer.graph;

import com.modernizer.graph.builder.*;
import com.modernizer.graph.model.*;
import com.modernizer.graph.rag.RAGContextBuilder;
import com.modernizer.graph.store.GraphStore;

import java.io.IOException;
import java.util.*;
import java.util.logging.Logger;

/**
 * Main orchestrator for the graph pipeline.
 *
 * Usage — build graphs from scratch:
 *   GraphPipelineOrchestrator pipeline = new GraphPipelineOrchestrator(
 *       "/path/to/java/project",
 *       "/path/to/graph/store"
 *   );
 *   pipeline.buildAndStore();
 *
 * Usage — load and get a context bundle:
 *   pipeline.loadFromStore();
 *   String context = pipeline.getContextForMethod(
 *       "method:com.example.OrderService#processOrder(Order)",
 *       sourceCodeString
 *   );
 *   // Send context + source to LLM
 *
 * The pipeline automatically uses cached graphs if source files
 * haven't changed since the last build.
 */
public class GraphPipelineOrchestrator {

    private static final Logger LOG = Logger.getLogger(
            GraphPipelineOrchestrator.class.getName());

    private final String projectRoot;
    private final GraphStore store;

    private Map<CodeGraph.GraphType, CodeGraph> graphs = new LinkedHashMap<>();
    private RAGContextBuilder ragBuilder;

    public GraphPipelineOrchestrator(String projectRoot,
                                      String storeRoot) throws IOException {
        this.projectRoot = projectRoot;
        this.store = new GraphStore(storeRoot);
    }

    // ── Build ─────────────────────────────────────────────────────

    /**
     * Build all graphs from source and persist them.
     * This is the expensive operation — run once, then use loadFromStore().
     */
    public void buildAndStore() throws IOException {
        LOG.info("=== Starting full graph build for: " + projectRoot + " ===");
        long start = System.currentTimeMillis();

        // Stage 1: AST graph (foundation — others depend on it)
        LOG.info("Building AST graph...");
        CodeGraph astGraph = new ASTGraphBuilder(projectRoot).build();
        graphs.put(CodeGraph.GraphType.AST, astGraph);

        // Stage 2: Call graph (depends on AST for node IDs)
        LOG.info("Building call graph...");
        CodeGraph callGraph = new CallGraphBuilder(projectRoot, astGraph).build();
        graphs.put(CodeGraph.GraphType.CALL_GRAPH, callGraph);

        // Stage 3: Data flow graph (depends on AST)
        LOG.info("Building data flow graph...");
        CodeGraph dfgGraph = new DataFlowGraphBuilder(projectRoot, astGraph).build();
        graphs.put(CodeGraph.GraphType.DATA_FLOW, dfgGraph);

        // Stage 4: Knowledge graph (depends on AST for node IDs)
        LOG.info("Building knowledge graph...");
        CodeGraph kgGraph = new KnowledgeGraphBuilder(projectRoot, astGraph).build();
        graphs.put(CodeGraph.GraphType.KNOWLEDGE_GRAPH, kgGraph);

        // Stage 5: Test graph (independent)
        LOG.info("Building test graph...");
        CodeGraph testGraph = new TestGraphBuilder(projectRoot).build();
        graphs.put(CodeGraph.GraphType.TEST_GRAPH, testGraph);

        // Persist all
        store.saveAll(graphs);

        long elapsed = System.currentTimeMillis() - start;
        printSummary(elapsed);

        // Initialise RAG layer
        ragBuilder = new RAGContextBuilder(graphs);
        LOG.info("=== Graph build complete in " + elapsed + "ms ===");
    }

    /**
     * Smart build: only rebuilds graphs where source has changed.
     * Falls back to full build if no cache exists.
     */
    public void smartBuildAndStore() throws IOException {
        boolean anyRebuilt = false;

        for (CodeGraph.GraphType type : CodeGraph.GraphType.values()) {
            if (store.isCacheValid(type, projectRoot)) {
                LOG.info("Cache valid for " + type + " — loading from store");
                graphs.put(type, store.load(type));
            } else {
                LOG.info("Cache stale for " + type + " — rebuilding");
                anyRebuilt = true;
            }
        }

        if (anyRebuilt) {
            // If anything needs rebuild, do full build
            // (graphs are interdependent; partial rebuild is complex)
            buildAndStore();
        } else {
            ragBuilder = new RAGContextBuilder(graphs);
            LOG.info("All graphs loaded from cache.");
        }
    }

    // ── Load ──────────────────────────────────────────────────────

    /**
     * Load all graphs from the store (fast path — no parsing needed).
     */
    public void loadFromStore() throws IOException {
        LOG.info("Loading graphs from store: " + store.getStoreRoot());
        graphs = store.loadAll();
        ragBuilder = new RAGContextBuilder(graphs);
        LOG.info("Loaded " + graphs.size() + " graphs.");
    }

    // ── RAG query ─────────────────────────────────────────────────

    /**
     * Get a complete context string for a method, ready to inject into an LLM prompt.
     *
     * @param methodNodeId  e.g. "method:com.example.OrderService#processOrder(Order)"
     * @param sourceCode    The raw source code of the method
     * @return              Formatted XML context string
     */
    public String getContextForMethod(String methodNodeId, String sourceCode) {
        ensureLoaded();
        RAGContextBuilder.ContextBundle bundle =
                ragBuilder.buildForMethod(methodNodeId, sourceCode);
        return ragBuilder.toPromptString(bundle);
    }

    /**
     * Get context bundles for all methods in a file.
     */
    public List<RAGContextBuilder.ContextBundle> getContextBundlesForFile(String filePath) {
        ensureLoaded();
        return ragBuilder.buildForFile(filePath);
    }

    /**
     * Get the raw context bundle (before string serialization).
     * Useful when you want to inspect findings programmatically
     * (e.g. to count deprecated APIs before deciding whether to use AI or rules).
     */
    public RAGContextBuilder.ContextBundle getContextBundle(String methodNodeId,
                                                              String sourceCode) {
        ensureLoaded();
        return ragBuilder.buildForMethod(methodNodeId, sourceCode);
    }

    /**
     * Check if a method has any deprecated API usages.
     * Used by the triage classifier.
     */
    public boolean hasDeprecatedAPIs(String methodNodeId) {
        ensureLoaded();
        RAGContextBuilder.ContextBundle bundle =
                ragBuilder.buildForMethod(methodNodeId, "");
        return !bundle.getDeprecations().isEmpty();
    }

    /**
     * Get a list of all method node IDs in a file.
     * Used to iterate over all methods when processing a file.
     */
    public List<String> getMethodIdsForFile(String filePath) {
        ensureLoaded();
        CodeGraph ast = graphs.get(CodeGraph.GraphType.AST);
        if (ast == null) return Collections.emptyList();

        return ast.getNodesInFile(filePath).stream()
                .filter(n -> n.getType() == GraphNode.NodeType.METHOD
                          || n.getType() == GraphNode.NodeType.CONSTRUCTOR)
                .map(GraphNode::getId)
                .toList();
    }

    // ── Graph accessors ───────────────────────────────────────────

    public CodeGraph getGraph(CodeGraph.GraphType type) {
        return graphs.get(type);
    }

    public Map<CodeGraph.GraphType, CodeGraph> getAllGraphs() {
        return Collections.unmodifiableMap(graphs);
    }

    // ── Helpers ───────────────────────────────────────────────────

    private void ensureLoaded() {
        if (graphs.isEmpty()) {
            throw new IllegalStateException(
                    "No graphs loaded. Call buildAndStore() or loadFromStore() first.");
        }
        if (ragBuilder == null) {
            ragBuilder = new RAGContextBuilder(graphs);
        }
    }

    private void printSummary(long elapsed) {
        System.out.println("\n╔══════════════════════════════════════════╗");
        System.out.println("║         Graph Pipeline Summary           ║");
        System.out.println("╠══════════════════════════════════════════╣");
        graphs.forEach((type, graph) ->
                System.out.printf("║  %-18s  nodes: %5d  edges: %5d  ║%n",
                        type, graph.nodeCount(), graph.edgeCount()));
        System.out.println("╠══════════════════════════════════════════╣");
        System.out.printf("║  Build time: %dms%n", elapsed);
        System.out.println("╚══════════════════════════════════════════╝\n");
    }
}
