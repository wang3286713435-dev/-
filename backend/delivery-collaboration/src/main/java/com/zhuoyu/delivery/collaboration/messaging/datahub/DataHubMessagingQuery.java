package com.zhuoyu.delivery.collaboration.messaging.datahub;

import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.InboxResponse;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.UnreadSummary;

public interface DataHubMessagingQuery {

    InboxResponse inbox(String cursor, int limit);

    UnreadSummary unreadSummary();
}
