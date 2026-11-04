package com.zhuoyu.delivery.datasteward.maintenance;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.UUID;

public final class FileMaintenanceRuntime implements AutoCloseable {
    private final FileMaintenanceStateStore store;
    private final FileWorkGate gate;
    private final String runId;
    private final String buildSha256;

    private FileMaintenanceRuntime(FileMaintenanceStateStore store, String buildSha256) {
        if (buildSha256 == null || !buildSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("A fixed maintenance build SHA-256 is required");
        }
        this.store = store;
        this.buildSha256 = buildSha256;
        this.runId = UUID.randomUUID().toString();
        var previous = store.read();
        long epoch = previous.map(FileMaintenanceStateStore.State::epoch).orElse(0L);
        FileWorkGate.Mode initial = previous.isEmpty()
            || previous.get().mode() == FileWorkGate.Mode.QUIESCENT
            ? FileWorkGate.Mode.QUIESCENT : FileWorkGate.Mode.RECOVERY_REQUIRED;
        String owner = buildSha256 + ":" + runId;
        store.save(epoch, new FileMaintenanceStateStore.State(epoch + 1, runId, owner, initial));
        this.gate = new FileWorkGate(initial, epoch + 1, snapshot -> store.save(
            snapshot.rowVersion() - 1,
            new FileMaintenanceStateStore.State(snapshot.rowVersion(), runId, owner, snapshot.mode())),
            store::assertOwned);
    }

    public static FileMaintenanceRuntime open(Path path, ObjectMapper mapper, String buildSha256) {
        var store = new FileMaintenanceStateStore(path, mapper);
        try { return new FileMaintenanceRuntime(store, buildSha256); }
        catch (RuntimeException | Error failure) { store.close(); throw failure; }
    }

    public FileWorkGate gate() { return gate; }
    public String runId() { return runId; }
    public String buildSha256() { return buildSha256; }
    /** Spring's orderly shutdown closes admission before releasing ownership.
     * Only a gate with no outstanding work can persist QUIESCENT. Outstanding
     * work remains DRAINING, so a subsequent process still requires recovery.
     * This does not infer success from process exit or automatically reopen.
     */
    public void shutdown() {
        try { gate.drain(); }
        finally { close(); }
    }
    @Override public void close() { store.close(); }
}
