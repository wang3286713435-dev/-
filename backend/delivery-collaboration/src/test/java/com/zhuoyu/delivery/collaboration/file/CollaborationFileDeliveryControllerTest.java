package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDownloadMode;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import org.junit.jupiter.api.Test;

class CollaborationFileDeliveryControllerTest {

    @Test
    void exposesTheUnifiedCurrentDownloadDecision() {
        CollaborationFileDeliveryService service = mock(CollaborationFileDeliveryService.class);
        FileDeliveryDtos.UnifiedDownloadDecision expected =
            new FileDeliveryDtos.UnifiedDownloadDecision(
                "503", "lfh_file", "lrh_revision", "a".repeat(64),
                FileDeliveryDownloadMode.DIRECT,
                "/api/collaboration/asset-content/ticket", "2026-08-22T04:05:00Z",
                true, null, null, "直接下载"
            );
        when(service.decideDownload(
            503L, "lfh_file", "workspace", "request-key-001"
        )).thenReturn(expected);
        CollaborationFileDeliveryController controller =
            new CollaborationFileDeliveryController(service);

        var response = controller.decideDownload(
            503L, "lfh_file", "workspace", "request-key-001"
        );

        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data()).isSameAs(expected);
    }
}
