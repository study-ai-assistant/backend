package ru.studyassistant.backend;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** Проверяет публичный API с настоящим адаптером и локальной заменой Groq. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "spring.config.import=")
class GroundedTermsHttpTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final String SOURCE = "Квота — 40 запросов за минуту.";
    private static final HttpServer PROVIDER = provider();
    @Value("${local.server.port}")
    private int port;
    private final HttpClient http = HttpClient.newHttpClient();

    private static HttpServer provider() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/chat/completions", exchange -> {
                exchange.getRequestBody().readAllBytes();
                CALLS.incrementAndGet();
                String terms = JSON.writeValueAsString(List.of(Map.of("term", "Квота", "quote", SOURCE)));
                byte[] response = JSON.writeValueAsBytes(Map.of("choices", List.of(Map.of(
                        "message", Map.of("content", terms), "finish_reason", "stop")),
                        "usage", Map.of("prompt_tokens", 150, "completion_tokens", 70)));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                try (var output = exchange.getResponseBody()) { output.write(response); }
                exchange.close();
            });
            server.start();
            return server;
        } catch (java.io.IOException exception) { throw new IllegalStateException(exception); }
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("app.llm.provider", () -> "groq");
        registry.add("app.llm.api-key", () -> "test-key");
        registry.add("app.llm.model", () -> "local-test-model");
        registry.add("app.llm.base-url", () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort());
        registry.add("app.llm-quota.tokens-per-minute", () -> "100000");
    }

    @BeforeEach
    void resetCalls() { CALLS.set(0); }
    @AfterAll
    static void stopProvider() { PROVIDER.stop(0); }

    @Test
    void syncResponseContainsPlainTextInsteadOfInternalJson() throws Exception {
        var response = post("/api/v1/text/process", SOURCE);
        assertThat(response.statusCode()).isEqualTo(200);
        var body = JSON.readTree(response.body());
        assertThat(body.path("mode").asText()).isEqualTo("KEY_TERMS");
        assertThat(body.path("result").asText()).isEqualTo("Квота — 40 запросов за минуту.");
        assertThat(CALLS.get()).isEqualTo(1);
    }

    @Test
    void jobsKeepProgressAndUsageWithoutAnotherProviderCallForMerge() throws Exception {
        var response = post("/api/v1/jobs/text", SOURCE + " Наблюдение повторяется.".repeat(500));
        assertThat(response.statusCode()).isEqualTo(202);
        String location = response.headers().firstValue("Location").orElseThrow();
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (true) {
            var state = JSON.readTree(http.send(HttpRequest.newBuilder(uri(location)).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body());
            if (state.path("status").asText().equals("SUCCEEDED")) {
                int parts = state.path("totalParts").asInt();
                assertThat(parts).isGreaterThan(1);
                assertThat(state.path("completedParts").asInt()).isEqualTo(parts);
                assertThat(state.path("result").asText()).isEqualTo("Квота — 40 запросов за минуту.");
                assertThat(CALLS.get()).isEqualTo(parts);
                assertThat(state.path("promptTokens").asLong()).isEqualTo(parts * 150L);
                assertThat(state.path("completionTokens").asLong()).isEqualTo(parts * 70L);
                return;
            }
            assertThat(state.path("status").asText()).isNotEqualTo("FAILED");
            assertThat(System.nanoTime()).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private HttpResponse<String> post(String path, String text) throws Exception {
        String body = JSON.writeValueAsString(Map.of("text", text, "mode", "KEY_TERMS"));
        return http.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
    private URI uri(String path) { return URI.create("http://localhost:" + port + path); }
}
