package com.zhuoyu.delivery.datasteward.nas.metadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ProjectMetadataFileStoreTest {
    private final ProjectMetadataCodec codec = new ProjectMetadataCodec(new ObjectMapper());
    static ProjectMetadataDocument doc(long id) {
        return new ProjectMetadataDocument(1,id,"PRJ-2026-001","项目",null,null,"CNY",null,null,null,null,1,Instant.parse("2026-11-05T00:00:00Z"));
    }
    static ProjectMetadataIoPort.Result result(ProjectMetadataIoPort.Status status, byte[] b) throws Exception {
        return new ProjectMetadataIoPort.Result(status,b,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)),b.length,"1:2");
    }
    @Test void preservesFrozenBytesAndReturnsReadDocument() throws Exception {
        byte[] expected=codec.encode(doc(10));
        var r=result(ProjectMetadataIoPort.Status.CREATED,expected);
        var store=new ProjectMetadataFileStore(codec,(root,op,id,bytes,operationId)->{assertArrayEquals(expected,bytes);assertEquals(10,id);return r;});
        assertEquals(ProjectMetadataFileStore.WriteStatus.CREATED,store.createOrVerify(null,doc(10),"intent-1").status());
        var read=result(ProjectMetadataIoPort.Status.READ,expected);
        var reader=new ProjectMetadataFileStore(codec,(root,op,id,bytes,operationId)->read);
        assertEquals(doc(10),reader.read(null,10,"intent-1").document());
    }
    @Test void rejectsWrongProjectAndCorruptReceipt() throws Exception {
        var r=result(ProjectMetadataIoPort.Status.READ,codec.encode(doc(11)));
        var reader=new ProjectMetadataFileStore(codec,(root,op,id,bytes,operationId)->r);
        assertEquals(MetadataFailure.Reason.EXISTING_CONTENT_CONFLICT,assertThrows(MetadataFailure.class,()->reader.read(null,10,"intent-1")).reason());
        var bad=new ProjectMetadataIoPort.Result(ProjectMetadataIoPort.Status.CREATED,codec.encode(doc(10)),"0".repeat(64),1,"1:2");
        var writer=new ProjectMetadataFileStore(codec,(root,op,id,bytes,operationId)->bad);
        var failure=assertThrows(MetadataFailure.class,()->writer.createOrVerify(null,doc(10),"intent-1"));
        assertEquals(MetadataFailure.Reason.INVALID_RESPONSE,failure.reason());assertTrue(failure.mayHaveWritten());assertEquals("intent-1",failure.operationId());
    }
    @Test void validationHappensBeforeIo() {
        var calls=new AtomicInteger();
        var store=new ProjectMetadataFileStore(codec,(root,op,id,bytes,operationId)->{calls.incrementAndGet();return null;});
        assertThrows(MetadataFailure.class,()->store.createOrVerify(null,doc(0),"intent-1"));
        assertThrows(MetadataFailure.class,()->store.read(null,10,"bad/path"));
        assertEquals(0,calls.get());
    }
}
