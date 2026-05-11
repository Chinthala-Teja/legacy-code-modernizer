package com.modernizer.graph.model;

import java.util.*;

/**
 * Represents a node in any of the code graphs.
 * A node can be a class, method, field, API call, or variable.
 */
public class GraphNode {

    public enum NodeType {
        CLASS, INTERFACE, ENUM,
        METHOD, CONSTRUCTOR,
        FIELD, VARIABLE, PARAMETER,
        API_CALL, IMPORT,
        PACKAGE
    }

    private final String id;              // unique: "com.example.MyClass#myMethod(String)"
    private final NodeType type;
    private final String name;            // simple name: "myMethod"
    private final String qualifiedName;   // full name: "com.example.MyClass.myMethod"
    private final String filePath;        // absolute path to source file
    private final int startLine;
    private final int endLine;

    // Metadata attached during analysis
    private final Map<String, Object> properties;

    public GraphNode(String id, NodeType type, String name,
                     String qualifiedName, String filePath,
                     int startLine, int endLine) {
        this.id = id;
        this.type = type;
        this.name = name;
        this.qualifiedName = qualifiedName;
        this.filePath = filePath;
        this.startLine = startLine;
        this.endLine = endLine;
        this.properties = new HashMap<>();
    }

    public void addProperty(String key, Object value) {
        properties.put(key, value);
    }

    public Object getProperty(String key) {
        return properties.get(key);
    }

    // ── Getters ──────────────────────────────────────────────────
    public String getId()            { return id; }
    public NodeType getType()        { return type; }
    public String getName()          { return name; }
    public String getQualifiedName() { return qualifiedName; }
    public String getFilePath()      { return filePath; }
    public int getStartLine()        { return startLine; }
    public int getEndLine()          { return endLine; }
    public Map<String, Object> getProperties() { return Collections.unmodifiableMap(properties); }

    @Override
    public String toString() {
        return String.format("[%s] %s (%s:%d-%d)",
                type, qualifiedName, filePath, startLine, endLine);
    }
}
