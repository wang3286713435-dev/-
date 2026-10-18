package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ObjectificationReadPortRealSourceGateContractTest {

    private static final Path SCRIPT = Path.of(
        "../../scripts/dev/check-bim-lw-objectification-read-port.sh"
    ).normalize();

    @Test
    void optInGateSuppliesEveryExactSourceBindingFieldWithoutStorageLocation()
        throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(occurrences(source, "revision.id, ':', source_binding.id"))
            .isEqualTo(2);
        assertThat(occurrences(source, "object_version.id, ':', storage_object.id"))
            .isEqualTo(2);
        assertThat(occurrences(source, "storage_object.object_version, ':'"))
            .isEqualTo(2);
        assertThat(occurrences(source, "revision.size_bytes, ':'"))
            .isEqualTo(2);
        assertThat(occurrences(source, "LOWER(revision.mime_type)"))
            .isEqualTo(2);
        assertThat(occurrences(source, "JOIN data_file_revisions revision"))
            .isEqualTo(2);
        assertThat(occurrences(source, "JOIN data_file_revision_objects source_binding"))
            .isEqualTo(2);
        assertThat(source)
            .doesNotContain("storage_object.bucket")
            .doesNotContain("storage_object.object_key");
    }

    private int occurrences(String source, String token) {
        return source.split(java.util.regex.Pattern.quote(token), -1).length - 1;
    }
}
