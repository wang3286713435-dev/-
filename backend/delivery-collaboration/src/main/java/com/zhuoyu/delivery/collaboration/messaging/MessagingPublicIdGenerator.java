package com.zhuoyu.delivery.collaboration.messaging;

import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

@Component
public class MessagingPublicIdGenerator {

    private static final int RANDOM_BYTES = 16;
    private final SecureRandom secureRandom = new SecureRandom();

    public String memberId() {
        return random("mbr_");
    }

    public String conversationId() {
        return random("cnv_");
    }

    public String messageId() {
        return random("msg_");
    }

    public String notificationId() {
        return random("ntf_");
    }

    private String random(String prefix) {
        byte[] bytes = new byte[RANDOM_BYTES];
        secureRandom.nextBytes(bytes);
        return prefix + HexFormat.of().formatHex(bytes);
    }
}
