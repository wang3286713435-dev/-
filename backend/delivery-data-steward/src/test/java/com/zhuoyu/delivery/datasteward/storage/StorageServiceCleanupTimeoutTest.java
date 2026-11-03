package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import com.zhuoyu.delivery.datasteward.storage.cleanup.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class StorageServiceCleanupTimeoutTest {
    @Test @Timeout(5)
    void continuousResponseHeadersAreBoundedByCleanupCallTimeoutAndRedacted() throws Exception {
        try (var server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(2000);
            var sent=new AtomicInteger();
            Thread drip=new Thread(()-> {
                try(var socket=server.accept()) {
                    socket.setSoTimeout(1000);
                    var input=socket.getInputStream();
                    int matched=0;
                    byte[] boundary="\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
                    while(matched<4) {int next=input.read();if(next<0)return;matched=next==boundary[matched]?matched+1:0;}
                    var output=socket.getOutputStream();
                    output.write("HTTP/1.1 200 OK\r\nX-Slow: ".getBytes(StandardCharsets.US_ASCII));output.flush();
                    for(int i=0;i<100;i++) { output.write('a');output.flush();sent.incrementAndGet();Thread.sleep(15); }
                } catch(Exception expectedClientCancellation) { }
            },"cleanup-fixture-header-drip");
            drip.setDaemon(true);drip.start();
            var storage=new StorageProperties();var provider=storage.getMinio();
            provider.setEnabled(true);provider.setEndpoint("http://127.0.0.1:"+server.getLocalPort());
            provider.setAccessKey("fixture-access");provider.setSecretKey("fixture-secret");
            var props=new NasCopyCleanupProperties();props.setEnabled(true);props.setAllowedBuckets(Set.of("timeout-fixture"));props.setIoTimeoutMs(120);
            var adapter=new NasCopyCleanupMinioAdapter(storage,props,new StorageService(storage,mock(NamedParameterJdbcTemplate.class)),
                new com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate(
                    com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate.Mode.OPEN));
            var target=new NasCopyCleanupObjectPort.Target(1,"MINIO","timeout-fixture","private/key","private-version","etag","a".repeat(64),1);
            long started=System.nanoTime();
            assertThatThrownBy(()->adapter.inspect(target)).hasFieldOrPropertyWithValue("code","NAS_COPY_OBJECT_INSPECTION_FAILED")
                .hasCause(null).hasMessageNotContaining("private/key").hasMessageNotContaining("private-version").hasMessageNotContaining("fixture-secret");
            assertThat(Duration.ofNanos(System.nanoTime()-started)).isLessThan(Duration.ofSeconds(1));
            assertThat(sent.get()).isGreaterThan(2).isLessThan(100);
            drip.join(1000);
        }
    }
}
