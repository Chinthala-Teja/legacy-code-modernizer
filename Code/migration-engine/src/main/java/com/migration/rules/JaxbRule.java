package com.migration.rules;

import com.github.javaparser.ast.CompilationUnit;
import java.util.logging.Logger;

public class JaxbRule implements MigrationRule {

    private static final Logger LOG = Logger.getLogger(JaxbRule.class.getName());

    // The dependency to add to pom.xml when JAXB is found
    public static final String JAXB_GROUP_ID    = "jakarta.xml.bind";
    public static final String JAXB_ARTIFACT_ID = "jakarta.xml.bind-api";
    public static final String JAXB_VERSION     = "3.0.1";

    // Runtime implementation
    public static final String JAXB_IMPL_GROUP    = "org.glassfish.jaxb";
    public static final String JAXB_IMPL_ARTIFACT = "jaxb-runtime";
    public static final String JAXB_IMPL_VERSION  = "3.0.2";

    @Override
    public boolean detect(CompilationUnit cu) {
        return cu.getImports().stream()
                .anyMatch(imp -> imp.getNameAsString()
                                    .startsWith("javax.xml.bind"));
    }

    @Override
    public void apply(CompilationUnit cu) {
        LOG.info("JAXB usage detected — updating imports from javax to jakarta");
        
        // Loop through all imports and string-replace javax with jakarta
        cu.getImports().forEach(imp -> {
            String currentImport = imp.getNameAsString();
            if (currentImport.startsWith("javax.xml.bind")) {
                imp.setName(currentImport.replace("javax.xml.bind", "jakarta.xml.bind"));
            }
        });
    }

    @Override
    public String getName() {
        return "JAXB Dependency Rule (adds jakarta.xml.bind for Java 17+)";
    }
}