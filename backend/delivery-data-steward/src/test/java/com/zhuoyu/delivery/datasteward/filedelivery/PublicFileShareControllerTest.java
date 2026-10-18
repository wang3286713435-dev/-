package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryShareState;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PublicFileShareControllerTest {

    private FileShareApplicationService shares;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        shares = mock(FileShareApplicationService.class);
        mvc = MockMvcBuilders.standaloneSetup(new PublicFileShareController(shares))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void exposesOnlyPublicMetadataWithNoStoreAndNoProviderLocation() throws Exception {
        when(shares.publicSummary(anyString(), anyString())).thenReturn(
            new FileDeliveryDtos.PublicShareSummary(
                "opaque-share", "交付文件.pdf", 4096L, "application/pdf",
                "2026-08-14T00:00:00Z", 10, FileDeliveryShareState.ACTIVE, true
            )
        );

        mvc.perform(get("/api/public/file-shares/public-token")
                .header(HttpHeaders.USER_AGENT, "isolated-browser"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().string("Referrer-Policy", "no-referrer"))
            .andExpect(jsonPath("$.data.fileName").value("交付文件.pdf"))
            .andExpect(jsonPath("$.data.objectKey").doesNotExist())
            .andExpect(jsonPath("$.data.bucket").doesNotExist())
            .andExpect(jsonPath("$.data.storageUri").doesNotExist());
    }

    @Test
    void extractionCreatesAShortAccessSessionWithoutEchoingTheCode() throws Exception {
        when(shares.access(anyString(), anyString(), anyString())).thenReturn(
            new FileDeliveryDtos.ShareAccessSession(
                "short-access-session", "opaque-share", "交付文件.pdf", 4096L,
                "application/pdf", "2026-08-11T00:10:00Z"
            )
        );

        mvc.perform(post("/api/public/file-shares/public-token/access-sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"extractCode\":\"123456\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.accessSessionId").value("short-access-session"))
            .andExpect(jsonPath("$.data.extractCode").doesNotExist());

        verify(shares).access(anyString(), anyString(), anyString());
    }

    @Test
    void recordsOnlyAnExplicitSuccessfulCosReadReceipt() throws Exception {
        when(shares.publicSummary(anyString(), anyString())).thenReturn(
            new FileDeliveryDtos.PublicShareSummary(
                "opaque-share", "交付文件.pdf", 4096L, "application/pdf",
                "2026-08-14T00:00:00Z", 9, FileDeliveryShareState.ACTIVE, true
            )
        );
        when(shares.recordSuccessfulDownload(anyString(), anyString(), org.mockito.ArgumentMatchers.eq(4096L)))
            .thenReturn(new FileDeliveryDtos.ShareDownloadReceipt(true, 9));

        mvc.perform(post(
                "/api/public/file-shares/public-token/download-sessions/download-session:record-success"
            )
                .header(HttpHeaders.USER_AGENT, "isolated-browser")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"successfulBytes\":4096}"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.data.newlyCounted").value(true))
            .andExpect(jsonPath("$.data.remainingDownloads").value(9));

        verify(shares).recordSuccessfulDownload(
            anyString(), anyString(), org.mockito.ArgumentMatchers.eq(4096L)
        );
    }
}
