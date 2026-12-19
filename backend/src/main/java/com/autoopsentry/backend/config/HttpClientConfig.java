package com.autoopsentry.backend.config;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class HttpClientConfig {

    @Bean
    RestClient aiEngineRestClient(SentinelProperties properties) {
        SentinelProperties.AiEngine ai = properties.aiEngine();
        return RestClient.builder()
                .baseUrl(ai.baseUrl())
                .requestFactory(requestFactory(ai.connectTimeout(), ai.readTimeout()))
                .build();
    }

    @Bean
    RestClient n8nRestClient(SentinelProperties properties) {
        Duration timeout = properties.n8n().timeout();
        return RestClient.builder()
                .requestFactory(requestFactory(timeout, timeout))
                .build();
    }

    private static JdkClientHttpRequestFactory requestFactory(Duration connect, Duration read) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(connect)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(read);
        return factory;
    }
}
