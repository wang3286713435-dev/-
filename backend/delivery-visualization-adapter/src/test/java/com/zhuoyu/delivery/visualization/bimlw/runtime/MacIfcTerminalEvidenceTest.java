package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MacIfcTerminalEvidenceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    @Test void restartRequiresClosedStagesDeadChildrenExactEngineAndCommittedScratchDeletion() throws Exception {
        var f = fixture();
        var local = f.begin();
        f.terminal.set(MacIfcTerminalEvidence.State.SUCCEEDED);
        assertThrows(IllegalStateException.class, f::settle);
        String marker = BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(f.root);
        var actualIds = new ArrayList<String>();
        for (var stage : List.of("evidence","candidate","probe")) {
            String cid = Integer.toString(1 + actualIds.size()).repeat(64);
            actualIds.add(cid);
            var child = new ProcessBuilder("/bin/cat").start();
            try { local.started(stage, child.toHandle()); } finally { child.getOutputStream().close(); child.waitFor(); }
            var control = privateDirectory(f.root.resolve(".mac-ifc-" + stage + "-probe"));
            Path receipt = control.resolve("receipt.json");
            Files.write(receipt, JSON.writeValueAsBytes(Map.of("state","REMOVED","stage",stage,"scopeHash",f.scope.executionHash().substring(7),
                "markerHash",marker,"socketIdentity",f.site.socketIdentity(),"daemonId",f.site.daemonId(),"id",cid,"name","zy-mac-ifc-"+"c".repeat(32))));
            Files.setPosixFilePermissions(receipt,PosixFilePermissions.fromString("rw-------"));
            local.closed(stage, f.root, 0);
        }
        assertThrows(IllegalStateException.class, f::settle);
        f.deleteUnderOriginalFence(marker);
        Path quarantine = privateDirectory(f.attempts.resolve(".bim-lw-delete-" + f.root.getFileName() + "-orphan"));
        assertThrows(IllegalStateException.class,f::settle);
        Files.delete(quarantine);
        f.settle();
        assertEquals(actualIds, f.observed.get());
        f.residual.set(true);
        assertThrows(IllegalStateException.class, f::settle);
        f.residual.set(false);
        f.terminal.set(MacIfcTerminalEvidence.State.NON_TERMINAL);
        assertThrows(IllegalStateException.class,f::settle);
        f.terminal.set(MacIfcTerminalEvidence.State.SUCCEEDED);
        assertThrows(IllegalStateException.class, () -> f.reopen().requireTerminalAndClean(
            new BimLwV2AttemptClaim(17,23,2,"a".repeat(64)), f.root, () -> {}));
        Path stageReceipt = f.journals.resolve("claim-23-17-2/probe.closed.json");
        Files.delete(stageReceipt);
        assertThrows(IllegalStateException.class, f::settle);
    }

    @Test void validatedTerminalPrelaunchFailureChecksScopeWithoutInventingMarkerOrContainer() throws Exception {
        var f = fixture();
        f.terminal.set(MacIfcTerminalEvidence.State.SUCCEEDED);
        assertThrows(IllegalStateException.class,f::settle);
        f.terminal.set(MacIfcTerminalEvidence.State.TERMINAL_FAILURE);
        f.settle();
        assertEquals(List.of(),f.observed.get());
    }

    private static Path privateDirectory(Path p) throws Exception {
        return Files.createDirectory(p, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }
    private Fixture fixture() throws Exception {
        Path base = temp.toRealPath();
        return new Fixture(privateDirectory(base.resolve("attempts")), privateDirectory(base.resolve("receipts")));
    }
    private static class Fixture {
        final Path attempts,journals,root;
        final long uid;
        final MacIfcWorkerRuntime.Site site;
        final BimLwV2AttemptClaim claim = new BimLwV2AttemptClaim(17,23,2,"b".repeat(64));
        final AtomicReference<MacIfcTerminalEvidence.State> terminal = new AtomicReference<>(MacIfcTerminalEvidence.State.NON_TERMINAL);
        final AtomicReference<List<String>> observed = new AtomicReference<>();
        final AtomicBoolean residual = new AtomicBoolean();
        final BimLwV2ContainerExecutionScope scope;
        Fixture(Path attempts, Path journals) throws Exception {
            this.attempts=attempts;this.journals=journals;this.root=attempts.resolve("attempt-23-17");
            uid=((Number)Files.getAttribute(attempts,"unix:uid")).longValue();
            var model=new com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort.ModelIdentity(
                21,37,31,"asset",42,43,44,"d".repeat(64),8,"application/ifc");
            scope=BimLwV2ContainerExecutionScope.forPersistentAttempt(17,2,claim.fencingToken(),"test-owner",model);
            site=new MacIfcWorkerRuntime.Site(Path.of("/usr/bin/true"),journals.resolve("stage.cjs"),"a".repeat(64),
                Path.of("/usr/bin/true"),journals.resolve("socket"),"b".repeat(64),"isolated-engine",12,root,
                new MacIfcWorkerRuntime.Budget(1024,512,1,Duration.ofMinutes(1)));
            reopen().forClaim(claim,"test-owner",model,MacIfcWorkerRuntime.supportedTarget(),scope,site,
                MacIfcWorkerRuntimeTest.syntheticHost(scope,site),Clock.systemUTC());
        }
        MacIfcTerminalEvidence reopen() throws Exception {
            return new MacIfcTerminalEvidence(journals,attempts,uid,ignored->terminal.get(),(socket,identity,engine,h,marker,ids)->{
                assertEquals(site.socket(),socket); assertEquals(site.daemonId(),engine); assertEquals(site.socketIdentity(),identity);
                assertEquals(scope.executionHash().substring(7),h);
                if(ids.isEmpty()) assertNull(marker); else assertTrue(marker.startsWith("sha256:"));
                if(residual.get()) throw new java.io.IOException("isolated container remains");
                observed.set(ids);
            });
        }
        void settle() throws Exception { reopen().requireTerminalAndClean(claim, root, () -> {}); }
        MacIfcTerminalEvidence.Attempt begin() throws Exception {
            Path dir=journals.resolve("claim-23-17-2");
            var intent=JSON.readValue(dir.resolve("claim.json").toFile(),MacIfcTerminalEvidence.Intent.class);
            var journal=new MacIfcTerminalEvidence.Attempt(dir,uid,intent);
            MacIfcWorkerRuntimeTest.input(root,"sample".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            journal.materialized(root,BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(root));return journal;
        }
        void deleteUnderOriginalFence(String marker) throws Exception {
            try (var fence=new BimLwV2LocalAttemptLaunchFence(uid,Duration.ofSeconds(1)).acquireForRecovery(root,marker)) {
                fence.markDeleting();
                try(var files=Files.walk(root)){for(Path p:files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);}
            }
        }
    }
}
