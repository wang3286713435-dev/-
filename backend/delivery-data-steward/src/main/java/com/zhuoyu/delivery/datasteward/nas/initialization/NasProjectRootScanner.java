package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class NasProjectRootScanner implements AutoCloseable {
    private static final Set<String> SYSTEM_DIRECTORIES = Set.of("#recycle", ".snapshot", "@eaDir", ".delivery-quarantine");
    private static final AtomicLong THREAD_IDS = new AtomicLong();
    private final NasRootFileSystem files;
    private final boolean enabled;
    private final String authorityPath;
    private final String storeName;
    private final String storeType;
    private final long readTimeoutMs;
    private final ExecutorService reads;

    public NasProjectRootScanner(NasRootFileSystem files,
        @Value("${delivery.nas.initialization.enabled:false}") boolean enabled,
        @Value("${delivery.nas.initialization.authority-root:}") String authorityPath,
        @Value("${delivery.nas.initialization.expected-store-name:}") String storeName,
        @Value("${delivery.nas.initialization.expected-store-type:}") String storeType,
        @Value("${delivery.nas.initialization.read-timeout-ms:5000}") long readTimeoutMs,
        FileWorkGate gate) {
        this.files = files;
        this.enabled = enabled;
        this.authorityPath = authorityPath;
        this.storeName = storeName;
        this.storeType = storeType;
        this.readTimeoutMs = readTimeoutMs;
        this.reads = java.util.Objects.requireNonNull(gate).trackedExecutor(
            new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
                var thread = new Thread(task, "nas-project-root-probe-" + THREAD_IDS.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy()), FileWorkGate.Kind.SOURCE_IO);
    }

    public Snapshot scan() {
        if (!enabled) throw NasInitializationRepository.conflict("NAS_INITIALIZATION_DISABLED", HttpStatus.SERVICE_UNAVAILABLE);
        if (authorityPath == null || authorityPath.isBlank() || storeName == null || storeName.isBlank()
            || storeType == null || storeType.isBlank() || readTimeoutMs < 1 || readTimeoutMs > 5000) {
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_NOT_CONFIGURED", HttpStatus.SERVICE_UNAVAILABLE);
        }
        java.util.concurrent.Future<Snapshot> observation;
        try { observation = reads.submit(this::observeComplete); }
        catch (RejectedExecutionException busy) {
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_BUSY", HttpStatus.SERVICE_UNAVAILABLE);
        }
        try { return observation.get(readTimeoutMs, TimeUnit.MILLISECONDS); }
        catch (TimeoutException timeout) {
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_TIMEOUT", HttpStatus.SERVICE_UNAVAILABLE);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof BusinessException business) throw business;
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE);
        } finally {
            if (!observation.isDone()) observation.cancel(true);
        }
    }

    com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot admitWorkerRoot(
        Path expectedPath,String expectedIdentity,String admissionId) {
        if(!enabled || authorityPath==null || authorityPath.isBlank() || readTimeoutMs<1 || readTimeoutMs>5000)
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_NOT_CONFIGURED");
        java.util.concurrent.Future<com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot> read;
        try {read=reads.submit(()-> {
            Path authority=Path.of(authorityPath);
            if(!expectedPath.isAbsolute() || !expectedPath.normalize().equals(expectedPath) || !authority.equals(expectedPath.getParent())
                || !files.canonical(authority).equals(authority) || !files.canonical(expectedPath).equals(expectedPath))
                throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            var store=files.store(authority);
            var authorityStat=files.stat(authority);var projectStat=files.stat(expectedPath);
            if(!storeName.equals(store.name()) || !storeType.equals(store.type()) || !files.store(expectedPath).equals(store)
                || !authorityStat.directory() || authorityStat.symbolicLink() || !projectStat.directory() || projectStat.symbolicLink()
                || !hasIdentity(authorityStat) || !hasIdentity(projectStat))
                throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            String authorityIdentity=identity(store.name()+"\0"+store.type(),authorityStat);
            if(!expectedIdentity.equals(identity(authorityIdentity,projectStat)))
                throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            return new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot(
                admissionId,authority,expectedPath,authorityIdentity,expectedIdentity,storeName,storeType);
        });} catch(RejectedExecutionException busy) {throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_BUSY");}
        try {return read.get(readTimeoutMs,TimeUnit.MILLISECONDS);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_UNAVAILABLE");}
        catch(TimeoutException timeout){throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_TIMEOUT");}
        catch(ExecutionException failure){
            if(failure.getCause() instanceof BusinessException business) throw business;
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_UNAVAILABLE");
        } finally {if(!read.isDone()) read.cancel(true);}
    }

    @PreDestroy
    @Override public void close() { reads.shutdownNow(); }

    private Snapshot observeComplete() {
        try {
            Path authority = Path.of(authorityPath);
            if (!authority.isAbsolute() || !authority.normalize().equals(authority)
                || !files.canonical(authority).equals(authority)) throw new IOException("NON_CANONICAL_ROOT");
            var first = observe(authority);
            var second = observe(authority);
            if (!first.equals(second)) throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            return second;
        } catch (IOException | java.nio.file.InvalidPathException | java.nio.file.DirectoryIteratorException | SecurityException failure) {
            // File-system exception messages contain physical paths and must not escape this boundary.
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private Snapshot observe(Path authority) throws IOException {
        var store = files.store(authority);
        var root = files.stat(authority);
        if (!storeName.equals(store.name()) || !storeType.equals(store.type())
            || !root.directory() || root.symbolicLink() || !hasIdentity(root)) throw new IOException("UNTRUSTED_ROOT");
        String authorityIdentity = identity(store.name() + "\0" + store.type(), root);
        var projects = new ArrayList<ObservedRoot>();
        int excluded = 0;
        for (var child : files.children(authority)) {
            var metadata = files.stat(child);
            if (!metadata.directory() || metadata.symbolicLink()
                || SYSTEM_DIRECTORIES.contains(child.getFileName().toString())) { excluded++; continue; }
            if (!child.getParent().equals(authority) || !files.canonical(child).equals(child)
                || !files.store(child).equals(store)) throw new IOException("FOREIGN_PROJECT_ROOT");
            projects.add(new ObservedRoot(child.getFileName().toString(), child,
                hasIdentity(metadata) ? identity(authorityIdentity, metadata) : null));
        }
        projects.sort(Comparator.comparing(ObservedRoot::name));
        long identified = projects.stream().filter(project -> project.identityDigest() != null).count();
        long unique = projects.stream().map(ObservedRoot::identityDigest).filter(java.util.Objects::nonNull).distinct().count();
        if (identified != unique) throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_AMBIGUOUS");
        return new Snapshot(authorityIdentity, projects, excluded);
    }

    private static boolean hasIdentity(NasRootFileSystem.Metadata metadata) {
        return metadata.fileKey() != null && !metadata.fileKey().isBlank()
            && metadata.createdAt() != null && metadata.createdAt().isAfter(java.time.Instant.EPOCH);
    }

    private static String identity(String parent, NasRootFileSystem.Metadata metadata) {
        return NasInitializationApplicationService.digest("nas-root-v1\0" + parent + "\0" + metadata.fileKey() + "\0" + metadata.createdAt());
    }

    public record ObservedRoot(String name, @JsonIgnore Path path, @JsonIgnore String identityDigest) {
        @Override public String toString() { return "ObservedRoot[identityAvailable=" + (identityDigest != null) + "]"; }
    }

    public record Snapshot(@JsonIgnore String authorityIdentityDigest, List<ObservedRoot> roots, int excludedEntries) {
        public Snapshot { roots = List.copyOf(roots); }
        @Override public String toString() { return "Snapshot[projects=" + roots.size() + ", excluded=" + excludedEntries + "]"; }
    }
}
