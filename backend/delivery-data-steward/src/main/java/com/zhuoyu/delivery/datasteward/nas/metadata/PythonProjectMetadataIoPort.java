package com.zhuoyu.delivery.datasteward.nas.metadata;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import static com.zhuoyu.delivery.datasteward.nas.metadata.MetadataFailure.Reason.*;

/** Explicitly wired private Mac/Linux adapter. No Spring bean or write authorization is implied.
 * Uses the inventory boundary's nas-root-v1 identity algorithm, then pins every directory by fd.
 * A timeout is an unknown write outcome; the execution slot and maintenance permit remain held
 * until the native child and reader actually exit. Never deletes or replaces a metadata file.
 */
public final class PythonProjectMetadataIoPort implements ProjectMetadataIoPort {
    private static final int MAX_RESPONSE=32*1024;
    private static final Pattern UNIX_KEY=Pattern.compile("\\(dev=([0-9a-fA-F]+),ino=([0-9]+)\\)");
    private static final AtomicLong THREAD_IDS=new AtomicLong();
    private static final ThreadPoolExecutor WORK=new ThreadPoolExecutor(0,2,30,TimeUnit.SECONDS,
        new SynchronousQueue<>(),task->{var t=new Thread(task,"nas-metadata-"+THREAD_IDS.incrementAndGet());t.setDaemon(true);return t;},
        new ThreadPoolExecutor.AbortPolicy());
    private final ObjectMapper mapper;
    private final Path helper,python;
    private final String helperSha,pythonSha;
    private final Duration timeout;
    private final ExecutorService reads,writes;
    public PythonProjectMetadataIoPort(ObjectMapper mapper,Path helper,String helperSha256,
                                      Path python,String pythonSha256,Duration timeout,FileWorkGate gate) {
        this.mapper=mapper.copyWith(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(4).maxStringLength(24000).maxNumberLength(32).build()).build())
            .deactivateDefaultTyping().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.helper=helper;this.helperSha=helperSha256;this.python=python;this.pythonSha=pythonSha256;this.timeout=timeout;
        reads=java.util.Objects.requireNonNull(gate).trackedExecutor(WORK,FileWorkGate.Kind.SOURCE_IO);
        writes=gate.trackedExecutor(WORK,FileWorkGate.Kind.STORE_WRITE);
    }
    @Override public Result execute(AdmittedRoot root,Operation operation,long projectId,byte[] content,String operationId) throws MetadataFailure {
        ProjectMetadataFileStore.validateOperation(operationId);
        boolean mayWrite=operation==Operation.CREATE_OR_VERIFY;
        if (Thread.currentThread().isInterrupted()) throw new MetadataFailure(CANCELLED,operationId,false);
        if (operation==null || projectId<=0 || timeout==null || timeout.compareTo(Duration.ofSeconds(1))<0
            || timeout.compareTo(Duration.ofSeconds(30))>0 || (mayWrite ? content==null || content.length>ProjectMetadataCodec.MAX_BYTES : content!=null))
            throw new MetadataFailure(INVALID_OPERATION,operationId,false);
        byte[] fixed=content==null?null:content.clone();
        Future<Result> work;
        try { work=(mayWrite?writes:reads).submit(()->perform(root,operation,projectId,fixed,operationId)); }
        catch (RuntimeException unavailable) { throw new MetadataFailure(BUSY,operationId,false); }
        try { return work.get(timeout.toNanos(),TimeUnit.NANOSECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt();throw new MetadataFailure(CANCELLED,operationId,mayWrite); }
        catch (TimeoutException elapsed) { throw new MetadataFailure(TIMEOUT,operationId,mayWrite); }
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof MetadataFailure failure) throw failure;
            throw new MetadataFailure(IO_FAILURE,operationId,mayWrite);
        } finally { if (!work.isDone()) work.cancel(true); }
    }
    private Result perform(AdmittedRoot root,Operation operation,long projectId,byte[] content,String operationId) throws MetadataFailure {
        boolean started=false;
        try {
            byte[] code=verifiedCode(helper,helperSha,false,128*1024);
            verifiedCode(python,pythonSha,true,64*1024*1024);
            var binding=verifyAdmission(root);
            require(!Thread.currentThread().isInterrupted(),CANCELLED);
            var request=new LinkedHashMap<String,Object>();
            request.put("protocolVersion",1);request.put("operationId",operationId);request.put("operation",operation.name());
            request.put("authority",root.authority().toString());request.put("root",root.root().toString());
            request.put("authorityDev",binding.authority().device());request.put("authorityIno",binding.authority().inode());
            request.put("rootDev",binding.root().device());request.put("rootIno",binding.root().inode());
            request.put("projectId",projectId);request.put("contentBase64",content==null?null:Base64.getEncoder().encodeToString(content));
            request.put("contentSha256",content==null?null:sha256(content));
            request.put("timeoutSeconds",(timeout.toMillis()+999)/1000);
            byte[] payload=mapper.writeValueAsBytes(request);
            require(payload.length<=64*1024,INVALID_OPERATION);
            started=operation==Operation.CREATE_OR_VERIFY;
            var result=decode(execute(code,payload),operation,operationId);
            require(verifyAdmission(root).equals(binding),SOURCE_CHANGED);
            return result;
        } catch (MetadataFailure failure) {
            if (operationId.equals(failure.operationId())) throw failure;
            throw new MetadataFailure(failure.reason(),operationId,started);
        } catch (IOException | RuntimeException failure) { throw new MetadataFailure(IO_FAILURE,operationId,started); }
    }
    private Result decode(ProcessResult process,Operation operation,String operationId) throws MetadataFailure {
        try {
            JsonNode value=mapper.readTree(process.output());
            require(value!=null && value.isObject() && value.path("protocolVersion").isIntegralNumber()
                && value.path("protocolVersion").intValue()==1 && operationId.equals(text(value,"operationId")),INVALID_RESPONSE);
            if (value.has("reason")) {
                require(process.exit()!=0 && fields(value,Set.of("protocolVersion","operationId","reason","mayHaveWritten"))
                    && value.path("mayHaveWritten").isBoolean(),INVALID_RESPONSE);
                MetadataFailure.Reason reason=MetadataFailure.Reason.valueOf(text(value,"reason"));
                throw new MetadataFailure(reason,operationId,value.path("mayHaveWritten").booleanValue());
            }
            require(process.exit()==0 && fields(value,Set.of("protocolVersion","operationId","status","sha256","sizeBytes","fileIdentity","contentBase64")),INVALID_RESPONSE);
            var status=Status.valueOf(text(value,"status"));
            require(operation==Operation.READ?status==Status.READ:status==Status.CREATED || status==Status.ALREADY_PRESENT,INVALID_RESPONSE);
            byte[] bytes=Base64.getDecoder().decode(text(value,"contentBase64"));
            require(bytes.length<=ProjectMetadataCodec.MAX_BYTES && value.path("sizeBytes").isIntegralNumber()
                && value.path("sizeBytes").canConvertToLong() && value.path("sizeBytes").longValue()==bytes.length
                && sha256(bytes).equals(text(value,"sha256")) && text(value,"fileIdentity").matches("[0-9]+:[0-9]+"),INVALID_RESPONSE);
            return new Result(status,bytes,text(value,"sha256"),bytes.length,text(value,"fileIdentity"));
        } catch (MetadataFailure failure) { throw failure; }
        catch (IOException | RuntimeException malformed) { throw new MetadataFailure(INVALID_RESPONSE); }
    }
    private static boolean fields(JsonNode value,Set<String> names) {
        if (!value.isObject() || value.size()!=names.size()) return false;
        for (String name:names) if (!value.has(name)) return false;
        return true;
    }
    private static String text(JsonNode value,String field) throws MetadataFailure {
        require(value.path(field).isTextual(),INVALID_RESPONSE);return value.path(field).textValue();
    }
    private ProcessResult execute(byte[] code, byte[] payload) throws IOException {
        // Execute the bytes that were hashed, not a path that could change after verification.
        var builder = new ProcessBuilder(python.toString(), "-I", "-S", "-c", new String(code, StandardCharsets.UTF_8));
        builder.environment().clear();
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        var io = new FutureTask<ProcessResult>(() -> {
            try (var input = process.getOutputStream()) { input.write(payload); }
            byte[] response;
            try (var output = process.getInputStream()) { response = readBounded(output, MAX_RESPONSE); }
            int exit = process.waitFor();
            return new ProcessResult(exit, response);
        });
        Thread reader = Thread.ofVirtual().name("nas-metadata-native-io").start(io);
        try {
            return io.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MetadataFailure(MetadataFailure.Reason.CANCELLED);
        } catch (TimeoutException timeout) {
            throw new MetadataFailure(MetadataFailure.Reason.TIMEOUT);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof MetadataFailure rejected) throw rejected;
            throw new MetadataFailure(MetadataFailure.Reason.IO_FAILURE);
        } finally {
            // SIGKILL is a request, not proof of exit (a NAS kernel read may be stuck).
            // The outer caller already has its deadline. Keep this bounded execution
            // slot until the child really exits; otherwise repeated timeouts can fork
            // an unbounded number of still-alive native readers.
            boolean interrupted = Thread.interrupted();
            try {
                if (process.isAlive()) process.destroyForcibly();
                io.cancel(true);
                reader.interrupt();
                while (process.isAlive()) {
                    try { process.waitFor(); }
                    catch (InterruptedException ignored) { interrupted = true; }
                }
                try { process.getOutputStream().close(); } catch (IOException ignored) { }
                try { process.getInputStream().close(); } catch (IOException ignored) { }
            } finally {
                // Future cancellation and process exit do not prove the Java reader exited.
                while (reader.isAlive()) {
                    try { reader.join(); }
                    catch (InterruptedException ignored) { interrupted = true; }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private AdmissionBinding verifyAdmission(AdmittedRoot root) throws IOException {
        require(root != null && root.admissionId() != null && !root.admissionId().isBlank()
            && digest(root.authorityIdentity()) && digest(root.rootIdentity())
            && root.storeName() != null && !root.storeName().isBlank() && root.storeType() != null && !root.storeType().isBlank()
            && canonical(root.authority()) && canonical(root.root()) && root.root().startsWith(root.authority())
            && root.authority().equals(root.root().getParent()), MetadataFailure.Reason.SOURCE_CHANGED);
        var authority = binding(root.authority());
        var directory = binding(root.root());
        for (Path path : List.of(root.authority(), root.root())) {
            var store = Files.getFileStore(path);
            require(root.storeName().equals(store.name()) && root.storeType().equals(store.type()), MetadataFailure.Reason.CROSS_STORE);
        }
        require(authority.device() == directory.device(), MetadataFailure.Reason.CROSS_STORE);
        String authorityDigest = rootDigest(root.storeName() + "\0" + root.storeType(), authority);
        require(root.authorityIdentity().equals(authorityDigest)
            && root.rootIdentity().equals(rootDigest(authorityDigest, directory)), MetadataFailure.Reason.SOURCE_CHANGED);
        return new AdmissionBinding(authority, directory);
    }

    private static FileBinding binding(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        require(attributes.isDirectory() && !attributes.isSymbolicLink() && attributes.fileKey() != null
            && attributes.creationTime().toInstant().isAfter(Instant.EPOCH), MetadataFailure.Reason.SOURCE_CHANGED);
        String key = attributes.fileKey().toString();
        var match = UNIX_KEY.matcher(key);
        require(match.matches(), MetadataFailure.Reason.PINNING_UNSUPPORTED);
        try {
            long device = Long.parseUnsignedLong(match.group(1), 16);
            long inode = Long.parseUnsignedLong(match.group(2));
            require(device >= 0 && inode >= 0, MetadataFailure.Reason.PINNING_UNSUPPORTED);
            return new FileBinding(key, attributes.creationTime().toInstant(), device, inode);
        } catch (NumberFormatException unsupported) { throw new MetadataFailure(MetadataFailure.Reason.PINNING_UNSUPPORTED); }
    }

    private static String rootDigest(String parent, FileBinding binding) throws IOException {
        return sha256(("nas-root-v1\0" + parent + "\0" + binding.fileKey() + "\0" + binding.createdAt()).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] verifiedCode(Path path, String checksum, boolean executable, int maximum) throws IOException {
        require(digest(checksum) && canonical(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            && (!executable || Files.isExecutable(path)), MetadataFailure.Reason.HELPER_UNTRUSTED);
        var permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
        require(!permissions.contains(PosixFilePermission.GROUP_WRITE) && !permissions.contains(PosixFilePermission.OTHERS_WRITE), MetadataFailure.Reason.HELPER_UNTRUSTED);
        byte[] code;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { code = readBounded(input, maximum); }
        require(checksum.equals(sha256(code)), MetadataFailure.Reason.HELPER_UNTRUSTED);
        return code;
    }

    private static byte[] readBounded(InputStream input, int maximum) throws IOException {
        byte[] result = input.readNBytes(maximum + 1);
        require(result.length <= maximum, MetadataFailure.Reason.INVALID_RESPONSE);
        return result;
    }
    private static boolean canonical(Path path) throws IOException {
        return path != null && path.isAbsolute() && path.normalize().equals(path) && path.toRealPath().equals(path);
    }
    private static String sha256(byte[] bytes) { return ProjectMetadataFileStore.sha256(bytes); }
    private static boolean digest(String value) { return value!=null && value.matches("[0-9a-f]{64}"); }
    private static void require(boolean value,MetadataFailure.Reason reason) throws MetadataFailure { if (!value) throw new MetadataFailure(reason); }
    private record FileBinding(String fileKey,Instant createdAt,long device,long inode) { }
    private record AdmissionBinding(FileBinding authority,FileBinding root) { }
    private record ProcessResult(int exit,byte[] output) { }
}
