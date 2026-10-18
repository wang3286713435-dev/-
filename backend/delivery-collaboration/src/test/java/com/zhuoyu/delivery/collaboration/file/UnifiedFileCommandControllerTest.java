package com.zhuoyu.delivery.collaboration.file;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.util.List;
import java.util.Set;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class UnifiedFileCommandControllerTest {

    private UnifiedFileCommandService service;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = mock(UnifiedFileCommandService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new UnifiedFileCommandController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void createDirectoryUsesOpaqueParentAndNoStore() throws Exception {
        when(service.createDirectory(any(), any(), any(), any()))
            .thenReturn(result(FileAction.CREATE_DIR));

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/directories")
                .header("X-Collaboration-Session", "workspace-token")
                .header("Idempotency-Key", "mkdir-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(
                    new UnifiedFileCommandDtos.CreateDirectoryRequest("ldh_parent", "图纸", 3L)
                )))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.projectId").value("503"))
            .andExpect(jsonPath("$.data.resource.identity.directoryId").value("cdh_result"))
            .andExpect(jsonPath("$.data.directoryInternalId").doesNotExist())
            .andExpect(jsonPath("$.data.nasPath").doesNotExist());
    }

    @Test
    void uploadPartStreamsBinaryThroughSharedStateMachine() throws Exception {
        when(service.storeUploadPart(
            eq(503L), eq("workspace-token"), eq("upload-session"), eq(1), eq(2), eq("sha256"),
            eq("application/pdf"), eq(3L), any()
        )).thenReturn(new UnifiedFileCommandDtos.UploadPart(2, 3L, false, "UPLOADING"));

        mockMvc.perform(put(
                "/api/collaboration/projects/503/files-v2/uploads/upload-session/entries/1/parts/2"
            )
                .header("X-Collaboration-Session", "workspace-token")
                .header("X-Upload-Part-Checksum", "sha256")
                .header("X-Upload-Content-Type", "application/pdf")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .content(new byte[] {1, 2, 3}))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.partNumber").value(2))
            .andExpect(jsonPath("$.data.receivedBytes").value(3));
    }

    @Test
    void trashAndChangesKeepOpaqueIdentifiers() throws Exception {
        when(service.trash(503L, "workspace-token", null, 50)).thenReturn(
            new UnifiedFileCommandDtos.TrashPage(
                List.of(new UnifiedFileCommandDtos.TrashEntry(
                    "trh_opaque", "FILE", "图纸.pdf", "QUARANTINED", null,
                    "2026-09-16T00:00:00Z", "2026-08-16T00:00:00Z", 1L
                )),
                null,
                false
            )
        );
        when(service.changes(503L, "workspace-token", null, 50)).thenReturn(
            new UnifiedFileCommandDtos.ProjectChanges(List.of(), "cursor", null, false, false)
        );

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/trash")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].trashEntryId").value("trh_opaque"))
            .andExpect(jsonPath("$.data.items[0].fileId").doesNotExist())
            .andExpect(jsonPath("$.data.items[0].originalPath").doesNotExist());

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/changes")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.nextCursor").value("cursor"));
    }

    @Test
    void copyRequiresHeaderIdempotencyKey() throws Exception {
        when(service.copyFile(any(), any(), any(), any(), any())).thenReturn(result(FileAction.COPY));

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/files/cfh_file:copy")
                .header("X-Collaboration-Session", "workspace-token")
                .header("Idempotency-Key", "copy-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(
                    new UnifiedFileCommandDtos.CopyFileRequest("cdh_target", null, 4L, 2L)
                )))
            .andExpect(status().isOk());

        verify(service).copyFile(
            503L,
            "workspace-token",
            "cfh_file",
            "copy-001",
            new UnifiedFileCommandDtos.CopyFileRequest("cdh_target", null, 4L, 2L)
        );
    }

    @Test
    void exposesVersionBatchDirectoryCopyAndZipRoutes() throws Exception {
        when(service.versions(503L, "workspace-token", "cfh_file"))
            .thenReturn(new UnifiedFileCommandDtos.FileVersionPage(
                "503", "cfh_file", "crh_current", 9L, List.of()
            ));
        when(service.switchCurrentVersion(any(), any(), any(), any(), any()))
            .thenReturn(result(FileAction.SWITCH_CURRENT));
        when(service.copyDirectory(any(), any(), any(), any(), any()))
            .thenReturn(task("DIRECTORY_COPY"));
        when(service.batch(any(), any(), any(), any()))
            .thenReturn(new UnifiedFileCommandDtos.BatchCommandResult(
                "503", "zpt_batch", "MOVE", List.of()
            ));
        when(service.prepareZip(any(), any(), any(), any()))
            .thenReturn(task("ZIP"));
        when(service.task(any(), any(), any())).thenReturn(task("ZIP"));
        when(service.cancelTask(any(), any(), any(), any())).thenReturn(task("ZIP"));
        when(service.zipDownloadTicket(any(), any(), any()))
            .thenReturn(new UnifiedFileCommandDtos.ZipDownloadTicket(
                "503", "zpt_task", "/api/collaboration/file-task-content/ticket", null, true
            ));

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/files/cfh_file/versions")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.fileRowVersion").value(9));

        mockMvc.perform(post(
                "/api/collaboration/projects/503/files-v2/files/cfh_file/revisions/crh_old:switch-current"
            )
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedFileRowVersion\":9}"))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/directories/cdh_source:copy")
                .header("X-Collaboration-Session", "workspace-token")
                .header("Idempotency-Key", "dircopy-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetDirectoryId\":\"cdh_target\",\"targetName\":\"副本\","
                    + "\"expectedSourceRowVersion\":2,\"expectedTargetRowVersion\":3}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.taskType").value("DIRECTORY_COPY"));

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/batch")
                .header("X-Collaboration-Session", "workspace-token")
                .header("Idempotency-Key", "batch-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"MOVE\",\"targetDirectoryId\":\"cdh_target\","
                    + "\"expectedTargetRowVersion\":3,\"items\":[]}"))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/zip-tasks")
                .header("X-Collaboration-Session", "workspace-token")
                .header("Idempotency-Key", "zip-00101")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"selections\":[]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.taskId").value("zpt_task"));

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/tasks/zpt_task")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/tasks/zpt_task:cancel")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedRowVersion\":1}"))
            .andExpect(status().isOk());

        mockMvc.perform(post(
                "/api/collaboration/projects/503/files-v2/zip-tasks/zpt_task/download-tickets"
            ).header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.contentPath").value(
                "/api/collaboration/file-task-content/ticket"
            ));
    }

    @Test
    void streamsZipTicketContentWithNoStoreAndRangeHeaders() throws Exception {
        byte[] bytes = new byte[] {1, 2, 3, 4};
        when(service.openZipContent(
            503L, "workspace-token", "opaque-ticket", "bytes=10-13"
        )).thenReturn(new UnifiedFileCommandGateway.ZipContent(
            new ByteArrayResource(bytes), "application/zip", 100L, 10L, 4L
        ));

        mockMvc.perform(get(
                "/api/collaboration/projects/503/files-v2/zip-content/opaque-ticket"
            )
                .header("X-Collaboration-Session", "workspace-token")
                .header("Range", "bytes=10-13"))
            .andExpect(status().isPartialContent())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().string("Accept-Ranges", "bytes"))
            .andExpect(header().string("Content-Range", "bytes 10-13/100"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(content().bytes(bytes));
    }

    private static UnifiedFileCommandDtos.FileTask task(String type) {
        return new UnifiedFileCommandDtos.FileTask(
            "503", "zpt_task", type, "PENDING", 1, 0, 0,
            10L, 0L, true, null, 1L, null, List.of(), List.of()
        );
    }

    private static UnifiedFileCommandDtos.CommandResult result(FileAction action) {
        return new UnifiedFileCommandDtos.CommandResult(
            "503",
            action,
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    "cdh_result", null, null, null, null, null, null, null
                ),
                "DIRECTORY",
                "ACTIVE",
                "NOT_APPLICABLE",
                Set.of(FileAction.VIEW),
                1L
            ),
            "图纸",
            "SUCCEEDED"
        );
    }
}
