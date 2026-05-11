package com.migration;

import com.migration.rules.*;

import java.util.*;
import java.util.logging.Logger;

/**
 * Central registry of all migration rules.
 */
public class RuleRegistry {

    private static final Logger LOG =
            Logger.getLogger(RuleRegistry.class.getName());

    public static List<MigrationRule> getRules() {
        return List.of(
                new Base64Rule(), // <-- Fixed: Uncommented this rule
                new DateModernizationRule(),
                new JaxbRule()
        );
    }

    public static List<MigrationRule> getRules(Set<String> enabledRuleNames) {
        List<MigrationRule> filtered = new ArrayList<>();
        for (MigrationRule rule : getRules()) {
            if (enabledRuleNames.contains(rule.getName())) {
                filtered.add(rule);
            } else {
                LOG.fine("Rule disabled: " + rule.getName());
            }
        }
        return Collections.unmodifiableList(filtered);
    }

    public static Map<String, PomChange> getPomChangesForRules() {
        Map<String, PomChange> changes = new LinkedHashMap<>();

        changes.put(JaxbRule.class.getSimpleName(),
                new PomChange(
                        JaxbRule.JAXB_GROUP_ID,
                        JaxbRule.JAXB_ARTIFACT_ID,
                        JaxbRule.JAXB_VERSION,
                        null));

        return changes;
    }

    public record PomChange(String groupId, String artifactId,
                             String version, String scope) {}
}