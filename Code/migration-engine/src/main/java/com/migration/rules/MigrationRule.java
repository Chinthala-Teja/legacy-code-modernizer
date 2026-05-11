package com.migration.rules;

import com.github.javaparser.ast.CompilationUnit;

/**
 * Contract every rule must implement.
 *
 * detect()  — inspect the AST and return true only if this rule
 *              has real work to do. Must NOT modify the AST.
 * apply()   — perform the actual transformation.
 * getName() — human-readable identifier used in logs and reports.
 */
public interface MigrationRule {

    /** Return true if this rule finds something to transform in cu. */
    boolean detect(CompilationUnit cu);

    /** Apply the transformation. Called only when detect() returned true. */
    void apply(CompilationUnit cu);

    /** Short descriptive name shown in the migration report. */
    String getName();
}