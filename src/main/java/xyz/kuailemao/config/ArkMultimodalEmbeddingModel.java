package xyz.kuailemao.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Volcengine Ark multimodal embedding adapter for doubao-embedding-vision-251215.
 *
 * Ark exposes it at POST {baseUrl}/embeddings/multimodal with input like
 * [{"type":"text","text":"..."}] and returns a single {"data":{"embedding":[...]}}.
 * One request yields one vector, so a batch of texts is sent as one request per text
 * and results are returned in the original order.
 */
public class ArkMultimodalEmbeddingModel implements EmbeddingModel {

    private static final String INSTRUCTIONS = "Target_modality: text.\n"
            + "Instruction: Compress the text into one semantic embedding vector for retrieval.\n"
            + "Query:";

    private final String apiKey;
    private final String endpoint;
    private final String model;
    private final int dimensions;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http;

    public ArkMultimodalEmbeddingModel(String apiKey, String baseUrl, String model, int dimensions) {
        this.apiKey = apiKey;
        this.model = model;
        this.dimensions = dimensions;
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        this.endpoint = b + "/embeddings/multimodal";
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> inputs = request.getInstructions();
        List<Embedding> results = new ArrayList<>();
        int idx = 0;
        if (inputs != null) {
            for (String text : inputs) {
                float[] vec = embedOne(text == null ? "" : text);
                results.add(new Embedding(vec, idx++));
            }
        }
        return new EmbeddingResponse(results);
    }

    private float[] embedOne(String text) {
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("model", model);
            ArrayNode input = body.putArray("input");
            ObjectNode item = input.addObject();
            item.put("type", "text");
            item.put("text", text);
            body.put("dimensions", dimensions);
            body.put("encoding_format", "float");
            body.put("instructions", INSTRUCTIONS);

            HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(60))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("Ark embedding HTTP " + resp.statusCode()
                        + ": " + truncate(resp.body(), 300));
            }
            JsonNode root = mapper.readTree(resp.body());
            JsonNode data = root.path("data");
            JsonNode emb = data.isArray() ? data.path(0).path("embedding") : data.path("embedding");
            if (!emb.isArray() || emb.isEmpty()) {
                throw new IllegalStateException("Ark embedding empty response: "
                        + truncate(resp.body(), 300));
            }
            float[] vec = new float[emb.size()];
            for (int i = 0; i < vec.length; i++) {
                vec[i] = (float) emb.get(i).asDouble();
            }
            return vec;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Ark embedding failed: " + e.getMessage(), e);
        }
    }

    private static String truncate(String s, int n) {
        if (s == null) {
            return "";
        }
        return s.length() <= n ? s : s.substring(0, n);
    }

    @Override
    public float[] embed(Document document) {
        return embedOne(document == null ? "" : document.getText());
    }

    @Override
    public int dimensions() {
        return dimensions;
    }
}
