package com.migration.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AIClient {

    private static final Logger LOG = Logger.getLogger(AIClient.class.getName());
    
    private final String apiKey;
    private final HttpClient httpClient;
    private final ObjectMapper mapper;

    // GitHub Models API (Enterprise Azure Infrastructure)
    private static final String GITHUB_MODEL = "gpt-4o"; 
    private static final String BASE_URL = "https://models.inference.ai.azure.com/chat/completions";

    private AIClient(String apiKey) {
        this.apiKey = apiKey;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(45)) // Gave it a bit more time for huge files
                .build();
        this.mapper = new ObjectMapper();
    }

    public static AIClient github(String apiKey) {
        return new AIClient(apiKey);
    }

    public String getModel() {
        return GITHUB_MODEL;
    }

    public String modernizeSimple(String enrichedPrompt) throws Exception {
        int maxRetries = 5;
        int retryDelaySeconds = 5; // GitHub rarely fails, so we can use shorter retries

        // Ultra-strict instruction set
       // Inside AIClient.java, update the systemInstruction string:
String systemInstruction = "You are a world-class Java Refactoring Tool. " +
        "Modernize the code to Java 17. " +
        "CRITICAL RULES:\n" +
        "1. ALL 'Vector' MUST be 'java.util.List<String>'.\n" +
        "2. ALL 'java.util.Date' MUST be 'java.time.LocalDateTime'.\n" +
        "3. YOU MUST ensure that method calls in this file match the GRAPH CONTEXT provided.\n" +
        "4. If you see a method call to another class, use the signatures provided in the GRAPH CONTEXT.\n" +
        "5. Return ONLY the modernized code.";

        // Constructing the OpenAI-compatible JSON payload for GitHub
        ObjectNode root = mapper.createObjectNode();
        root.put("model", GITHUB_MODEL);
        root.put("temperature", 0.0); // Deterministic code
        root.put("max_tokens", 4000); // Massive output window

        ArrayNode messages = root.putArray("messages");
        
        ObjectNode systemMessage = messages.addObject();
        systemMessage.put("role", "system");
        systemMessage.put("content", systemInstruction);

        ObjectNode userMessage = messages.addObject();
        userMessage.put("role", "user");
        userMessage.put("content", "CODE AND CONTEXT:\n" + enrichedPrompt);

        String jsonBody = mapper.writeValueAsString(root);

        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                LOG.info("Querying GitHub Models (" + GITHUB_MODEL + ") - Attempt " + attempt + "/" + maxRetries);

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(BASE_URL))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + apiKey) // GitHub uses Bearer auth
                        .timeout(Duration.ofMinutes(2))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                        .build();

                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

                if (response.statusCode() == 429) {
                    if (attempt < maxRetries) {
                        LOG.warning("GitHub rate limit hit. Retrying in " + (retryDelaySeconds * attempt) + "s...");
                        Thread.sleep(retryDelaySeconds * attempt * 1000L);
                        continue;
                    }
                }

                if (response.statusCode() != 200) {
                    throw new RuntimeException("GitHub API Error " + response.statusCode() + ": " + response.body());
                }

                // Parsing the response
                JsonNode respNode = mapper.readTree(response.body());
                JsonNode choices = respNode.path("choices");
                
                if (choices.isMissingNode() || choices.isEmpty()) {
                    LOG.warning("GitHub returned an empty response.");
                    return null;
                }

                String llmText = choices.get(0)
                        .path("message")
                        .path("content").asText();

                return robustCleanCode(llmText);

            } catch (Exception e) {
                if (attempt == maxRetries) {
                    LOG.severe("GitHub request failed after " + maxRetries + " attempts: " + e.getMessage());
                    throw e;
                }
                LOG.warning("Connection error on attempt " + attempt + ". Retrying...");
                Thread.sleep(retryDelaySeconds * attempt * 1000L);
            }
        }
        return null;
    }

    private String robustCleanCode(String text) {
        String cleaned = text.replaceAll("```java", "").replaceAll("```", "").trim();
        Pattern codeStartPattern = Pattern.compile("(package|import|public|class|interface|enum)\\s+");
        Matcher matcher = codeStartPattern.matcher(cleaned);
        if (matcher.find()) {
            return cleaned.substring(matcher.start()).trim();
        }
        return cleaned;
    }
}
