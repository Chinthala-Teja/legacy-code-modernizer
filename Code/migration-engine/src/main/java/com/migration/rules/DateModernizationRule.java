package com.migration.rules;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.stmt.Statement;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Replaces new Date() (java.util.Date) with LocalDateTime.now() (java.time).
 *
 * Before:
 *   Date now = new Date();
 *
 * After:
 *   LocalDateTime now = LocalDateTime.now();
 *
 * Scope: Only handles the simple new Date() → LocalDateTime.now() pattern.
 * Date arithmetic and formatting require separate rules.
 */
public class DateModernizationRule implements MigrationRule {

    private static final Logger LOG =
            Logger.getLogger(DateModernizationRule.class.getName());

    @Override
    public boolean detect(CompilationUnit cu) {
        // Use AST check — look for import of java.util.Date
        // or a variable of type Date
        boolean hasDateImport = cu.getImports().stream()
                .anyMatch(imp -> imp.getNameAsString().equals("java.util.Date"));

        boolean hasDateVariable = cu.findAll(VariableDeclarator.class).stream()
                .anyMatch(v -> v.getTypeAsString().equals("Date"));

        return hasDateImport || hasDateVariable;
    }

    @Override
    public void apply(CompilationUnit cu) {
        LOG.fine("Applying DateModernizationRule");

        // Collect ObjectCreationExpr for new Date() to replace
        List<ObjectCreationExpr> toReplace = new ArrayList<>();
        cu.findAll(ObjectCreationExpr.class).forEach(expr -> {
            if (expr.getTypeAsString().equals("Date")
                    && expr.getArguments().isEmpty()) {
                toReplace.add(expr);
            }
        });

        for (ObjectCreationExpr expr : toReplace) {
            try {
                expr.replace(
                    StaticJavaParser.parseExpression("LocalDateTime.now()"));
                LOG.fine("Replaced new Date() → LocalDateTime.now()");
            } catch (Exception e) {
                LOG.warning("Failed to replace Date expr: " + e.getMessage());
            }
        }

        // Update variable types from Date to LocalDateTime
        cu.findAll(VariableDeclarator.class).forEach(var -> {
            if (var.getTypeAsString().equals("Date")) {
                try {
                    var.setType(StaticJavaParser.parseType("LocalDateTime"));
                    LOG.fine("Updated type: Date → LocalDateTime for "
                            + var.getNameAsString());
                } catch (Exception e) {
                    LOG.warning("Failed to update Date type: " + e.getMessage());
                }
            }
        });

        // Update imports
        cu.getImports().removeIf(imp ->
                imp.getNameAsString().equals("java.util.Date"));

        boolean alreadyImported = cu.getImports().stream()
                .anyMatch(imp -> imp.getNameAsString()
                                    .equals("java.time.LocalDateTime"));
        if (!alreadyImported) {
            cu.addImport("java.time.LocalDateTime");
        }
    }

    @Override
    public String getName() {
        return "Date Modernization (java.util.Date → java.time.LocalDateTime)";
    }
}