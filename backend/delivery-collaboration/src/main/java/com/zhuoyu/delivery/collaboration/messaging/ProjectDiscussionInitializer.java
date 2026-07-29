package com.zhuoyu.delivery.collaboration.messaging;

import org.springframework.stereotype.Component;

@Component
public class ProjectDiscussionInitializer {

    private final MessagingRepository repository;

    public ProjectDiscussionInitializer(MessagingRepository repository) {
        this.repository = repository;
    }

    public void ensure(Long projectId, Long creatorMemberId) {
        repository.ensureProjectDiscussion(projectId, creatorMemberId);
    }
}
