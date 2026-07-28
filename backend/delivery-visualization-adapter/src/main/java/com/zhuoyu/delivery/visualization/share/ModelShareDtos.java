package com.zhuoyu.delivery.visualization.share;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;

public final class ModelShareDtos {

    private ModelShareDtos() {
    }

    public record ShareStatusResponse(
        boolean ready,
        boolean shareAllowed,
        boolean active,
        String shareId,
        String provider,
        Instant expiresAt,
        String unavailableCode
    ) {
    }

    public record CreateShareRequest(
        @Min(1) @Max(30) Integer expiresInDays,
        Boolean confirmed
    ) {
    }

    public record CreateShareResponse(
        String shareId,
        String publicUrl,
        String provider,
        Instant expiresAt
    ) {
    }

    public record ExchangeShareRequest(@NotBlank String secret) {
    }

    public record PublicViewerSessionResponse(
        String sessionId,
        String viewerType,
        String provider,
        String modelName,
        String versionLabel,
        Instant shareExpiresAt,
        Instant sessionExpiresAt,
        String assetUrl,
        String engineStaticBase,
        boolean canRotate,
        boolean canZoom,
        boolean canPick,
        boolean canExplode
    ) {
    }
}
