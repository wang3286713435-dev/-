package com.zhuoyu.delivery.collaboration.identity;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;

public class ProviderSubjectHasher {

    private static final String ALGORITHM = "HmacSHA256";
    private final byte[] pepper;

    public ProviderSubjectHasher(String pepper) {
        this.pepper = pepper == null ? new byte[0] : pepper.getBytes(StandardCharsets.UTF_8);
    }

    public String hash(String provider, String tenantKey, String subject) {
        if (pepper.length == 0) {
            throw new BusinessException(
                "COLLABORATION_IDENTITY_NOT_CONFIGURED",
                "协同身份安全密钥尚未配置",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(pepper, ALGORITHM));
            byte[] digest = mac.doFinal((provider + "\u0000" + tenantKey + "\u0000" + subject)
                .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is not available", exception);
        }
    }
}
