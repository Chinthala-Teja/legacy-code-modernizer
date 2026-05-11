package com.modernizer.graph.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.*;
import com.modernizer.graph.model.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;

/**
 * Persists and loads all code graphs to/from disk as JSON.
 *
 * Storage layout:
 *   {storeRoot}/
 *     ast_graph.json
 *     call_graph.json
 *     data_flow_graph.json
 *     knowledge_graph.json
 *     test_graph.json
 *     index.json          ← summary of all graphs + stats
 *
 * JSON structure per graph file:
 *   {
 *     "graphType": "AST",
 *     "projectRoot": "/path/to/project",
 *     "builtAt": "2024-01-01T00:00:00",
 *     "stats": { "nodeCount": 1234, "edgeCount": 5678 },
 *     "nodes": [ { "id", "type", "name", "qualifiedName",
 *                   "filePath", "startLine", "endLine", "properties" } ],
 *     "edges": [ { "sourceId", "targetId", "type", "label", "weight" } ]
 *   }
 */
public class GraphStore {

    private static final Logger LOG = Logger.getLogger(GraphStore.class.getName());

    private final Path storeRoot;
    private final ObjectMapper mapper;

    public GraphStore(String storeRootPath) throws IOException {
        this.storeRoot = Paths.get(storeRootPath);
        Files.createDirectories(this.storeRoot);
        this.mapper = new ObjectMapper()
                .enable(SerializationFeature.INDENT_OUTPUT);
    }

    // ── Persist ───────────────────────────────────────────────────

    /**
     * Save a single graph to disk.
     * Overwrites any existing file for this graph type.
     */
    public Path save(CodeGraph graph) throws IOException {
        String filename = fileNameFor(graph.getGraphType());
        Path outputPath = storeRoot.resolve(filename);

        ObjectNode root = mapper.createObjectNode();
        root.put("graphType",   graph.getGraphType().name());
        root.put("projectRoot", graph.getProjectRoot());
        root.put("builtAt",     java.time.Instant.now().toString());

        // Stats
        ObjectNode stats = root.putObject("stats");
        stats.put("nodeCount", graph.nodeCount());
        stats.put("edgeCount", graph.edgeCount());

        // Nodes array
        ArrayNode nodesArray = root.putArray("nodes");
        for (GraphNode node : graph.getAllNodes()) {
            ObjectNode n = nodesArray.addObject();
            n.put("id",            node.getId());
            n.put("type",          node.getType().name());
            n.put("name",          node.getName());
            n.put("qualifiedName", node.getQualifiedName());
            n.put("filePath",      node.getFilePath());
            n.put("startLine",     node.getStartLine());
            n.put("endLine",       node.getEndLine());

            // Properties map — serialize each value appropriately
            ObjectNode props = n.putObject("properties");
            node.getProperties().forEach((key, value) -> {
                if (value instanceof Boolean b)  props.put(key, b);
                else if (value instanceof Integer i) props.put(key, i);
                else if (value instanceof Long l)    props.put(key, l);
                else if (value instanceof Double d)  props.put(key, d);
                else if (value instanceof List<?> list) {
                    ArrayNode arr = props.putArray(key);
                    list.forEach(item -> arr.add(item != null ? item.toString() : ""));
                }
                else props.put(key, value != null ? value.toString() : "");
            });
        }

        // Edges array
        ArrayNode edgesArray = root.putArray("edges");
        for (GraphNode node : graph.getAllNodes()) {
            for (GraphEdge edge : graph.getOutEdges(node.getId())) {
                ObjectNode e = edgesArray.addObject();
                e.put("sourceId", edge.getSourceId());
                e.put("targetId", edge.getTargetId());
                e.put("type",     edge.getType().name());
                e.put("label",    edge.getLabel());
                e.put("weight",   edge.getWeight());
            }
        }

        mapper.writeValue(outputPath.toFile(), root);
        LOG.info("Saved " + graph.getGraphType() + " → " + outputPath
                + "  [" + graph.nodeCount() + " nodes, " + graph.edgeCount() + " edges]");
        return outputPath;
    }

    /**
     * Save all graphs and update the index file.
     */
    public void saveAll(Map<CodeGraph.GraphType, CodeGraph> graphs) throws IOException {
        Map<String, Object> index = new LinkedHashMap<>();
        index.put("savedAt", java.time.Instant.now().toString());

        List<Map<String, Object>> entries = new ArrayList<>();
        for (CodeGraph graph : graphs.values()) {
            Path p = save(graph);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("graphType",   graph.getGraphType().name());
            entry.put("file",        p.getFileName().toString());
            entry.put("nodeCount",   graph.nodeCount());
            entry.put("edgeCount",   graph.edgeCount());
            entries.add(entry);
        }
        index.put("graphs", entries);

        Path indexPath = storeRoot.resolve("index.json");
        mapper.writeValue(indexPath.toFile(), index);
        LOG.info("Index written → " + indexPath);
    }

    // ── Load ──────────────────────────────────────────────────────

    /**
     * Load a single graph from its JSON file.
     */
    public CodeGraph load(CodeGraph.GraphType graphType) throws IOException {
        Path inputPath = storeRoot.resolve(fileNameFor(graphType));

        if (!Files.exists(inputPath)) {
            throw new FileNotFoundException("Graph file not found: " + inputPath);
        }

        ObjectNode root = (ObjectNode) mapper.readTree(inputPath.toFile());

        String projectRoot = root.get("projectRoot").asText();
        CodeGraph graph = new CodeGraph(graphType, projectRoot);

        // Load nodes
        for (var nodeJson : root.get("nodes")) {
            GraphNode.NodeType nodeType = GraphNode.NodeType.valueOf(
                    nodeJson.get("type").asText());
            GraphNode node = new GraphNode(
                    nodeJson.get("id").asText(),
                    nodeType,
                    nodeJson.get("name").asText(),
                    nodeJson.get("qualifiedName").asText(),
                    nodeJson.get("filePath").asText(),
                    nodeJson.get("startLine").asInt(),
                    nodeJson.get("endLine").asInt());

            // Restore properties
            if (nodeJson.has("properties")) {
                nodeJson.get("properties").fields().forEachRemaining(entry -> {
                    var val = entry.getValue();
                    if (val.isBoolean())    node.addProperty(entry.getKey(), val.asBoolean());
                    else if (val.isInt())   node.addProperty(entry.getKey(), val.asInt());
                    else if (val.isLong())  node.addProperty(entry.getKey(), val.asLong());
                    else if (val.isDouble())node.addProperty(entry.getKey(), val.asDouble());
                    else if (val.isArray()) {
                        List<String> list = new ArrayList<>();
                        val.forEach(item -> list.add(item.asText()));
                        node.addProperty(entry.getKey(), list);
                    }
                    else node.addProperty(entry.getKey(), val.asText());
                });
            }
            graph.addNode(node);
        }

        // Load edges
        for (var edgeJson : root.get("edges")) {
            GraphEdge.EdgeType edgeType = GraphEdge.EdgeType.valueOf(
                    edgeJson.get("type").asText());
            graph.addEdge(new GraphEdge(
                    edgeJson.get("sourceId").asText(),
                    edgeJson.get("targetId").asText(),
                    edgeType,
                    edgeJson.get("label").asText(),
                    edgeJson.get("weight").asDouble()));
        }

        LOG.info("Loaded " + graphType + " ← " + inputPath
                + "  [" + graph.nodeCount() + " nodes, " + graph.edgeCount() + " edges]");
        return graph;
    }

    /**
     * Load all graphs that exist in the store.
     */
    public Map<CodeGraph.GraphType, CodeGraph> loadAll() throws IOException {
        Map<CodeGraph.GraphType, CodeGraph> graphs = new LinkedHashMap<>();
        for (CodeGraph.GraphType type : CodeGraph.GraphType.values()) {
            Path p = storeRoot.resolve(fileNameFor(type));
            if (Files.exists(p)) {
                graphs.put(type, load(type));
            }
        }
        return graphs;
    }

    /**
     * Check if a graph file exists and is newer than the source files.
     * Used to decide whether to rebuild or load from cache.
     */
    public boolean isCacheValid(CodeGraph.GraphType graphType, String sourceRoot)
            throws IOException {
        Path graphFile = storeRoot.resolve(fileNameFor(graphType));
        if (!Files.exists(graphFile)) return false;

        long graphModified = Files.getLastModifiedTime(graphFile).toMillis();

        // Walk source files and check if any are newer than the graph
        try (var stream = Files.walk(Paths.get(sourceRoot))) {
            return stream
                    .filter(p -> p.toString().endsWith(".java"))
                    .noneMatch(p -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis() > graphModified;
                        } catch (IOException e) {
                            return true; // conservative: treat as modified
                        }
                    });
        }
    }

    // ── Helpers ───────────────────────────────────────────────────

    private String fileNameFor(CodeGraph.GraphType type) {
        return type.name().toLowerCase() + "_graph.json";
    }

    public Path getStoreRoot() { return storeRoot; }
}
