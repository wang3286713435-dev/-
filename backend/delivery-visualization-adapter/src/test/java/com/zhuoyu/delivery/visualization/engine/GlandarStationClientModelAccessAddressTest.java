package com.zhuoyu.delivery.visualization.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class GlandarStationClientModelAccessAddressTest {

    @Test
    void ignoresReturnedHostAndBuildsAnEncodedAddressFromConfiguredStationBase() throws Exception {
        GlandarEngineSettings settings = mock(GlandarEngineSettings.class);
        when(settings.stationApiBase()).thenReturn("http://127.0.0.1:28086");
        GlandarStationClient client = new GlandarStationClient(settings, new ObjectMapper());

        String normalized = invokeNormalize(
            client,
            "模型 name#1",
            "http://169.254.169.254/latest/meta-data/iam/security-credentials"
        );

        assertThat(normalized).isEqualTo(
            "http://127.0.0.1:28086/Tools/output/model/%E6%A8%A1%E5%9E%8B%20name%231/root.glt"
        );
        assertThat(normalized).doesNotContain("169.254.169.254");
    }

    private String invokeNormalize(
        GlandarStationClient client,
        String lightweightName,
        String returnedAddress
    ) throws Exception {
        Method method = GlandarStationClient.class.getDeclaredMethod(
            "normalizeModelAccessAddress", String.class, String.class
        );
        method.setAccessible(true);
        return (String) method.invoke(client, lightweightName, returnedAddress);
    }
}
