package com.zhuoyu.delivery.collaboration.file;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class UnifiedFileAccessControllerTest {

    private UnifiedFileAccessService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(UnifiedFileAccessService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new UnifiedFileAccessController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void currentPreviewReturnsOnlyOpaqueSameOriginTicket() throws Exception {
        String fileId = "lfh_6f0d5363-5487-4dd7-bf95-6d0700d78bc4";
        when(service.issueCurrent(503L, fileId, FileAction.PREVIEW, "workspace-token"))
            .thenReturn(new UnifiedFileDtos.FileAccessTicket(
                "503",
                fileId,
                "lrh_revision",
                FileAction.PREVIEW,
                "/api/collaboration/asset-content/opaque-ticket",
                "2026-07-24T04:05:00Z",
                true
            ));

        mockMvc.perform(post(
                "/api/collaboration/projects/503/files-v2/files/" + fileId + "/preview-tickets"
            )
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(jsonPath("$.data.projectId").value("503"))
            .andExpect(jsonPath("$.data.fileId").value(fileId))
            .andExpect(jsonPath("$.data.revisionId").value("lrh_revision"))
            .andExpect(jsonPath("$.data.action").value("PREVIEW"))
            .andExpect(jsonPath("$.data.contentPath")
                .value("/api/collaboration/asset-content/opaque-ticket"))
            .andExpect(jsonPath("$.data.rangeSupported").value(true))
            .andExpect(content().string(Matchers.not(Matchers.containsString("/Volumes"))))
            .andExpect(content().string(Matchers.not(Matchers.containsString("bucket"))))
            .andExpect(content().string(Matchers.not(Matchers.containsString("objectKey"))))
            .andExpect(content().string(Matchers.not(Matchers.containsString("storageUri"))));

        verify(service).issueCurrent(503L, fileId, FileAction.PREVIEW, "workspace-token");
    }

    @Test
    void explicitRevisionDownloadKeepsOpaqueRevisionIdentity() throws Exception {
        String fileId = "lfh_file";
        String revisionId = "lrh_revision";
        when(service.issueRevision(
            503L,
            fileId,
            revisionId,
            FileAction.DOWNLOAD,
            "workspace-token"
        )).thenReturn(new UnifiedFileDtos.FileAccessTicket(
            "503",
            fileId,
            revisionId,
            FileAction.DOWNLOAD,
            "/api/collaboration/asset-content/opaque-ticket",
            "2026-07-24T04:05:00Z",
            true
        ));

        mockMvc.perform(post(
                "/api/collaboration/projects/503/files-v2/files/" + fileId
                    + "/revisions/" + revisionId + "/download-tickets"
            )
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.fileId").value(fileId))
            .andExpect(jsonPath("$.data.revisionId").value(revisionId))
            .andExpect(jsonPath("$.data.action").value("DOWNLOAD"));

        verify(service).issueRevision(
            503L,
            fileId,
            revisionId,
            FileAction.DOWNLOAD,
            "workspace-token"
        );
    }
}
