package io.braineous.dd.llm.orchestra.def.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class KafkaDDHttpPublisherTest {

    @Test
    public void requestTargetsIngestionWithJsonContentType() {

        KafkaDDHttpPublisher publisher = new KafkaDDHttpPublisher(
                KafkaDDHttpPublisher.DEFAULT_INGESTION_URL,
                HttpClient.newHttpClient());
        String body = "{\"description\":\"tx-json\"}";

        HttpRequest request = publisher.request(body);

        assertEquals("http://localhost:8081/api/ingestion", request.uri().toString());
        assertEquals("POST", request.method());
        assertEquals("application/json", request.headers().firstValue("Content-Type").orElse(""));
        assertTrue(request.bodyPublisher().isPresent());
    }

    @Test
    public void publishLogsStatusAndResponseBodyWhenNon2xx() throws Exception {

        String responseBody = "<html><body><h1>Resource not found</h1></body></html>";
        String requestPayload = "{\"description\":\"cognitive-payload-do-not-log\"}";
        byte[][] received = new byte[1][];
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/ingestion", exchange -> {
            received[0] = exchange.getRequestBody().readAllBytes();
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(404, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/ingestion";
            KafkaDDHttpPublisher publisher = new KafkaDDHttpPublisher(url, HttpClient.newHttpClient());
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            PrintStream original = System.out;
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            try {
                publisher.publish(requestPayload);
            } finally {
                System.setOut(original);
            }

            String log = captured.toString(StandardCharsets.UTF_8);
            assertEquals(requestPayload, new String(received[0], StandardCharsets.UTF_8));
            assertTrue(log.contains(url + " status=404 body=" + responseBody));
            assertFalse(log.contains("cognitive-payload-do-not-log"));
        } finally {
            server.stop(0);
        }
    }
}
