package com.modernizer.graph.model;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Generic directed graph that backs all four graph types
 * (AST, Call Graph, Data Flow, Knowledge Graph).
 *
 * Adjacency list representation — fast for the traversal patterns
 * needed when building AI context bundles.
 */
public class CodeGraph {

    public enum GraphType { AST, CALL_GRAPH, DATA_FLOW, KNOWLEDGE_GRAPH, TEST_GRAPH }

    private final GraphType graphType;
    private final String projectRoot;

    // Node storage
    private final Map<String, GraphNode> nodes = new LinkedHashMap<>();

    // Adjacency: sourceId → list of outgoing edges
    private final Map<String, List<GraphEdge>> outEdges = new HashMap<>();

    // Reverse adjacency: targetId → list of incoming edges
    private final Map<String, List<GraphEdge>> inEdges = new HashMap<>();

    // Index: filePath → node IDs in that file (fast per-file lookup)
    private final Map<String, Set<String>> fileIndex = new HashMap<>();

    // Index: EdgeType → edges of that type (fast filtered queries)
    private final Map<GraphEdge.EdgeType, List<GraphEdge>> typeIndex = new HashMap<>();

    public CodeGraph(GraphType graphType, String projectRoot) {
        this.graphType = graphType;
        this.projectRoot = projectRoot;
    }

    // ── Mutation ─────────────────────────────────────────────────

    public void addNode(GraphNode node) {
        nodes.put(node.getId(), node);
        outEdges.putIfAbsent(node.getId(), new ArrayList<>());
        inEdges.putIfAbsent(node.getId(), new ArrayList<>());
        fileIndex.computeIfAbsent(node.getFilePath(), k -> new LinkedHashSet<>())
                 .add(node.getId());
    }

    public void addEdge(GraphEdge edge) {
        // Ensure adjacency lists exist even if nodes were added by ID only
        outEdges.computeIfAbsent(edge.getSourceId(), k -> new ArrayList<>()).add(edge);
        inEdges.computeIfAbsent(edge.getTargetId(),  k -> new ArrayList<>()).add(edge);
        typeIndex.computeIfAbsent(edge.getType(), k -> new ArrayList<>()).add(edge);
    }

    // ── Query ─────────────────────────────────────────────────────

    public Optional<GraphNode> getNode(String id) {
        return Optional.ofNullable(nodes.get(id));
    }

    public List<GraphNode> getNodesInFile(String filePath) {
        return fileIndex.getOrDefault(filePath, Collections.emptySet())
                        .stream()
                        .map(nodes::get)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList());
    }

    public List<GraphNode> getNodesByType(GraphNode.NodeType type) {
        return nodes.values().stream()
                    .filter(n -> n.getType() == type)
                    .collect(Collectors.toList());
    }

    /** Direct successors of a node (nodes this node points TO). */
    public List<GraphNode> getSuccessors(String nodeId) {
        return outEdges.getOrDefault(nodeId, Collections.emptyList())
                       .stream()
                       .map(e -> nodes.get(e.getTargetId()))
                       .filter(Objects::nonNull)
                       .collect(Collectors.toList());
    }

    /** Direct predecessors of a node (nodes pointing TO this node). */
    public List<GraphNode> getPredecessors(String nodeId) {
        return inEdges.getOrDefault(nodeId, Collections.emptyList())
                      .stream()
                      .map(e -> nodes.get(e.getSourceId()))
                      .filter(Objects::nonNull)
                      .collect(Collectors.toList());
    }

    public List<GraphEdge> getOutEdges(String nodeId) {
        return Collections.unmodifiableList(
                outEdges.getOrDefault(nodeId, Collections.emptyList()));
    }

    public List<GraphEdge> getInEdges(String nodeId) {
        return Collections.unmodifiableList(
                inEdges.getOrDefault(nodeId, Collections.emptyList()));
    }

    public List<GraphEdge> getEdgesByType(GraphEdge.EdgeType type) {
        return Collections.unmodifiableList(
                typeIndex.getOrDefault(type, Collections.emptyList()));
    }

    /** BFS neighbourhood up to `depth` hops from a starting node. */
    public Set<GraphNode> getNeighbourhood(String startId, int depth) {
        Set<GraphNode> visited = new LinkedHashSet<>();
        Queue<String> queue = new ArrayDeque<>();
        Map<String, Integer> depthMap = new HashMap<>();

        queue.add(startId);
        depthMap.put(startId, 0);

        while (!queue.isEmpty()) {
            String current = queue.poll();
            int currentDepth = depthMap.get(current);
            GraphNode node = nodes.get(current);
            if (node != null) visited.add(node);

            if (currentDepth < depth) {
                for (GraphEdge edge : outEdges.getOrDefault(current, Collections.emptyList())) {
                    if (!depthMap.containsKey(edge.getTargetId())) {
                        depthMap.put(edge.getTargetId(), currentDepth + 1);
                        queue.add(edge.getTargetId());
                    }
                }
            }
        }
        return visited;
    }

    // ── Stats ─────────────────────────────────────────────────────

    public int nodeCount() { return nodes.size(); }
    public int edgeCount() {
        return outEdges.values().stream().mapToInt(List::size).sum();
    }

    public GraphType getGraphType() { return graphType; }
    public String getProjectRoot()  { return projectRoot; }
    public Collection<GraphNode> getAllNodes() { return Collections.unmodifiableCollection(nodes.values()); }

    @Override
    public String toString() {
        return String.format("CodeGraph[%s] nodes=%d edges=%d project=%s",
                graphType, nodeCount(), edgeCount(), projectRoot);
    }
}
