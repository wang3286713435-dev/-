package com.zhuoyu.delivery.collaboration.messaging;

final class MessagingMemberUnavailableException extends RuntimeException {

    MessagingMemberUnavailableException() {
        super("Active collaboration member is unavailable");
    }
}
