package io.braineous.dd.llm.orchestra.def.service;

import ai.braineous.rag.prompt.observe.Console;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@ApplicationScoped
class KafkaDDHttpPublisher implements BeamResultPublisher {

    static final String DEFAULT_INGESTION_URL = "http://localhost:8081/api/ingestion";

    private final String ingestionUrl;
    private final HttpClient httpClient;

    @Inject
    KafkaDDHttpPublisher(
            @ConfigProperty(name = "orchestra.kafkadd.ingestion-url", defaultValue = DEFAULT_INGESTION_URL)
            String ingestionUrl) {
        this(ingestionUrl, HttpClient.newHttpClient());
    }

    KafkaDDHttpPublisher(String ingestionUrl, HttpClient httpClient) {
        this.ingestionUrl = ingestionUrl;
        this.httpClient = httpClient;
    }

    @Override
    public void publish(String jsonBody) {
        try {
            HttpResponse<String> response = this.httpClient.send(
                    request(jsonBody),
                    HttpResponse.BodyHandlers.ofString());
            String observed = this.ingestionUrl + " status=" + response.statusCode();
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                observed = observed + " body=" + response.body();
            }
            Console.log("workflow.completion.kafkadd.status", observed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    HttpRequest request(String jsonBody) {
        return HttpRequest.newBuilder()
                .uri(URI.create(this.ingestionUrl))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
    }
}
