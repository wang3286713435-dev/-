package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class NasPinnedAttachmentTest {
    @Test void prefetchesExactlyOneByteAndWithholdsFinalBufferIfSourceChanges() throws Exception {
        var bytes=new ByteArrayInputStream(new byte[]{1,2,3,4});
        var valid=new AtomicBoolean(true);
        try(var source=new NasPinnedAttachment(4,null,()->bytes,()->{if(!valid.get())throw new IOException("changed");})) {
            var stream=source.open(()->{});
            assertThat(bytes.available()).isEqualTo(3);
            assertThat(stream.readNBytes(2)).containsExactly(1,2);
            valid.set(false);
            assertThatThrownBy(()->stream.read(new byte[2])).isInstanceOf(IOException.class);
        }
    }
    @Test void wrongKnownDigestTruncatedAndExcessTransfersCannotComplete() {
        for(byte[] bytes:new byte[][]{new byte[]{1,2},new byte[]{1},new byte[]{1,2,3}}) {
            assertThatThrownBy(()->{
                try(var source=new NasPinnedAttachment(2,"0".repeat(64),()->new ByteArrayInputStream(bytes),()->{});
                    var input=source.open(()->{})){input.readAllBytes();}
            }).isInstanceOf(IOException.class);
        }
    }
    @Test void rechecksRightsBeforeAndAtCompletionWithoutAnInitialWholeFileRead() throws Exception {
        var calls=new AtomicInteger();
        try(var source=new NasPinnedAttachment(4,null,()->new ByteArrayInputStream(new byte[]{1,2,3,4}),()->{})) {
            var stream=source.open(calls::incrementAndGet);
            assertThat(calls.get()).isOne();
            assertThat(stream.readAllBytes()).containsExactly(1,2,3,4);
            assertThat(calls.get()).isEqualTo(2);
            assertThatThrownBy(()->source.open(()->{})).isInstanceOf(IOException.class);
        }
    }
}
