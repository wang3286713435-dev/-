package com.zhuoyu.delivery.collaboration.messaging;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

final class MessageRequestDigest {

    private MessageRequestDigest() {
    }

    static String sha256(
        CollaborationMessageType type,
        String body,
        List<String> mentionedMemberIds
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateField(digest, type.name());
            updateField(digest, body);
            List<String> sortedMentions = mentionedMemberIds.stream().sorted().toList();
            updateLength(digest, sortedMentions.size());
            sortedMentions.forEach(mention -> updateField(digest, mention));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static void updateField(MessageDigest digest, String value) {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        updateLength(digest, encoded.length);
        digest.update(encoded);
    }

    private static void updateLength(MessageDigest digest, int value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
    }
}
