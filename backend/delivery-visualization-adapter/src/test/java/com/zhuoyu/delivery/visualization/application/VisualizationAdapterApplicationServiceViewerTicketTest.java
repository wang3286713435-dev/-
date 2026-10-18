package com.zhuoyu.delivery.visualization.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetQualityApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.StatisticsApplicationService;
import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.datasteward.model.ModelIntegrationApplicationService;
import com.zhuoyu.delivery.datasteward.object.ManagedObjectApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService;
import com.zhuoyu.delivery.masterdata.section.application.SectionNodeApplicationService;
import com.zhuoyu.delivery.visualization.application.GlandarModelOutputAccessService.IssuedModelOutput;
import com.zhuoyu.delivery.visualization.engine.GlandarEngineSettings;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient.ModelOutputProbe;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository.LightweightJobRecord;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import com.zhuoyu.delivery.workcenter.delivery.DeliveryApplicationService;
import com.zhuoyu.delivery.workcenter.rectification.RectificationApplicationService;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class VisualizationAdapterApplicationServiceViewerTicketTest {

    @Test
    void readyJobTicketUsesControlledAssetUrlAndHidesModelDirectoryName() {
        LightweightJobRepository jobs = mock(LightweightJobRepository.class);
        GlandarEngineSettings settings = mock(GlandarEngineSettings.class);
        GlandarStationClient station = mock(GlandarStationClient.class);
        GlandarModelOutputAccessService modelOutputAccess = mock(GlandarModelOutputAccessService.class);
        LightweightJobRecord job = readyJob();
        when(jobs.findById(21L, 31L)).thenReturn(Optional.of(job));
        when(settings.provider()).thenReturn("GLANDAR");
        when(settings.readyForHandshake()).thenReturn(false);
        when(settings.stationWebBase()).thenReturn(null);
        when(station.probeModelOutput(job.modelAccessAddress())).thenReturn(new ModelOutputProbe(true, "ok"));
        when(modelOutputAccess.issue(7L, job)).thenReturn(new IssuedModelOutput(
            "abcdefghijklmnopqrstuvwxyzABCDEFGH123456789",
            Instant.parse("2026-07-13T12:15:00Z"),
            "/api/visualization-adapter/viewer-assets/abcdefghijklmnopqrstuvwxyzABCDEFGH123456789/root.glt"
        ));
        VisualizationAdapterApplicationService service = service(jobs, settings, station, modelOutputAccess);

        var response = service.lightweightViewerTicket(7L, 21L, "31");

        assertThat(response.viewerTicket()).isEqualTo("abcdefghijklmnopqrstuvwxyzABCDEFGH123456789");
        assertThat(response.modelAccessAddress()).startsWith("/api/visualization-adapter/viewer-assets/");
        assertThat(response.launchUrl()).isEqualTo(response.modelAccessAddress());
        assertThat(response.engineStaticBase())
            .isEqualTo("/api/visualization-adapter/glandar/static/ThreeJsEngine")
            .doesNotContain("station");
        assertThat(response.lightweightName()).isNull();
    }

    private VisualizationAdapterApplicationService service(
        LightweightJobRepository jobs,
        GlandarEngineSettings settings,
        GlandarStationClient station,
        GlandarModelOutputAccessService modelOutputAccess
    ) {
        return new VisualizationAdapterApplicationService(
            mock(ModelIntegrationApplicationService.class),
            mock(ManagedObjectApplicationService.class),
            mock(FileResourceApplicationService.class),
            mock(AssetApplicationService.class),
            mock(StatisticsApplicationService.class),
            mock(AssetQualityApplicationService.class),
            mock(DeliveryApplicationService.class),
            mock(RectificationApplicationService.class),
            mock(AuditLogApplicationService.class),
            mock(SectionNodeApplicationService.class),
            mock(ProjectAccessApplicationService.class),
            settings,
            station,
            jobs,
            mock(StorageService.class),
            modelOutputAccess,
            mock(RevisionPreviewSourceService.class),
            mock(RevisionContentAccessService.class)
        );
    }

    private LightweightJobRecord readyJob() {
        return new LightweightJobRecord(
            31L, 21L, 5L, 8L, "asset", "GLANDAR", 1, "ready-model", "unique",
            "READY", 100, "http://station:18086/Tools/output/model/ready-model/root.glt",
            true, null, null, null, 7L, Instant.parse("2026-07-13T10:00:00Z"),
            Instant.parse("2026-07-13T11:00:00Z")
        );
    }
}
