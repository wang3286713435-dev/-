package com.zhuoyu.delivery.datasteward.storage;

import io.minio.MinioClient;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import static org.mockito.Mockito.mock;

/** Test-only bridge; does not create or expose delete capabilities. */
public class CleanupTestStorageService extends StorageService {
    private final MinioClient client;
    public CleanupTestStorageService(StorageProperties properties, MinioClient client) {
        super(properties,mock(NamedParameterJdbcTemplate.class));
        this.client=client;
    }
    @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider config) { return client; }
    @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider config, java.time.Duration timeout) { return client; }
}
