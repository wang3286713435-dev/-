package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ResumableUploadControllerTest {

    private ResumableUploadFacade uploads;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        SecurityPrincipalAccessor principals = mock(SecurityPrincipalAccessor.class);
        uploads = mock(ResumableUploadFacade.class);
        when(principals.requireCurrentPrincipal()).thenReturn(
            new AuthenticatedPrincipal(7L, "project.owner", 503L)
        );
        mockMvc = MockMvcBuilders.standaloneSetup(new ResumableUploadController(principals, uploads))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void createsAnOpaqueUploadSessionWithoutLeakingLedgerIds() throws Exception {
        when(uploads.prepare(any())).thenReturn(new ResumableUploadFacade.UploadSessionView(
            "bf7037d0-7ddc-45b6-b809-887d50326a31", "503", "PREPARED", Instant.parse("2026-08-10T12:00:00Z"),
            List.of(new ResumableUploadFacade.UploadEntryView(
                1, "图纸/平面图.pdf", "平面图.pdf", "application/pdf", "PREPARED", 1024L, 32L * 1024L * 1024L, 1, List.of(), "ldh_root_503"
            ))
        ));

        mockMvc.perform(post("/api/data-steward/projects/503/uploads")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "idempotencyKey": "browser-request-1",
                      "entries": [{
                        "targetDirectoryId": "ldh_root_503",
                        "requestedRelativePath": "图纸/平面图.pdf",
                        "originalName": "平面图.pdf",
                        "contentType": "application/pdf",
                        "declaredSizeBytes": 1024
                      }]
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.sessionId").value("bf7037d0-7ddc-45b6-b809-887d50326a31"))
            .andExpect(jsonPath("$.data.entries[0].entryOrdinal").value(1))
            .andExpect(jsonPath("$.data.entries[0].entryId").doesNotExist())
            .andExpect(jsonPath("$.data.entries[0].storageObjectId").doesNotExist())
            .andExpect(jsonPath("$.data.entries[0].objectKey").doesNotExist())
            .andExpect(jsonPath("$.data.entries[0].targetDirectoryId").value("ldh_root_503"));

        verify(uploads).prepare(any(ResumableUploadFacade.PrepareRequest.class));
    }

    @Test
    void storesAPartWithTheOpaqueEntryOrdinalOnly() throws Exception {
        when(uploads.storePart(any(), any())).thenReturn(new ResumableUploadFacade.UploadPartView(
            1, 1024L, false, "UPLOADING"
        ));

        mockMvc.perform(put("/api/data-steward/projects/503/uploads/bf7037d0-7ddc-45b6-b809-887d50326a31/entries/1/parts/1")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Upload-Part-Checksum", "a".repeat(64))
                .header("X-Upload-Content-Type", "application/pdf")
                .content("small PDF part"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.partNumber").value(1))
            .andExpect(jsonPath("$.data.receivedBytes").value(1024))
            .andExpect(jsonPath("$.data.partId").doesNotExist())
            .andExpect(jsonPath("$.data.storageObjectId").doesNotExist())
            .andExpect(jsonPath("$.data.checksum").doesNotExist());

        verify(uploads).storePart(any(ResumableUploadFacade.StorePartRequest.class), any());
    }

    @Test
    void resolvesALegacyBrowserPathToAnOpaqueUploadTarget() throws Exception {
        when(uploads.resolveDataHubTarget(any())).thenReturn(
            new ResumableUploadFacade.UploadTargetView("ldh_" + "b".repeat(64))
        );

        mockMvc.perform(post("/api/data-steward/projects/503/uploads/upload-targets:resolve")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"directoryPath\":\"图纸/施工图\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.targetDirectoryId").value("ldh_" + "b".repeat(64)))
            .andExpect(jsonPath("$.data.directoryId").doesNotExist());

        verify(uploads).resolveDataHubTarget(any(ResumableUploadFacade.ResolveTargetRequest.class));
    }

    @Test
    void exposesResumableProgressAndLifecycleWithoutInternalLedgerIds() throws Exception {
        ResumableUploadFacade.UploadSessionView paused = new ResumableUploadFacade.UploadSessionView(
            "bf7037d0-7ddc-45b6-b809-887d50326a31", "503", "PAUSED", Instant.parse("2026-08-10T12:00:00Z"),
            List.of(new ResumableUploadFacade.UploadEntryView(
                1, "图纸/平面图.pdf", "平面图.pdf", "application/pdf", "UPLOADING", 1024L, 512L, 2, List.of(1), "ldh_" + "c".repeat(64)
            ))
        );
        when(uploads.readSession(any())).thenReturn(paused);
        when(uploads.changeSessionState(any())).thenReturn(paused);

        mockMvc.perform(get("/api/data-steward/projects/503/uploads/bf7037d0-7ddc-45b6-b809-887d50326a31"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.entries[0].receivedPartNumbers[0]").value(1))
            .andExpect(jsonPath("$.data.entries[0].entryId").doesNotExist());

        mockMvc.perform(post("/api/data-steward/projects/503/uploads/bf7037d0-7ddc-45b6-b809-887d50326a31:pause"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("PAUSED"));

        verify(uploads).changeSessionState(any(ResumableUploadFacade.ChangeSessionStateRequest.class));
    }
}
