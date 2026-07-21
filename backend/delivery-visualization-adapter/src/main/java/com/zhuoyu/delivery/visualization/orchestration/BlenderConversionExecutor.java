package com.zhuoyu.delivery.visualization.orchestration;

import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.StorageService.ObjectWriteResult;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewRepository.ActiveObjectVersion;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewRepository.ConversionJobRecord;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService.RevisionPreviewSource;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
public class BlenderConversionExecutor {

    private final BlenderProviderService providerService;
    private final NativePreviewRepository repository;
    private final AssetApplicationService assetApplicationService;
    private final StorageService storageService;
    private final RevisionPreviewSourceService revisionSources;
    private final RevisionContentAccessService revisionContentAccessService;

    public BlenderConversionExecutor(
        BlenderProviderService providerService,
        NativePreviewRepository repository,
        AssetApplicationService assetApplicationService,
        StorageService storageService,
        RevisionPreviewSourceService revisionSources,
        RevisionContentAccessService revisionContentAccessService
    ) {
        this.providerService = providerService;
        this.repository = repository;
        this.assetApplicationService = assetApplicationService;
        this.storageService = storageService;
        this.revisionSources = revisionSources;
        this.revisionContentAccessService = revisionContentAccessService;
    }

    public ConversionOutputs execute(ConversionJobRecord job, Long attemptId, String workerId) {
        BlenderProperties properties = providerService.properties();
        Path executable = providerService.requireExecutable();
        SourceInput sourceVersion = resolveSource(job);
        if (sourceVersion.sizeBytes() == null || sourceVersion.sizeBytes() < 1
            || sourceVersion.sizeBytes() > Math.max(properties.getMaxInputBytes(), 1)) {
            throw failure("BLENDER_INPUT_TOO_LARGE", "模型超过 Blender 快速预览允许的单文件大小。" );
        }
        StorageService.StoredResource source = sourceVersion.resource();
        if (!"OBJECT_STORAGE".equals(source.readSource()) || !Boolean.TRUE.equals(source.objectReadable())) {
            throw failure("OBJECT_STORAGE_REQUIRED", "Blender worker 只能读取当前授权对象副本。" );
        }

        Path workDirectory = null;
        ObjectWriteResult glbWrite = null;
        ObjectWriteResult thumbnailWrite = null;
        List<Long> insertedObjectIds = new ArrayList<>();
        long started = System.nanoTime();
        try {
            workDirectory = createWorkDirectory(job.id());
            String extension = safeExtension(job.sourceExtension());
            Path input = workDirectory.resolve("source." + extension.toLowerCase(Locale.ROOT));
            Path glb = workDirectory.resolve("preview.glb");
            Path thumbnail = workDirectory.resolve("thumbnail.png");
            Path script = workDirectory.resolve("convert_model.py");
            try (InputStream stream = source.resource().getInputStream()) {
                Files.copy(stream, input, StandardCopyOption.REPLACE_EXISTING);
            }
            try (InputStream scriptStream = new ClassPathResource("blender/convert_model.py").getInputStream()) {
                Files.copy(scriptStream, script, StandardCopyOption.REPLACE_EXISTING);
            }
            validateExternalDependencies(input, extension);
            repository.heartbeat(job.id(), workerId, effectiveLeaseSeconds(properties));
            runBlender(executable, script, input, extension, glb, thumbnail, properties);
            validateGlb(glb);
            validatePng(thumbnail);
            verifySourceBinding(job, sourceVersion);

            String glbChecksum = sha256(glb);
            String thumbnailChecksum = sha256(thumbnail);
            glbWrite = writeOutput(glb, glbChecksum, "model/gltf-binary", "glb");
            thumbnailWrite = writeOutput(thumbnail, thumbnailChecksum, "image/png", "png");
            Long glbObjectId = repository.insertStorageObject(glbWrite, job.requestedBy());
            insertedObjectIds.add(glbObjectId);
            Long thumbnailObjectId = repository.insertStorageObject(thumbnailWrite, job.requestedBy());
            insertedObjectIds.add(thumbnailObjectId);
            Instant verifiedAt = Instant.now();
            Long glbDerivativeId = repository.upsertGeneratedDerivative(job.id(), attemptId,
                sourceVersion.id(), job.fileId(), glbObjectId, "QUICK_3D_BLENDER",
                "model/gltf-binary", glbChecksum, Files.size(glb), verifiedAt, job.requestedBy());
            Long thumbnailDerivativeId = repository.upsertGeneratedDerivative(job.id(), attemptId,
                sourceVersion.id(), job.fileId(), thumbnailObjectId, "THUMBNAIL_BLENDER",
                "image/png", thumbnailChecksum, Files.size(thumbnail), verifiedAt, job.requestedBy());
            Long glbArtifactId = repository.upsertGeneratedArtifact(job.id(), attemptId,
                sourceVersion.id(), job.fileId(), glbDerivativeId, glbObjectId, "QUICK_3D",
                "model/gltf-binary", glbChecksum, Files.size(glb), verifiedAt, job.requestedBy());
            Long thumbnailArtifactId = repository.upsertGeneratedArtifact(job.id(), attemptId,
                sourceVersion.id(), job.fileId(), thumbnailDerivativeId, thumbnailObjectId, "THUMBNAIL",
                "image/png", thumbnailChecksum, Files.size(thumbnail), verifiedAt, job.requestedBy());
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            return new ConversionOutputs(glbObjectId, thumbnailObjectId, glbArtifactId,
                thumbnailArtifactId, Files.size(glb), Files.size(thumbnail), durationMs);
        } catch (BlenderWorkerException exception) {
            cleanupFailedOutputs(glbWrite, thumbnailWrite, insertedObjectIds, job.requestedBy());
            throw exception;
        } catch (Exception exception) {
            cleanupFailedOutputs(glbWrite, thumbnailWrite, insertedObjectIds, job.requestedBy());
            throw failure("BLENDER_CONVERSION_FAILED",
                "Blender 快速预览转换失败，平台未修改源对象。" );
        } finally {
            deleteDirectory(workDirectory);
        }
    }

    private SourceInput resolveSource(ConversionJobRecord job) {
        try {
            if (job.sourceRevisionId() != null) {
                if (job.sourceObjectVersionId() == null) {
                    throw failure("BLENDER_SOURCE_REVISION_STALE",
                        "转换任务未固定文件对象版本。");
                }
                RevisionPreviewSource revision = revisionSources.requireFixed(job.projectId(), job.fileId(),
                    job.sourceRevisionId(), job.sourceObjectVersionId());
                StorageService.StoredResource resource = revisionContentAccessService.openRevision(
                    job.projectId(), job.fileId(), job.sourceRevisionId(), revision.checksum()).resource();
                return new SourceInput(revision.objectVersionId(), revision.revisionId(), revision.checksum(),
                    revision.sizeBytes(), resource);
            }
            ActiveObjectVersion object = repository.findActiveObjectVersion(job.fileId())
                .filter(version -> Objects.equals(version.id(), job.sourceObjectVersionId()))
                .orElseThrow(() -> failure("BLENDER_SOURCE_VERSION_STALE",
                    "源文件对象版本已变化，本次转换已停止。"));
            FileAssetResponse file = assetApplicationService.getFileByIdForDisplay(
                job.requestedBy(), job.fileId());
            return new SourceInput(object.id(), null, object.checksum(), object.sizeBytes(),
                storageService.openReadable(file));
        } catch (BlenderWorkerException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw failure(job.sourceRevisionId() == null
                ? "BLENDER_SOURCE_VERSION_STALE" : "BLENDER_SOURCE_REVISION_STALE",
                "任务固定的文件版本或对象副本已不可用。");
        }
    }

    private void verifySourceBinding(ConversionJobRecord job, SourceInput source) {
        try {
            if (job.sourceRevisionId() != null) {
                RevisionPreviewSource fixed = revisionSources.requireFixed(job.projectId(), job.fileId(),
                    job.sourceRevisionId(), job.sourceObjectVersionId());
                if (!Objects.equals(fixed.checksum(), source.checksum())) {
                    throw failure("BLENDER_SOURCE_REVISION_STALE",
                        "文件业务版本校验值已变化，本次转换已停止。");
                }
                return;
            }
            ActiveObjectVersion current = repository.findActiveObjectVersion(job.fileId())
                .orElseThrow(() -> failure("BLENDER_SOURCE_VERSION_STALE",
                    "源文件对象版本已变化，本次转换已停止。"));
            if (!Objects.equals(current.id(), source.id())) {
                throw failure("BLENDER_SOURCE_VERSION_STALE",
                    "源文件对象版本已变化，本次转换已停止。");
            }
        } catch (BlenderWorkerException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw failure(job.sourceRevisionId() == null
                ? "BLENDER_SOURCE_VERSION_STALE" : "BLENDER_SOURCE_REVISION_STALE",
                "任务固定的文件版本或对象副本已不可用。");
        }
    }

    private Path createWorkDirectory(Long jobId) throws IOException {
        BlenderProperties properties = providerService.properties();
        Path root = properties.getWorkRoot() == null || properties.getWorkRoot().isBlank()
            ? Path.of(System.getProperty("java.io.tmpdir"), "zhuoyu-blender-worker")
            : Path.of(properties.getWorkRoot());
        Files.createDirectories(root);
        return Files.createTempDirectory(root, "job-" + jobId + "-");
    }

    private void runBlender(
        Path executable,
        Path script,
        Path input,
        String extension,
        Path glb,
        Path thumbnail,
        BlenderProperties properties
    ) throws IOException {
        Path workDirectory = script.getParent().toAbsolutePath().normalize();
        ProcessBuilder processBuilder = new ProcessBuilder(
            executable.toString(), "--background", "--factory-startup", "--disable-autoexec",
            "--python-exit-code", "23", "--python", script.toString(), "--",
            input.toString(), extension, glb.toString(), thumbnail.toString(),
            String.valueOf(Math.max(properties.getTargetFaceCount(), 100)))
            .directory(workDirectory.toFile())
            .redirectErrorStream(true);
        processBuilder.environment().clear();
        processBuilder.environment().put("PATH", "/usr/bin:/bin:/usr/sbin:/sbin");
        processBuilder.environment().put("LANG", "en_US.UTF-8");
        processBuilder.environment().put("LC_ALL", "en_US.UTF-8");
        processBuilder.environment().put("HOME", workDirectory.toString());
        processBuilder.environment().put("TMPDIR", workDirectory.toString());
        processBuilder.environment().put("TMP", workDirectory.toString());
        processBuilder.environment().put("TEMP", workDirectory.toString());

        Process process = null;
        Thread logDrain = null;
        boolean restoreInterrupt = false;
        try {
            process = processBuilder.start();
            Process runningProcess = process;
            logDrain = Thread.ofVirtual().start(() -> {
                try (InputStream stream = runningProcess.getInputStream()) {
                    stream.transferTo(OutputStream.nullOutputStream());
                } catch (IOException ignored) {
                    // Raw Blender output is intentionally discarded.
                }
            });
            boolean finished = process.waitFor(
                Math.max(properties.getTimeoutSeconds(), 1), TimeUnit.SECONDS);
            if (!finished) {
                throw failure("BLENDER_TIMEOUT",
                    "Blender 转换超时，子进程已终止，可稍后重试。");
            }
            if (process.exitValue() != 0) {
                throw failure("BLENDER_FORMAT_INVALID",
                    "模型格式与文件内容不匹配，Blender 无法生成快速预览。");
            }
        } catch (InterruptedException exception) {
            restoreInterrupt = true;
            throw failure("BLENDER_WORKER_INTERRUPTED",
                "Blender 转换因服务停止而中断，子进程已终止，可稍后重试。");
        } finally {
            if (process != null && process.isAlive()) {
                restoreInterrupt |= terminateProcessTree(process);
            }
            restoreInterrupt |= joinLogDrain(logDrain);
            if (restoreInterrupt) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean terminateProcessTree(Process process) {
        boolean interrupted = false;
        ProcessHandle root = process.toHandle();
        List<ProcessHandle> descendants = root.descendants().toList();
        descendants.forEach(handle -> {
            if (handle.isAlive()) handle.destroy();
        });
        if (root.isAlive()) root.destroy();
        interrupted |= waitForExit(descendants, root, 2_000);
        descendants.forEach(handle -> {
            if (handle.isAlive()) handle.destroyForcibly();
        });
        if (root.isAlive()) root.destroyForcibly();
        interrupted |= waitForExit(descendants, root, 2_000);
        return interrupted;
    }

    private boolean waitForExit(List<ProcessHandle> descendants, ProcessHandle root, long timeoutMs) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        boolean interrupted = false;
        while ((root.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive))
            && System.nanoTime() < deadline) {
            try {
                Thread.sleep(25);
            } catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        return interrupted;
    }

    private boolean joinLogDrain(Thread logDrain) {
        if (logDrain == null || !logDrain.isAlive()) return false;
        try {
            logDrain.join(TimeUnit.SECONDS.toMillis(2));
            return false;
        } catch (InterruptedException exception) {
            return true;
        }
    }

    private void validateExternalDependencies(Path input, String extension) throws IOException {
        if (!"OBJ".equals(extension)) return;
        try (InputStream stream = new BufferedInputStream(Files.newInputStream(input))) {
            StringBuilder directive = new StringBuilder(24);
            boolean leadingWhitespace = true;
            boolean directiveComplete = false;
            int value;
            while ((value = stream.read()) != -1) {
                if (value == '\n' || value == '\r') {
                    rejectExternalDirective(directive);
                    directive.setLength(0);
                    leadingWhitespace = true;
                    directiveComplete = false;
                    continue;
                }
                if (leadingWhitespace && (value == ' ' || value == '\t')) continue;
                leadingWhitespace = false;
                if (directiveComplete) continue;
                if (value == ' ' || value == '\t') {
                    rejectExternalDirective(directive);
                    directiveComplete = true;
                } else if (directive.length() < 24) {
                    directive.append(Character.toLowerCase((char) value));
                }
            }
            rejectExternalDirective(directive);
        }
    }

    private void rejectExternalDirective(StringBuilder directive) {
        if (List.of("mtllib", "maplib", "call", "csh").contains(directive.toString())) {
            throw failure("BLENDER_EXTERNAL_DEPENDENCY_UNSUPPORTED",
                "模型包含外部依赖引用，当前隔离转换不允许读取额外文件。");
        }
    }

    private void validateGlb(Path path) throws IOException {
        long actualLength = Files.size(path);
        try (InputStream stream = Files.newInputStream(path)) {
            byte[] header = stream.readNBytes(12);
            if (header.length != 12 || header[0] != 'g' || header[1] != 'l'
                || header[2] != 'T' || header[3] != 'F') {
                throw failure("BLENDER_OUTPUT_GLB_INVALID", "Blender 输出的 GLB 头结构无效。" );
            }
            ByteBuffer values = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            long version = Integer.toUnsignedLong(values.getInt(4));
            long declaredLength = Integer.toUnsignedLong(values.getInt(8));
            if (version != 2 || declaredLength < 12 || declaredLength != actualLength) {
                throw failure("BLENDER_OUTPUT_GLB_INVALID", "Blender 输出的 GLB 版本或长度无效。" );
            }
        }
    }

    private void validatePng(Path path) throws IOException {
        if (Files.size(path) < 16) {
            throw failure("BLENDER_THUMBNAIL_INVALID", "Blender 缩略图为空或无法解码。" );
        }
        BufferedImage image = ImageIO.read(path.toFile());
        if (image == null || image.getWidth() < 1 || image.getHeight() < 1) {
            throw failure("BLENDER_THUMBNAIL_INVALID", "Blender 缩略图为空或无法解码。" );
        }
    }

    private ObjectWriteResult writeOutput(Path path, String checksum, String contentType, String extension)
        throws IOException {
        return storageService.writeDerivedObject(checksum, contentType, Files.size(path),
            Files.newInputStream(path), "MINIO", extension);
    }

    private void cleanupFailedOutputs(
        ObjectWriteResult glbWrite,
        ObjectWriteResult thumbnailWrite,
        List<Long> insertedObjectIds,
        Long userId
    ) {
        storageService.removeDerivedObject(glbWrite);
        storageService.removeDerivedObject(thumbnailWrite);
        repository.discardGeneratedStorageObjects(insertedObjectIds, userId);
    }

    private String sha256(Path path) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream stream = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        StringBuilder result = new StringBuilder();
        for (byte value : digest.digest()) result.append(String.format("%02x", value));
        return result.toString();
    }

    private String safeExtension(String value) {
        String extension = value == null ? "" : value.toUpperCase(Locale.ROOT);
        if (!List.of("OBJ", "FBX", "STL").contains(extension)) {
            throw failure("BLENDER_FORMAT_UNSUPPORTED", "Blender 快速预览只支持 OBJ、FBX、STL。" );
        }
        return extension;
    }

    private int effectiveLeaseSeconds(BlenderProperties properties) {
        return Math.max(properties.getLeaseSeconds(), properties.getTimeoutSeconds() + 30);
    }

    private BlenderWorkerException failure(String code, String message) {
        return new BlenderWorkerException(code, message);
    }

    private void deleteDirectory(Path directory) {
        if (directory == null || !Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // A later worker sweep can remove an operating-system-held temporary file.
                }
            });
        } catch (IOException ignored) {
            // The worker never exposes temporary locations in API responses or logs.
        }
    }

    public record ConversionOutputs(
        Long glbObjectId,
        Long thumbnailObjectId,
        Long glbArtifactId,
        Long thumbnailArtifactId,
        Long glbSizeBytes,
        Long thumbnailSizeBytes,
        Long durationMs
    ) {
    }

    private record SourceInput(
        Long id,
        Long revisionId,
        String checksum,
        Long sizeBytes,
        StorageService.StoredResource resource
    ) {
    }
}
