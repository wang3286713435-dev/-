package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantPurpose;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Reads only the immutable object header before legacy IFC MIME normalization. */
@Component
@ConditionalOnProperty(
    prefix = "delivery.bim-lw.automation",
    name = "discovery-enabled",
    havingValue = "true",
    matchIfMissing = false
)
public class BimLwV2LegacyIfcContentProbe {

    private static final int HEADER_BYTES = 4096;
    private static final byte[] STEP_HEADER =
        "ISO-10303-21;".getBytes(StandardCharsets.US_ASCII);

    private final GrantFactory grants;
    private final GrantInvalidator grantValidator;
    private final ObjectificationReadPort sources;

    @Autowired
    public BimLwV2LegacyIfcContentProbe(
        ExactSourceGrantIssuer grants,
        ExactSourceGrantValidator grantValidator,
        ObjectificationReadPort sources
    ) {
        this(
            Objects.requireNonNull(grants, "grants")::issue,
            Objects.requireNonNull(
                grantValidator, "grantValidator"
            )::invalidate,
            sources
        );
    }

    BimLwV2LegacyIfcContentProbe(
        GrantFactory grants,
        GrantInvalidator grantValidator,
        ObjectificationReadPort sources
    ) {
        this.grants = Objects.requireNonNull(grants, "grants");
        this.grantValidator = Objects.requireNonNull(
            grantValidator, "grantValidator"
        );
        this.sources = Objects.requireNonNull(sources, "sources");
    }

    public void requireIfc(String eventKey, ProbeSource expected) {
        Objects.requireNonNull(expected, "expected");
        ExactSourceGrant grant;
        try {
            grant = grants.issue(new ExactSourceGrantClaim(
                expected.eventId(),
                expected.fileId(),
                1L,
                Objects.requireNonNull(eventKey, "eventKey"),
                ExactSourceGrantPurpose.BIM_LW_DISCOVERY
            ));
        } catch (
            com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRejectedException
                rejected
        ) {
            throw sourceChanged();
        }
        RuntimeException failure = null;
        try {
            ObjectificationReadPort.ObjectifiedSource actual =
                Objects.requireNonNull(sources.describe(grant), "source");
            requireExact(expected, actual);
            int length = Math.toIntExact(Math.min(HEADER_BYTES, actual.sizeBytes()));
            byte[] header;
            try (ObjectificationReadPort.ObjectRange range =
                sources.openRange(grant, 0L, length)) {
                requireExact(expected, range);
                header = range.inputStream().readNBytes(length);
            } catch (IOException ioFailure) {
                throw unavailable(ioFailure);
            } catch (Exception closeFailure) {
                throw unavailable(closeFailure);
            }
            if (header.length != length || !hasStepHeader(header)) {
                throw mismatch();
            }
        } catch (RuntimeException rejected) {
            failure = rejected;
            throw rejected;
        } finally {
            try {
                grantValidator.invalidate(grant);
            } catch (RuntimeException invalidationFailure) {
                if (failure != null) {
                    failure.addSuppressed(invalidationFailure);
                } else {
                    throw invalidationFailure;
                }
            }
        }
    }

    static boolean hasStepHeader(byte[] bytes) {
        int offset = 0;
        if (bytes.length >= 3
            && (bytes[0] & 0xff) == 0xef
            && (bytes[1] & 0xff) == 0xbb
            && (bytes[2] & 0xff) == 0xbf) {
            offset = 3;
        }
        while (offset < bytes.length && isAsciiWhitespace(bytes[offset])) {
            offset++;
        }
        return offset + STEP_HEADER.length <= bytes.length
            && Arrays.equals(
                bytes, offset, offset + STEP_HEADER.length,
                STEP_HEADER, 0, STEP_HEADER.length
            );
    }

    private static boolean isAsciiWhitespace(byte value) {
        return value == ' ' || value == '\t' || value == '\r' || value == '\n';
    }

    private static void requireExact(
        ProbeSource expected,
        ObjectificationReadPort.ObjectifiedSource actual
    ) {
        if (actual.projectId() != expected.projectId()
            || actual.fileId() != expected.fileId()
            || actual.revisionId() != expected.revisionId()
            || actual.sourceRevisionObjectId() != expected.revisionObjectId()
            || actual.sourceObjectVersionId() != expected.objectVersionId()
            || actual.sizeBytes() != expected.sizeBytes()
            || !expected.checksum().equals(actual.checksum())
            || !"IFC".equals(actual.sourceFormat())) {
            throw sourceChanged();
        }
    }

    private static void requireExact(
        ProbeSource expected,
        ObjectificationReadPort.ObjectRange actual
    ) {
        if (actual.projectId() != expected.projectId()
            || actual.fileId() != expected.fileId()
            || actual.revisionId() != expected.revisionId()
            || actual.sourceRevisionObjectId() != expected.revisionObjectId()
            || actual.sourceObjectVersionId() != expected.objectVersionId()
            || actual.totalSizeBytes() != expected.sizeBytes()
            || !expected.checksum().equals(actual.checksum())
            || !"IFC".equals(actual.sourceFormat())) {
            throw sourceChanged();
        }
    }

    private static BusinessException sourceChanged() {
        return new BusinessException(
            "BIM_LW_SOURCE_CHANGED",
            "当前模型版本已变化，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException mismatch() {
        return new BusinessException(
            "BIM_LW_SOURCE_CONTENT_MISMATCH",
            "IFC 文件内容校验失败",
            HttpStatus.UNPROCESSABLE_ENTITY
        );
    }

    private static BusinessException unavailable(Exception cause) {
        BusinessException unavailable = new BusinessException(
            "BIM_LW_SOURCE_PROBE_UNAVAILABLE",
            "IFC 文件内容暂时无法校验",
            HttpStatus.PRECONDITION_FAILED
        );
        unavailable.initCause(cause);
        return unavailable;
    }

    public record ProbeSource(
        long eventId,
        long projectId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String checksum,
        long sizeBytes
    ) {
        public ProbeSource {
            if (eventId <= 0L || projectId <= 0L || fileId <= 0L
                || revisionId <= 0L || revisionObjectId <= 0L
                || objectVersionId <= 0L || sizeBytes <= 0L) {
                throw new IllegalArgumentException("IFC probe identity is invalid");
            }
            checksum = Objects.requireNonNull(checksum, "checksum")
                .trim().toLowerCase(java.util.Locale.ROOT);
            if (!checksum.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("IFC probe checksum is invalid");
            }
        }
    }

    @FunctionalInterface
    interface GrantFactory {
        ExactSourceGrant issue(ExactSourceGrantClaim claim);
    }

    @FunctionalInterface
    interface GrantInvalidator {
        void invalidate(ExactSourceGrant grant);
    }
}
