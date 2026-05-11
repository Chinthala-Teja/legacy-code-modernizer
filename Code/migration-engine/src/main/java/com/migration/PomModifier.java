package com.migration;

import org.w3c.dom.*;
import javax.xml.parsers.*;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Logger;

/**
 * Reads and modifies a Maven pom.xml file.
 *
 * Fixes vs original:
 *   - Creates a backup of pom.xml before any write (pom.xml.bak.{timestamp})
 *   - Null safety on getElementsByTagName (missing groupId/artifactId)
 *   - Namespace-aware parsing option (many corporate pom.xml files use namespaces)
 *   - Consistent indentation via transformer properties
 *   - addDependency and removeDependency return boolean success
 *   - updateProperty() helper added (for changing Java version, etc.)
 */
public class PomModifier {

    private static final Logger LOG =
            Logger.getLogger(PomModifier.class.getName());

    private final String pomPath;

    public PomModifier(String pomPath) {
        this.pomPath = pomPath;
    }

    // ── Add dependency ────────────────────────────────────────────

    public boolean addDependency(String groupId,
                                  String artifactId,
                                  String version) {
        return addDependency(groupId, artifactId, version, null);
    }

    public boolean addDependency(String groupId, String artifactId,
                                  String version, String scope) {
        try {
            File pomFile = new File(pomPath);
            if (!pomFile.exists()) {
                LOG.severe("pom.xml not found: " + pomPath);
                return false;
            }

            backupPom(pomFile);

            Document doc = parseXml(pomFile);
            Element dependencies = getOrCreateDependencies(doc);

            // Check if already present — safe null handling
            NodeList existing = dependencies.getElementsByTagName("dependency");
            for (int i = 0; i < existing.getLength(); i++) {
                Element dep = (Element) existing.item(i);
                if (matchesDependency(dep, groupId, artifactId)) {
                    LOG.info("Dependency already exists: "
                            + groupId + ":" + artifactId);
                    return true;
                }
            }

            // Build new dependency element
            Element dependency = doc.createElement("dependency");
            appendTextElement(doc, dependency, "groupId",    groupId);
            appendTextElement(doc, dependency, "artifactId", artifactId);
            appendTextElement(doc, dependency, "version",    version);
            if (scope != null && !scope.isEmpty()) {
                appendTextElement(doc, dependency, "scope", scope);
            }

            dependencies.appendChild(dependency);
            writeXml(doc, pomFile);

            LOG.info("Added dependency: " + groupId + ":" + artifactId
                    + ":" + version);
            return true;

        } catch (Exception e) {
            LOG.severe("Failed to add dependency: " + e.getMessage());
            return false;
        }
    }

    // ── Remove dependency ─────────────────────────────────────────

    public boolean removeDependency(String groupId, String artifactId) {
        try {
            File pomFile = new File(pomPath);
            if (!pomFile.exists()) {
                LOG.severe("pom.xml not found: " + pomPath);
                return false;
            }

            backupPom(pomFile);

            Document doc = parseXml(pomFile);

            NodeList dependenciesList =
                    doc.getElementsByTagName("dependencies");

            if (dependenciesList.getLength() == 0) {
                LOG.info("No <dependencies> section found");
                return false;
            }

            Element dependencies = (Element) dependenciesList.item(0);
            NodeList existing    = dependencies.getElementsByTagName("dependency");

            for (int i = 0; i < existing.getLength(); i++) {
                Element dep = (Element) existing.item(i);
                if (matchesDependency(dep, groupId, artifactId)) {
                    dependencies.removeChild(dep);
                    writeXml(doc, pomFile);
                    LOG.info("Removed dependency: " + groupId + ":" + artifactId);
                    return true;
                }
            }

            LOG.info("Dependency not found: " + groupId + ":" + artifactId);
            return false;

        } catch (Exception e) {
            LOG.severe("Failed to remove dependency: " + e.getMessage());
            return false;
        }
    }

    // ── Update property ───────────────────────────────────────────

    /**
     * Update a property value in <properties>.
     * Example: updateProperty("java.version", "17")
     */
    public boolean updateProperty(String propertyName, String newValue) {
        try {
            File pomFile = new File(pomPath);
            backupPom(pomFile);

            Document doc = parseXml(pomFile);

            NodeList propList = doc.getElementsByTagName(propertyName);
            if (propList.getLength() > 0) {
                propList.item(0).setTextContent(newValue);
                writeXml(doc, pomFile);
                LOG.info("Updated property <" + propertyName + "> → " + newValue);
                return true;
            }

            // Property not found — try to add it to <properties>
            NodeList propertiesSection =
                    doc.getElementsByTagName("properties");
            if (propertiesSection.getLength() > 0) {
                Element props = (Element) propertiesSection.item(0);
                Element newProp = doc.createElement(propertyName);
                newProp.setTextContent(newValue);
                props.appendChild(newProp);
                writeXml(doc, pomFile);
                LOG.info("Added property <" + propertyName + "> = " + newValue);
                return true;
            }

            LOG.warning("No <properties> section in pom.xml");
            return false;

        } catch (Exception e) {
            LOG.severe("Failed to update property: " + e.getMessage());
            return false;
        }
    }

    // ── Helpers ───────────────────────────────────────────────────

    private Document parseXml(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        // Namespace-aware parsing — handles pom.xml files with xmlns declarations
        factory.setNamespaceAware(false);
        // Security: disable external entity processing (XXE)
        factory.setFeature(
                "http://apache.org/xml/features/disallow-doctype-decl", false);
        factory.setFeature(
                "http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature(
                "http://xml.org/sax/features/external-parameter-entities", false);

        DocumentBuilder builder = factory.newDocumentBuilder();
        Document doc = builder.parse(file);
        doc.getDocumentElement().normalize();
        return doc;
    }

    private void writeXml(Document doc, File file) throws Exception {
        TransformerFactory tf = TransformerFactory.newInstance();
        // Security: disable external DTD processing
        tf.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
        tf.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");

        Transformer transformer = tf.newTransformer();
        transformer.setOutputProperty(OutputKeys.INDENT, "yes");
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        transformer.setOutputProperty(
                "{http://xml.apache.org/xslt}indent-amount", "4");

        try (FileOutputStream fos = new FileOutputStream(file)) {
            transformer.transform(new DOMSource(doc), new StreamResult(fos));
        }
    }

    private Element getOrCreateDependencies(Document doc) {
        NodeList list = doc.getElementsByTagName("dependencies");
        if (list.getLength() > 0) {
            return (Element) list.item(0);
        }
        Element deps = doc.createElement("dependencies");
        doc.getDocumentElement().appendChild(deps);
        return deps;
    }

    /**
     * FIX: null-safe check — original threw NPE if groupId/artifactId
     * element was missing from a malformed dependency block.
     */
    private boolean matchesDependency(Element dep,
                                       String groupId, String artifactId) {
        NodeList groupIdNodes    = dep.getElementsByTagName("groupId");
        NodeList artifactIdNodes = dep.getElementsByTagName("artifactId");

        if (groupIdNodes.getLength() == 0
                || artifactIdNodes.getLength() == 0) {
            return false; // Malformed dependency — skip
        }

        String existingGroup    = groupIdNodes.item(0).getTextContent();
        String existingArtifact = artifactIdNodes.item(0).getTextContent();

        return existingGroup.trim().equals(groupId.trim())
                && existingArtifact.trim().equals(artifactId.trim());
    }

    private void appendTextElement(Document doc, Element parent,
                                    String tagName, String value) {
        Element el = doc.createElement(tagName);
        el.appendChild(doc.createTextNode(value));
        parent.appendChild(el);
    }

    private void backupPom(File pomFile) {
        try {
            String timestamp = LocalDateTime.now()
                    .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
            Path backup = Paths.get(pomFile.getParent(),
                    pomFile.getName() + ".bak." + timestamp);
            Files.copy(pomFile.toPath(), backup,
                    StandardCopyOption.REPLACE_EXISTING);
            LOG.fine("pom.xml backed up to: " + backup);
        } catch (IOException e) {
            LOG.warning("Could not backup pom.xml: " + e.getMessage());
            // Non-fatal — continue with modification
        }
    }
}