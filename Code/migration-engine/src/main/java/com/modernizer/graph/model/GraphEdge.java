package com.modernizer.graph.model;

/**
 * A directed edge between two nodes.
 * The EdgeType determines which graph this edge belongs to
 * and what the relationship means.
 */
public class GraphEdge {

    public enum EdgeType {

        // ── AST edges ───────────────────────────────────────────
        HAS_METHOD,           // class → method
        HAS_FIELD,            // class → field
        HAS_PARAMETER,        // method → parameter
        HAS_STATEMENT,        // method → statement/expression

        // ── Call Graph edges ────────────────────────────────────
        CALLS,                // method A calls method B
        CONSTRUCTS,           // method creates an instance of class
        ACCESSES_FIELD,       // method reads/writes a field

        // ── Data Flow edges ─────────────────────────────────────
        DEFINES,              // statement defines a variable
        USES,                 // statement uses a variable
        FLOWS_TO,             // value of variable flows into another
        RETURNS,              // method returns this value

        // ── Knowledge Graph edges ───────────────────────────────
        EXTENDS,              // class extends class/interface
        IMPLEMENTS,           // class implements interface
        DEPENDS_ON,           // class imports/depends on another class
        USES_API,             // method uses a specific API call
        DEPRECATED_API,       // link from usage to deprecated API record
        MODERN_REPLACEMENT,   // link from deprecated API to its replacement

        // ── Test Graph edges ────────────────────────────────────
        TESTS,                // test method → production method it covers
        ASSERTS,              // test method → assertion record
        MOCKS,                // test method → mocked dependency
        VERIFIES              // test method → mock verification
    }

    private final String sourceId;
    private final String targetId;
    private final EdgeType type;
    private final String label;       // optional human-readable label
    private final double weight;      // for weighted graphs (e.g. call frequency)

    public GraphEdge(String sourceId, String targetId, EdgeType type) {
        this(sourceId, targetId, type, "", 1.0);
    }

    public GraphEdge(String sourceId, String targetId,
                     EdgeType type, String label, double weight) {
        this.sourceId = sourceId;
        this.targetId = targetId;
        this.type = type;
        this.label = label;
        this.weight = weight;
    }

    public String getSourceId() { return sourceId; }
    public String getTargetId() { return targetId; }
    public EdgeType getType()   { return type; }
    public String getLabel()    { return label; }
    public double getWeight()   { return weight; }

    @Override
    public String toString() {
        return String.format("%s --[%s]--> %s", sourceId, type, targetId);
    }
}
