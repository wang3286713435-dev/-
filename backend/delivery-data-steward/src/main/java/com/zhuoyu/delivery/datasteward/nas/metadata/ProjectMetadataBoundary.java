package com.zhuoyu.delivery.datasteward.nas.metadata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PythonPinnedDirectoryPort;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Explicit, pinned helper configuration. Construction starts no process and performs no NAS I/O. */
@Component
public final class ProjectMetadataBoundary {
    private final PinnedDirectoryPort directories;
    private final ProjectMetadataFileStore store;
    public ProjectMetadataBoundary(ObjectMapper mapper,FileWorkGate gate,
        @Value("${delivery.nas.initialization.inventory.helper:}") String directoryHelper,
        @Value("${delivery.nas.initialization.inventory.helper-sha256:}") String directorySha,
        @Value("${delivery.nas.initialization.metadata.helper:}") String metadataHelper,
        @Value("${delivery.nas.initialization.metadata.helper-sha256:}") String metadataSha,
        @Value("${delivery.nas.initialization.inventory.python:}") String python,
        @Value("${delivery.nas.initialization.inventory.python-sha256:}") String pythonSha,
        @Value("${delivery.nas.initialization.inventory.timeout-ms:5000}") long timeout) {
        directories=new PythonPinnedDirectoryPort(mapper,Path.of(directoryHelper),directorySha,Path.of(python),pythonSha,Duration.ofMillis(timeout),gate);
        store=new ProjectMetadataFileStore(new ProjectMetadataCodec(mapper),new PythonProjectMetadataIoPort(mapper,Path.of(metadataHelper),metadataSha,
            Path.of(python),pythonSha,Duration.ofMillis(timeout),gate));
    }
    public ProjectMetadataFileStore store(){return store;}
    public void requireEmpty(PinnedDirectoryPort.AdmittedRoot root) throws MetadataFailure {
        try {
            var before=directories.read(root,"",List.of(),null,1,100_000);
            if(before.childCount()!=0 || !before.entries().isEmpty())throw new MetadataFailure(MetadataFailure.Reason.DIRECTORY_NOT_EMPTY);
            var after=directories.read(root,"",List.of(),null,1,100_000);
            if(!before.equals(after))throw new MetadataFailure(MetadataFailure.Reason.SOURCE_CHANGED);
        }catch(MetadataFailure failure){throw failure;}
        catch(java.io.IOException unavailable){throw new MetadataFailure(MetadataFailure.Reason.SOURCE_UNAVAILABLE);}
    }
}
