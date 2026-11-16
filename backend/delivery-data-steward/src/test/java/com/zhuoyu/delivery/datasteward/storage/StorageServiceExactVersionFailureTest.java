package com.zhuoyu.delivery.datasteward.storage;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.MinioClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.List;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorageServiceExactVersionFailureTest {
    private static final String HASH = "ab".repeat(32);
    private final NamedParameterJdbcTemplate db = mock(NamedParameterJdbcTemplate.class);
    private final byte[] body = "demo".getBytes(StandardCharsets.UTF_8);
    private int status = 200;
    private long expectedSize = body.length;
    private boolean s3Identity = true;
    private HttpServer server;
    private MinioClient client;
    private StorageService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rehearsal/model", this::respond);
        server.start();
        var config = new StorageProperties();
        var minio = config.getMinio();
        minio.setEnabled(true);
        minio.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        minio.setAccessKey("fixture");
        minio.setSecretKey("fixturetest");
        client = MinioClient.builder().endpoint(minio.getEndpoint()).credentials("fixture", "fixturetest")
            .region("us-east-1").httpClient(new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()).build();
        service = new StorageService(config, db) {
            @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider unused) { return client; }
        };
        when(db.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(call -> {
                ResultSet row = mock(ResultSet.class);
                when(row.getLong("id")).thenReturn(11L);
                when(row.getLong("storage_object_id")).thenReturn(22L);
                when(row.getString("storage_state")).thenReturn("OBJECT_STORED");
                when(row.getString("checksum")).thenReturn(HASH);
                when(row.getObject("size_bytes", Long.class)).thenReturn(expectedSize);
                when(row.getString("provider")).thenReturn("MINIO");
                when(row.getString("bucket")).thenReturn("rehearsal");
                when(row.getString("object_key")).thenReturn("model");
                return List.of(call.<RowMapper<?>>getArgument(2).mapRow(row, 0));
            });
        when(db.update(anyString(), any(MapSqlParameterSource.class))).thenReturn(1);
    }

    @AfterEach void stop() { server.stop(0); }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Content-Type", "application/octet-stream");
            if (s3Identity) headers.set("x-amz-request-id", "fixture-request");
            if (status != 200) {
                exchange.sendResponseHeaders(status, -1);
                return;
            }
            headers.set("ETag", "\"012345678901234567890123456789ab\"");
            headers.set("Last-Modified", "Mon, 16 Nov 2026 08:00:00 GMT");
            if ("HEAD".equals(exchange.getRequestMethod())) {
                headers.set("Content-Length", String.valueOf(body.length));
                exchange.sendResponseHeaders(200, -1);
                return;
            }
            boolean range = exchange.getRequestHeaders().getFirst("Range") != null;
            if (range) headers.set("Content-Range", "bytes 0-0/" + body.length);
            int length = range ? 1 : body.length;
            exchange.sendResponseHeaders(range ? 206 : 200, length);
            exchange.getResponseBody().write(body, 0, length);
        }
    }

    private StorageService.StoredResource open() {
        return service.openExactObjectVersion(1L, 11L, HASH, "application/octet-stream");
    }

    private void assertTemporary() {
        assertThatThrownBy(this::open).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(ex.getCode()).isEqualTo("STORAGE_OBJECT_READ_TEMPORARILY_UNAVAILABLE");
        });
        verify(db, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    private void assertRepair() {
        assertThatThrownBy(this::open).isInstanceOfSatisfying(BusinessException.class, ex ->
            assertThat(ex.getCode()).isEqualTo("OBJECT_BODY_UNAVAILABLE"));
        verify(db).update(contains("storage_state = 'OBJECT_REPAIR_REQUIRED'"), argThat((MapSqlParameterSource p) ->
            Long.valueOf(11).equals(p.getValue("objectVersionId")) && Long.valueOf(22).equals(p.getValue("storageObjectId"))));
    }

    @ParameterizedTest @ValueSource(ints = {502, 503, 403})
    void temporaryServiceFailuresDoNotBlockTheNextRead(int upstreamStatus) throws Exception {
        status = upstreamStatus;
        assertTemporary();
        status = 200;
        try (var stream = open().resource().getInputStream()) {
            assertThat(stream.readAllBytes()).isEqualTo(body);
        }
    }

    @Test void timeoutIsRetryable() throws Exception {
        client = mock(MinioClient.class);
        when(client.statObject(any())).thenThrow(new SocketTimeoutException("simulated timeout"));
        assertTemporary();
    }

    @Test void proxy404IsNotEvidenceOfAMissingObject() {
        s3Identity = false;
        status = 404;
        assertTemporary();
    }

    @Test void authoritativeMissingKeyMarksOnlyTheFixedVersion() {
        status = 404;
        assertRepair();
    }

    @Test void aSizeMismatchOnAnUnidentifiedGatewayResponseStaysRetryable() {
        expectedSize++;
        s3Identity = false;
        assertTemporary();
    }

    @Test void aMismatchedTicketChecksumIsStillRejectedWithoutRepair() {
        assertThatThrownBy(() -> service.openExactObjectVersion(1L, 11L, "dc".repeat(32), null))
            .isInstanceOfSatisfying(BusinessException.class, ex ->
                assertThat(ex.getCode()).isEqualTo("STORAGE_OBJECT_VERSION_CHECKSUM_MISMATCH"));
        verify(db, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test void sharedArtifactReadsRetainTheirExistingFailureContract() {
        status = 502;
        assertThatThrownBy(() -> service.openStoredObject(22L, null))
            .isInstanceOfSatisfying(BusinessException.class, ex -> {
                assertThat(ex.getStatus()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
                assertThat(ex.getCode()).isEqualTo("ASSET_OBJECT_NOT_READABLE");
            });
        verify(db, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test void differentObjectLengthMarksOnlyTheFixedVersion() {
        expectedSize++;
        assertRepair();
    }

    @Test void concurrentVersionChangeDoesNotClaimRepairWasRecorded() {
        status = 404;
        when(db.update(anyString(), any(MapSqlParameterSource.class))).thenReturn(0);
        assertThatThrownBy(this::open).isInstanceOfSatisfying(BusinessException.class, ex ->
            assertThat(ex.getCode()).isEqualTo("STORAGE_OBJECT_VERSION_NOT_READABLE"));
    }
}
