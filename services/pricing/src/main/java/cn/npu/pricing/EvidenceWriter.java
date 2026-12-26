package cn.npu.pricing;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import tools.jackson.databind.ObjectMapper;

/** Optional loopback Ollama generation. Constrain each sentence to retrieved evidence. */
@Component
class EvidenceWriter {
    private final RestTemplate http;
    private final ObjectMapper json;
    private final String model;
    private final Semaphore slots = new Semaphore(2);

    record Output(String body, String engine) {
    }

    EvidenceWriter(RestTemplateBuilder builder, ObjectMapper json, @Value("${D_OLLAMA_MODEL:}") String model) {
        this.json = json;
        this.model = model;
        http = builder.connectTimeout(Duration.ofMillis(300)).readTimeout(Duration.ofSeconds(4)).build();
    }

    Output write(String intent, List<String> facts) {
        var local = new Output(String.join("", facts), "bayes+facts");
        if (model.isBlank() || !slots.tryAcquire()) {
            return local;
        }
        try {
            // Never send free-form questions, account IDs, identities, route IDs or credentials.
            var schema = Map.of("type", "object", "required", List.of("sentences"), "properties",
                Map.of("sentences", Map.of("type", "array", "items", Map.of("type", "string", "enum", facts),
                    "minItems", facts.size(), "maxItems", facts.size())));
            var payload = Map.of("model", model, "stream", false, "format", schema, "options",
                Map.of("temperature", 0, "num_predict", 300), "prompt",
                "以最能解释" + intent + "的事实开头，逐句组织答复。每句必须原样使用一次。材料：" + String.join("", facts));
            var answer = http.postForObject("http://127.0.0.1:11434/api/generate", payload, Map.class);
            var candidate = json.readTree((String)answer.get("response")).path("sentences");
            if (!candidate.isArray()) {
                return local;
            }
            var sentences = new ArrayList<String>();
            candidate.forEach(s -> sentences.add(s.asText()));
            if (sentences.size() != facts.size() || !new HashSet<>(sentences).equals(new HashSet<>(facts))) {
                return local;
            }
            return new Output(String.join("", sentences), "ollama+facts");
        } catch (RuntimeException ex) {
            return local;
        } finally {
            slots.release();
        }
    }
}
