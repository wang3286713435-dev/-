package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeException;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResult;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResultParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/**
 * First restricted runtime boundary for a materialized Fragments snapshot.
 *
 * <p>This class deliberately returns its own storage-neutral result. The
 * semantic validator adapter is a later wiring point, not a dependency here.</p>
 */
public final class BimFragmentsProbeRuntime implements BimFragmentsProbeExecutor {

    private final BimFragmentsProbeCommandFactory commandBuilder;
    private final BimFragmentsProbeCommandExecutor processRunner;
    private final BimFragmentsProbeResultParser resultParser;

    public BimFragmentsProbeRuntime(
        BimFragmentsProbeCommandFactory commandBuilder,
        BimFragmentsProbeCommandExecutor processRunner,
        BimFragmentsProbeResultParser resultParser
    ) {
        this.commandBuilder = Objects.requireNonNull(
            commandBuilder,
            "commandBuilder"
        );
        this.processRunner = Objects.requireNonNull(
            processRunner,
            "processRunner"
        );
        this.resultParser = Objects.requireNonNull(resultParser, "resultParser");
    }

    @Override
    public BimFragmentsProbeResult probe(BimFragmentsProbeInvocation invocation) {
        BimFragmentsProbeCommand command = commandBuilder.build(invocation);
        processRunner.run(command);
        byte[] resultBytes = readStableResult(command);
        try {
            return resultParser.parse(
                resultBytes,
                command.expectedSha256(),
                command.expectedSizeBytes(),
                command.expectedWorkerBuildId()
            );
        } catch (BimFragmentsProbeException known) {
            throw new BimFragmentsProbeRuntimeException(known.errorCode());
        }
    }

    private static byte[] readStableResult(BimFragmentsProbeCommand command) {
        try {
            BasicFileAttributes before = Files.readAttributes(
                command.resultPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !before.isRegularFile()
                    || before.isSymbolicLink()
                    || before.size() <= 0L
                    || before.size() > BimFragmentsProbeResultParser.MAX_RESULT_BYTES
            ) {
                throw failure();
            }
            byte[] content;
            try (FileChannel input = FileChannel.open(
                command.resultPath(),
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS
            )) {
                ByteArrayOutputStream output = new ByteArrayOutputStream(
                    Math.toIntExact(before.size())
                );
                ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
                long total = 0L;
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (read == 0) continue;
                    total += read;
                    if (
                        total > before.size()
                            || total > BimFragmentsProbeResultParser.MAX_RESULT_BYTES
                    ) {
                        throw failure();
                    }
                    output.write(buffer.array(), 0, read);
                    buffer.clear();
                }
                content = output.toByteArray();
            }
            BasicFileAttributes after = Files.readAttributes(
                command.resultPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                content.length != before.size()
                    || before.size() != after.size()
                    || !Objects.equals(before.fileKey(), after.fileKey())
            ) {
                throw failure();
            }
            return content;
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (IOException | ArithmeticException ignored) {
            throw failure();
        }
    }

    private static BimFragmentsProbeRuntimeException failure() {
        return new BimFragmentsProbeRuntimeException(
            "BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID"
        );
    }
}
