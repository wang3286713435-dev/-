package com.zhuoyu.delivery.datasteward.nas.intake.inventory;

import static com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader.*;
import static com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.DirectoryStamp;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;

/** Binary payload for trusted private checkpoint storage, never a client continuation token. */
public final class InventoryCheckpointCodec {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAGIC = 0x4e494331;
    private static final int MAX_STRING_BYTES = 131_072;
    private InventoryCheckpointCodec() {}
    public static byte[] encode(Checkpoint checkpoint) {
        if (checkpoint == null || checkpoint.frontier().size() > 256) throw invalid();
        var buffer = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new OutputStream() {
            public void write(int value) throws IOException {
                if (buffer.size() >= MAX_BYTES) throw new IOException("Checkpoint limit"); buffer.write(value);
            }
            public void write(byte[] bytes, int offset, int length) throws IOException {
                if (length > MAX_BYTES - buffer.size()) throw new IOException("Checkpoint limit"); buffer.write(bytes, offset, length);
            }
        })) {
            out.writeInt(MAGIC); out.writeInt(1);
            string(out, checkpoint.rootBinding()); string(out, checkpoint.pass().name());
            string(out, checkpoint.rollingDigest()); string(out, checkpoint.enumeratedDigest());
            Totals totals = checkpoint.totals();
            out.writeLong(totals.files()); out.writeLong(totals.bytes()); out.writeLong(totals.directories());
            out.writeLong(totals.excluded()); out.writeLong(totals.observedEntries());
            out.writeInt(checkpoint.frontier().size());
            for (Frame frame : checkpoint.frontier()) {
                string(out, frame.relativeDirectory()); out.writeBoolean(frame.stamp() != null);
                if (frame.stamp() != null) {
                    string(out, frame.stamp().identity());
                    out.writeLong(frame.stamp().modifiedAt().getEpochSecond()); out.writeInt(frame.stamp().modifiedAt().getNano());
                }
                string(out, frame.listingDigest()); out.writeLong(frame.childCount()); out.writeLong(frame.consumedChildren()); string(out, frame.afterName());
            }
            out.flush(); return buffer.toByteArray();
        } catch (IOException | NullPointerException invalid) { throw invalid(); }
    }
    public static Checkpoint decode(byte[] bytes) {
        if (bytes == null || bytes.length > MAX_BYTES) throw invalid();
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != MAGIC || in.readInt() != 1) throw invalid();
            String rootBinding = string(in); Pass pass = Pass.valueOf(string(in));
            String rolling = string(in), enumerated = string(in);
            var totals = new Totals(in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong());
            int count = in.readInt(); if (count < 0 || count > 256) throw invalid();
            var frames = new ArrayList<Frame>(count);
            for (int i = 0; i < count; i++) {
                String relative = string(in); DirectoryStamp stamp = null;
                if (in.readBoolean()) {
                    String identity = string(in); long seconds = in.readLong(); int nano = in.readInt();
                    if (nano < 0 || nano > 999_999_999) throw invalid();
                    stamp = new DirectoryStamp(identity, Instant.ofEpochSecond(seconds, nano));
                }
                frames.add(new Frame(relative, stamp, string(in), in.readLong(), in.readLong(), string(in)));
            }
            if (in.read() != -1) throw invalid();
            return new Checkpoint(rootBinding, pass, frames, rolling, enumerated, totals);
        } catch (IOException | RuntimeException invalid) { throw invalid(); }
    }
    private static void string(DataOutputStream out, String value) throws IOException {
        if (value == null) { out.writeInt(-1); return; }
        if (value.length() > 32768) throw invalid();
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) throw invalid();
        out.writeInt(bytes.length); out.write(bytes);
    }
    private static String string(DataInputStream in) throws IOException {
        int length = in.readInt(); if (length == -1) return null;
        if (length < 0 || length > MAX_STRING_BYTES || length > in.available()) throw invalid();
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) throw invalid();
        String decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        if (decoded.length() > 32768) throw invalid();
        return decoded;
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid private inventory checkpoint"); }
}
