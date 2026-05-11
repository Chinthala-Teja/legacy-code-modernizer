package com.migration.rules;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.stmt.Statement;

import java.util.*;
import java.util.logging.Logger;

/**
 * Migrates:
 *   sun.misc.BASE64Encoder / BASE64Decoder
 * → java.util.Base64
 *
 * Handles:
 *   - encode(...) → Base64.getEncoder().encodeToString(...)
 *   - decode(...) → Base64.getDecoder().decode(...)
 *   - decodeBuffer(...) → Base64.getDecoder().decode(...)
 *
 * Safe:
 *   - Replaces usages BEFORE removing variables
 *   - Removes variables only if no usages remain
 *   - Handles both encoder and decoder
 */
public class Base64Rule implements MigrationRule {

    private static final Logger LOG =
            Logger.getLogger(Base64Rule.class.getName());

    private static final String NEW_IMPORT = "java.util.Base64";

    // ─────────────────────────────────────────────
    // DETECT
    // ─────────────────────────────────────────────

    @Override
public boolean detect(CompilationUnit cu) {

    // Check imports
    boolean importMatch = cu.getImports().stream().anyMatch(imp -> {
        String name = imp.getNameAsString();
        return name.contains("BASE64Encoder")
                || name.contains("BASE64Decoder")
                || name.contains("sun.misc");
    });

    // Check variable usage
    boolean usageMatch = cu.findAll(VariableDeclarator.class).stream()
            .anyMatch(var -> {
                String type = var.getType().asString();
                return type.contains("BASE64Encoder")
                        || type.contains("BASE64Decoder");
            });

    // Check method calls (edge case)
    boolean methodMatch = cu.findAll(MethodCallExpr.class).stream()
            .anyMatch(call -> call.toString().contains("BASE64"));

    return importMatch || usageMatch || methodMatch;
}

    // ─────────────────────────────────────────────
    // APPLY
    // ─────────────────────────────────────────────

    @Override
    public void apply(CompilationUnit cu) {
        LOG.fine("Applying Base64Rule");

        // Step 1 — collect all encoder/decoder variable names
        Set<String> base64Vars = new LinkedHashSet<>();

        cu.findAll(VariableDeclarator.class).forEach(var -> {
            String type = var.getType().asString();
            if (type.contains("BASE64Encoder") || type.contains("BASE64Decoder")) {
                base64Vars.add(var.getNameAsString());
                LOG.fine("Found Base64 variable: " + var.getNameAsString());
            }
        });

        // Step 2 — replace ALL method calls FIRST
        for (String varName : base64Vars) {
            replaceBase64Calls(cu, varName);
        }

        // Step 3 — remove variable declarations SAFELY
        cu.findAll(VariableDeclarator.class).forEach(var -> {
            String type = var.getType().asString();

            if (type.contains("BASE64Encoder") || type.contains("BASE64Decoder")) {
                String varName = var.getNameAsString();

                boolean stillUsed = cu.findAll(MethodCallExpr.class).stream()
                        .anyMatch(call -> call.getScope().isPresent()
                                && call.getScope().get().toString().equals(varName));

                if (!stillUsed) {
                    var.findAncestor(Statement.class)
                            .ifPresent(stmt -> {
                                LOG.fine("Removing unused Base64 variable: " + varName);
                                stmt.remove();
                            });
                }
            }
        });

        // Step 4 — remove old imports
        cu.getImports().removeIf(imp -> {
            String name = imp.getNameAsString();
            return name.contains("BASE64Encoder")
                    || name.contains("BASE64Decoder")
                    || name.contains("sun.misc");
        });

        // Step 5 — add new import (if missing)
        boolean alreadyImported = cu.getImports().stream()
                .anyMatch(imp -> imp.getNameAsString().equals(NEW_IMPORT));

        if (!alreadyImported) {
            cu.addImport(NEW_IMPORT);
            LOG.fine("Added import: " + NEW_IMPORT);
        }
    }

    @Override
    public String getName() {
        return "Base64 Modernization (sun.misc → java.util.Base64)";
    }

    // ─────────────────────────────────────────────
    // HELPERS
    // ─────────────────────────────────────────────

    private void replaceBase64Calls(CompilationUnit cu, String varName) {

        List<MethodCallExpr> toReplace = new ArrayList<>();

        // Collect calls first (avoid concurrent modification)
        cu.findAll(MethodCallExpr.class).forEach(call -> {
            if (call.getScope().isPresent()
                    && call.getScope().get().toString().equals(varName)) {
                toReplace.add(call);
            }
        });

        for (MethodCallExpr call : toReplace) {

            if (call.getArguments().isEmpty()) {
                LOG.warning("Skipping call with no args: " + call);
                continue;
            }

            String method = call.getNameAsString();
            String argument = call.getArguments().get(0).toString();

            String replacement = null;

       
            if (method.equals("encode")) {
                replacement = "Base64.getEncoder().encodeToString(" + argument + ")";
            } 
            else if (method.equals("decode") || method.equals("decodeBuffer")) {
                replacement = "Base64.getDecoder().decode(" + argument + ")";
            }

            if (replacement != null) {
                try {
                    call.replace(StaticJavaParser.parseExpression(replacement));
                    LOG.fine("Replaced " + varName + "." + method + "() → " + replacement);
                } catch (Exception e) {
                    LOG.warning("Failed to replace call: " + e.getMessage());
                }
            }
        }
    }
}