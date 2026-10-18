package com.zhuoyu.delivery.datasteward.thumbnail;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.file.FileThumbnailSource;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FileThumbnailAccessCoordinator {

    private static final Duration TICKET_TTL = Duration.ofMinutes(5);

    private final AuthoritativeFileThumbnailResolver resolver;
    private final FileThumbnailBindingRepository bindings;
    private final FileThumbnailAccessTicketRepository tickets;
    private final FileThumbnailTokenCodec tokens;
    private final StorageService storage;
    private final Clock clock;

    public FileThumbnailAccessCoordinator(
        AuthoritativeFileThumbnailResolver resolver,
        FileThumbnailBindingRepository bindings,
        FileThumbnailAccessTicketRepository tickets,
        FileThumbnailTokenCodec tokens,
        StorageService storage,
        Clock clock
    ) {
        this.resolver = resolver;
        this.bindings = bindings;
        this.tickets = tickets;
        this.tokens = tokens;
        this.storage = storage;
        this.clock = clock;
    }

    @Transactional
    public IssuedThumbnailTicket issue(IssueRequest request) {
        validateIssueRequest(request);
        FileThumbnailTarget target = resolver.findCurrent(
            request.projectId(), request.fileId(), request.revisionId()
        ).orElseThrow(FileThumbnailAccessCoordinator::notAvailable);
        if (target.source() != request.expectedSource()
            || !Objects.equals(target.revisionId(), request.revisionId())) {
            throw versionChanged();
        }
        FileThumbnailBindingRepository.BindingRow binding = bindings.replaceCurrent(target);
        String rawToken = tokens.issue();
        Instant expiresAt = clock.instant().plus(TICKET_TTL);
        tickets.insert(new FileThumbnailAccessTicketRepository.IssueRow(
            tokens.digest(rawToken), request.surface().name(), request.userId(),
            request.sessionId(), request.memberId(), request.memberAuthVersion(),
            request.projectId(), request.fileId(), request.opaqueFileId(),
            request.revisionId(), request.opaqueRevisionId(),
            target.sourceObjectVersionId(), binding.id(), binding.rowVersion(),
            target.thumbnailStorageObjectId(), target.source().name(),
            target.sourceReferenceId(), target.contentType(), target.checksum(),
            target.sizeBytes(), expiresAt
        ));
        return new IssuedThumbnailTicket(rawToken, target, expiresAt);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public OpenedThumbnail open(OpenRequest request) {
        validateOpenRequest(request);
        Instant now = clock.instant();
        FileThumbnailAccessTicketRepository.TicketRow ticket = tickets
            .findForUpdate(tokens.digest(request.rawToken()))
            .orElseThrow(FileThumbnailAccessCoordinator::invalidTicket);
        if (!"ACTIVE".equals(ticket.status())
            || ticket.expiresAt() == null
            || !ticket.expiresAt().isAfter(now)
            || ticket.lastUsedAt() != null) {
            if (ticket.id() != null
                && ticket.expiresAt() != null
                && !ticket.expiresAt().isAfter(now)) {
                tickets.markExpired(ticket.id());
            }
            throw invalidTicket();
        }
        requirePrincipalAndScope(ticket, request);

        FileThumbnailSource source;
        try {
            source = FileThumbnailSource.valueOf(ticket.sourceType());
        } catch (RuntimeException exception) {
            throw invalidTicket();
        }
        FileThumbnailTarget frozen = new FileThumbnailTarget(
            ticket.projectId(), ticket.fileId(), ticket.revisionId(),
            ticket.sourceObjectVersionId(), ticket.thumbnailStorageObjectId(), source,
            ticket.sourceReferenceId(), ticket.contentType(), ticket.checksum(),
            ticket.sizeBytes(), null, null, null
        );
        FileThumbnailTarget current = resolver.findCurrent(
            ticket.projectId(), ticket.fileId(), ticket.revisionId()
        ).orElseThrow(FileThumbnailAccessCoordinator::versionChanged);
        if (!FileThumbnailBindingRepository.sameTarget(frozen, current)) {
            throw versionChanged();
        }
        FileThumbnailBindingRepository.BindingRow binding = bindings
            .findReady(ticket.bindingId())
            .orElseThrow(FileThumbnailAccessCoordinator::versionChanged);
        if (binding.rowVersion() != ticket.bindingRowVersion()
            || !Objects.equals(binding.projectId(), ticket.projectId())
            || !Objects.equals(binding.fileId(), ticket.fileId())
            || !Objects.equals(binding.revisionId(), ticket.revisionId())
            || !Objects.equals(
                binding.thumbnailStorageObjectId(), ticket.thumbnailStorageObjectId()
            )) {
            throw versionChanged();
        }

        StorageService.StoredResource opened = storage.openStoredObject(
            ticket.thumbnailStorageObjectId(), ticket.contentType()
        );
        try {
            if (opened == null
                || opened.resource() == null
                || !Boolean.TRUE.equals(opened.objectReadable())
                || !Objects.equals(opened.contentLength(), ticket.sizeBytes())
                || !isImage(opened.contentType())) {
                throw versionChanged();
            }
            tickets.markUsed(ticket.id(), now);
            return new OpenedThumbnail(
                opened.resource(), opened.contentType(), opened.contentLength(),
                fileName(opened.contentType())
            );
        } catch (RuntimeException exception) {
            closeQuietly(opened == null ? null : opened.resource());
            throw exception;
        }
    }

    private static void requirePrincipalAndScope(
        FileThumbnailAccessTicketRepository.TicketRow ticket,
        OpenRequest request
    ) {
        if (!Objects.equals(ticket.surface(), request.surface().name())
            || !Objects.equals(ticket.userId(), request.userId())
            || !Objects.equals(ticket.sessionId(), request.sessionId())
            || !Objects.equals(ticket.memberId(), request.memberId())
            || ticket.memberAuthVersion() != request.memberAuthVersion()
            || !Objects.equals(ticket.projectId(), request.projectId())
            || !Objects.equals(ticket.opaqueFileId(), request.opaqueFileId())) {
            throw invalidTicket();
        }
    }

    private static void validateIssueRequest(IssueRequest request) {
        if (request == null
            || request.surface() == null
            || !positive(request.userId())
            || !positive(request.sessionId())
            || !validMember(request.memberId(), request.memberAuthVersion())
            || !positive(request.projectId())
            || !positive(request.fileId())
            || !positive(request.revisionId())
            || blank(request.opaqueFileId())
            || blank(request.opaqueRevisionId())
            || request.expectedSource() == null) {
            throw invalidContext();
        }
    }

    private static void validateOpenRequest(OpenRequest request) {
        if (request == null
            || request.surface() == null
            || blank(request.rawToken())
            || !positive(request.userId())
            || !positive(request.sessionId())
            || !validMember(request.memberId(), request.memberAuthVersion())
            || !positive(request.projectId())
            || blank(request.opaqueFileId())) {
            throw invalidTicket();
        }
    }

    private static boolean validMember(Long memberId, long authVersion) {
        return memberId == null ? authVersion == 0 : memberId > 0 && authVersion > 0;
    }

    private static boolean positive(Long value) {
        return value != null && value > 0;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean isImage(String contentType) {
        try {
            return "image".equalsIgnoreCase(
                MediaType.parseMediaType(contentType).getType()
            );
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static String fileName(String contentType) {
        String subtype;
        try {
            subtype = MediaType.parseMediaType(contentType).getSubtype()
                .toLowerCase(Locale.ROOT);
        } catch (RuntimeException exception) {
            subtype = "bin";
        }
        return "thumbnail." + switch (subtype) {
            case "jpeg" -> "jpg";
            case "svg+xml" -> "svg";
            default -> subtype.replaceAll("[^a-z0-9]", "");
        };
    }

    private static void closeQuietly(Resource resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.getInputStream().close();
        } catch (IOException ignored) {
            // The authorization or version failure remains the useful result.
        }
    }

    private static BusinessException invalidContext() {
        return new BusinessException(
            "FILE_THUMBNAIL_NOT_AVAILABLE",
            "当前文件版本没有可用缩略图",
            HttpStatus.PRECONDITION_FAILED
        );
    }

    private static BusinessException notAvailable() {
        return new BusinessException(
            "FILE_THUMBNAIL_NOT_AVAILABLE",
            "当前文件版本没有可用缩略图",
            HttpStatus.PRECONDITION_FAILED
        );
    }

    private static BusinessException versionChanged() {
        return FileThumbnailBindingRepository.versionChanged();
    }

    private static BusinessException invalidTicket() {
        return new BusinessException(
            "FILE_THUMBNAIL_TICKET_INVALID",
            "缩略图访问凭证不存在或已过期",
            HttpStatus.NOT_FOUND
        );
    }

    public enum Surface {
        COLLAB,
        MOBILE
    }

    public record IssueRequest(
        Surface surface,
        Long userId,
        Long sessionId,
        Long memberId,
        long memberAuthVersion,
        Long projectId,
        Long fileId,
        String opaqueFileId,
        Long revisionId,
        String opaqueRevisionId,
        FileThumbnailSource expectedSource
    ) {
    }

    public record OpenRequest(
        Surface surface,
        String rawToken,
        Long userId,
        Long sessionId,
        Long memberId,
        long memberAuthVersion,
        Long projectId,
        String opaqueFileId
    ) {
    }

    public record IssuedThumbnailTicket(
        String token,
        FileThumbnailTarget target,
        Instant expiresAt
    ) {
    }

    public record OpenedThumbnail(
        Resource resource,
        String contentType,
        Long contentLength,
        String fileName
    ) {
    }
}
