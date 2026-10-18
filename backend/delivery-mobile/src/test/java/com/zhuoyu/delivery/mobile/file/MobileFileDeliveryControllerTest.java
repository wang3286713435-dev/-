package com.zhuoyu.delivery.mobile.file;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState;
import java.time.Instant;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MobileFileDeliveryControllerTest {

    private MobileFeatureGate features;
    private MobilePrincipalAccessor principals;
    private MobileFileDeliveryService service;
    private CurrentMobileSession current;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        features = mock(MobileFeatureGate.class);
        principals = mock(MobilePrincipalAccessor.class);
        service = mock(MobileFileDeliveryService.class);
        current = new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L),
            new MobileSessionIdentity(9L, "wx-device-1")
        );
        when(principals.requireCurrent()).thenReturn(current);
        mockMvc = MockMvcBuilders.standaloneSetup(
            new MobileFileDeliveryController(features, principals, service)
        ).build();
    }

    @Test
    void exposesOpaquePreparationRoutesWithoutProviderLocations() throws Exception {
        FileDeliveryDtos.DeliveryPreparation preparation = preparation();
        when(service.prepare(current, 503L, "lfh_file_opaque")).thenReturn(preparation);
        when(service.read(current, 503L, preparation.preparationId())).thenReturn(preparation);

        mockMvc.perform(post(
                "/api/mobile/v1/projects/503/files-v2/files/lfh_file_opaque/delivery-preparations"
            ))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.fileId").value("lfh_file_opaque"))
            .andExpect(jsonPath("$.data.revisionId").value("lrh_revision_opaque"))
            .andExpect(jsonPath("$.data.checksum").value("a".repeat(64)))
            .andExpect(jsonPath("$.data.bucket").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        mockMvc.perform(get(
                "/api/mobile/v1/projects/503/files-v2/delivery-preparations/"
                    + preparation.preparationId()
            ))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));

        verify(features, org.mockito.Mockito.times(2)).requireMobile();
    }

    @Test
    void resolvesAReusableShareThroughTheFrozenMobileRoute() throws Exception {
        FileDeliveryDtos.ShareResolveResult resolved = new FileDeliveryDtos.ShareResolveResult(
            new FileDeliveryDtos.ShareGrant(
                "share-1", "503", "lfh_file_opaque", "lrh_revision_opaque",
                "a".repeat(64), "handover.pdf", 4096L, "application/pdf",
                "2026-08-21T00:00:00Z", 10, 0,
                com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryShareState.ACTIVE,
                com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryCacheState.READY,
                "2026-08-18T00:00:00Z"
            ),
            "https://download.zhuoyusmart.top/s/opaque-token", "123456", true
        );
        when(service.resolveShare(
            org.mockito.ArgumentMatchers.eq(current),
            org.mockito.ArgumentMatchers.eq(503L),
            org.mockito.ArgumentMatchers.eq("lfh_file_opaque"),
            org.mockito.ArgumentMatchers.any(FileDeliveryDtos.ShareCreateRequest.class),
            org.mockito.ArgumentMatchers.eq("share-resolve-001")
        )).thenReturn(resolved);

        mockMvc.perform(post(
                "/api/mobile/v1/projects/503/files-v2/files/lfh_file_opaque/shares:resolve"
            )
            .header("Idempotency-Key", "share-resolve-001")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"revisionId":"lrh_revision_opaque","checksum":"%s",
                 "expiresInDays":3,"maxDownloads":10}
                """.formatted("a".repeat(64))))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.reused").value(true))
            .andExpect(jsonPath("$.data.extractCode").value("123456"));
    }

    @Test
    void retriesPreparationThroughTheFrozenOpaqueShareRoute() throws Exception {
        FileDeliveryDtos.ShareGrant grant = new FileDeliveryDtos.ShareGrant(
            "share-1", "503", "lfh_file_opaque", "lrh_revision_opaque",
            "a".repeat(64), "handover.pdf", 4096L, "application/pdf",
            null, 10, 0,
            com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryShareState.PENDING_CACHE,
            com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryCacheState.QUEUED,
            "2026-08-18T00:00:00Z"
        );
        when(service.retryPreparation(current, 503L, "share-1")).thenReturn(grant);

        mockMvc.perform(post(
                "/api/mobile/v1/projects/503/files-v2/shares/share-1:retry-preparation"
            ))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.shareId").value("share-1"))
            .andExpect(jsonPath("$.data.state").value("PENDING_CACHE"));

        verify(service).retryPreparation(current, 503L, "share-1");
    }

    private static FileDeliveryDtos.DeliveryPreparation preparation() {
        String now = Instant.parse("2026-08-11T00:00:00Z").toString();
        return new FileDeliveryDtos.DeliveryPreparation(
            "00000000-0000-0000-0000-000000000091",
            "503",
            "lfh_file_opaque",
            "lrh_revision_opaque",
            "a".repeat(64),
            FileDeliveryPreparationState.QUEUED,
            false,
            0L,
            1024L,
            0,
            null,
            now,
            now
        );
    }
}
