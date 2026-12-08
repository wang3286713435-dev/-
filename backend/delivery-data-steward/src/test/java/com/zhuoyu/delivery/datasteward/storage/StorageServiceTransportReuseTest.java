package com.zhuoyu.delivery.datasteward.storage;

import com.sun.net.httpserver.HttpServer;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class StorageServiceTransportReuseTest {
    @Test @Timeout(10)
    void sharesConnectionsAcrossTimeoutsButUsesEachRequestsEndpointAndCredentials() throws Exception {
        var firstRequests = new CopyOnWriteArrayList<Request>();
        var otherRequests = new CopyOnWriteArrayList<Request>();
        var first = serve(firstRequests, "first");
        var other = serve(otherRequests, "other");
        try {
            var storage = new StorageService(new StorageProperties(), mock(NamedParameterJdbcTemplate.class));
            var provider = new StorageProperties.ObjectStorageProvider();
            provider.setEndpoint(endpoint(first));
            provider.setAccessKey("first-test-key");
            provider.setSecretKey("first-test-secret");
            assertThat(read(storage.minioClient(provider, Duration.ofSeconds(3)))).isEqualTo("first");

            provider.setAccessKey("rotated-test-key");
            provider.setSecretKey("rotated-test-secret");
            assertThat(read(storage.minioClient(provider, Duration.ofSeconds(8)))).isEqualTo("first");
            assertThat(firstRequests).hasSize(2);
            assertThat(firstRequests.get(1).clientPort()).isEqualTo(firstRequests.get(0).clientPort());
            assertThat(firstRequests.get(0).authorization()).contains("Credential=first-test-key/");
            assertThat(firstRequests.get(1).authorization()).contains("Credential=rotated-test-key/");

            provider.setEndpoint(endpoint(other));
            assertThat(read(storage.minioClient(provider, Duration.ofSeconds(8)))).isEqualTo("other");
            assertThat(otherRequests).hasSize(1);
            assertThat(otherRequests.get(0).authorization()).contains("Credential=rotated-test-key/");
        } finally {
            first.stop(0);
            other.stop(0);
        }
    }

    private static String read(MinioClient client) throws Exception {
        var request = GetObjectArgs.builder().region("us-east-1").bucket("test-models").object("model.ifc").build();
        try (var response = client.getObject(request)) {
            return new String(response.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String endpoint(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static HttpServer serve(List<Request> requests, String content) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] body = content.getBytes(StandardCharsets.UTF_8);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(new Request(exchange.getRemoteAddress().getPort(), exchange.getRequestHeaders().getFirst("Authorization")));
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        return server;
    }

    private record Request(int clientPort, String authorization) {}
}
