package com.autoopsentry.backend.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import com.autoopsentry.backend.config.SentinelProperties;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Live health of every part of the pipeline, for the dashboard's system panel. */
@Service
public class SystemStatusService implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SystemStatusService.class);

    public enum State { UP, DEGRADED, DOWN }

    public record Component(String id, String name, State state, String detail) {
    }

    public record SystemStatus(Instant checkedAt, State overall, List<Component> components) {
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final SentinelProperties properties;
    private final KafkaAdmin kafkaAdmin;
    private final JsonMapper jsonMapper;
    private final RestClient http;
    private volatile AdminClient adminClient;

    /*
     * Checks run on their own threads with the application class loader. The common ForkJoin pool
     * cannot see the application's classes in a packaged Boot jar, so Kafka's client fails to load there.
     */
    private final ExecutorService checks = Executors.newFixedThreadPool(3, runnable -> {
        Thread thread = new Thread(runnable, "system-status");
        thread.setDaemon(true);
        thread.setContextClassLoader(SystemStatusService.class.getClassLoader());
        return thread;
    });

    public SystemStatusService(SentinelProperties properties, KafkaAdmin kafkaAdmin, JsonMapper jsonMapper) {
        this.properties = properties;
        this.kafkaAdmin = kafkaAdmin;
        this.jsonMapper = jsonMapper;
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(TIMEOUT);
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    public SystemStatus check() {
        CompletableFuture<Component> kafka = CompletableFuture.supplyAsync(this::checkKafka, checks);
        CompletableFuture<Component> ai = CompletableFuture.supplyAsync(this::checkAiEngine, checks);
        CompletableFuture<Component> n8n = CompletableFuture.supplyAsync(this::checkN8n, checks);

        List<Component> components = List.of(
                new Component("backend", "Sentinel backend", State.UP, "Processing incidents"),
                kafka.join(), ai.join(), n8n.join());
        State overall = components.stream().anyMatch(c -> c.state() == State.DOWN) ? State.DOWN
                : components.stream().anyMatch(c -> c.state() == State.DEGRADED) ? State.DEGRADED
                : State.UP;
        return new SystemStatus(Instant.now(), overall, components);
    }

    private Component checkKafka() {
        try {
            int brokers = admin().describeCluster(new DescribeClusterOptions().timeoutMs((int) TIMEOUT.toMillis()))
                    .nodes().get(TIMEOUT.toMillis() + 500, TimeUnit.MILLISECONDS).size();
            return new Component("kafka", "Kafka", State.UP, brokers + (brokers == 1 ? " broker" : " brokers") + " online");
        } catch (Exception e) {
            log.debug("Kafka health check failed", e);
            return new Component("kafka", "Kafka", State.DOWN, "Unreachable: new failures cannot be queued");
        }
    }

    private Component checkAiEngine() {
        try {
            String body = http.get().uri(properties.aiEngine().baseUrl() + "/health").retrieve().body(String.class);
            JsonNode health = jsonMapper.readTree(body == null ? "{}" : body);
            boolean configured = health.path("aiConfigured").asBoolean(false);
            String model = health.path("model").asString("");
            if (!configured) {
                return new Component("ai", "AI engine", State.DEGRADED, "No API key: built-in rules in use");
            }
            // What Gemini is actually doing, not just whether a key is set (older engines don't report it).
            JsonNode gemini = health.path("gemini");
            String geminiState = gemini.path("state").asString("OK");
            return switch (geminiState) {
                case "UNAVAILABLE" -> new Component("ai", "AI engine", State.DEGRADED,
                        "Gemini unavailable: built-in rules in use. " + gemini.path("detail").asString(""));
                case "DEGRADED" -> new Component("ai", "AI engine", State.DEGRADED,
                        "Gemini · " + model + " · last request failed, will retry");
                default -> new Component("ai", "AI engine", State.UP, "Gemini · " + model);
            };
        } catch (Exception e) {
            return new Component("ai", "AI engine", State.DEGRADED, "Unreachable: built-in rules in use");
        }
    }

    private Component checkN8n() {
        try {
            URI callback = URI.create(properties.n8n().callbackUrl());
            String origin = callback.getScheme() + "://" + callback.getAuthority();
            http.get().uri(origin + "/healthz").retrieve().toBodilessEntity();
            return new Component("n8n", "n8n", State.UP, "Receiving decisions");
        } catch (Exception e) {
            return new Component("n8n", "n8n", State.DOWN, "Unreachable: alerts and retries are paused");
        }
    }

    private AdminClient admin() {
        AdminClient client = adminClient;
        if (client == null) {
            synchronized (this) {
                if (adminClient == null) {
                    Map<String, Object> config = new java.util.HashMap<>(kafkaAdmin.getConfigurationProperties());
                    config.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, (int) TIMEOUT.toMillis());
                    config.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, (int) TIMEOUT.toMillis());
                    adminClient = AdminClient.create(config);
                }
                client = adminClient;
            }
        }
        return client;
    }

    @Override
    public void destroy() {
        checks.shutdownNow();
        if (adminClient != null) {
            adminClient.close(Duration.ofSeconds(2));
        }
    }
}
