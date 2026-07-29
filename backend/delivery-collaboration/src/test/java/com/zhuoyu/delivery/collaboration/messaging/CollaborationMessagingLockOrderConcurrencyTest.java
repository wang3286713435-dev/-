package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ConversationView;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;

class CollaborationMessagingLockOrderConcurrencyTest {

    private static final Long PROJECT_ID = 503L;
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");
    private static final String CONVERSATION_ID =
        "cnv_0123456789abcdef0123456789abcdef";

    @Test
    void centralRevokeAndMessageSendUseCoreUserThenMemberOrderWithoutDeadlock()
        throws Exception {
        LockProbe locks = new LockProbe();
        MessagingRepository repository = lockAwareRepository(locks);
        Member actor = member(21L, 7L, "mbr_0123456789abcdef0123456789abcdef");
        Conversation discussion = discussion();
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actor.id()))
            .thenReturn(Optional.of(actor));
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor))
            .thenReturn(Optional.of(discussion));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            discussion.id(),
            actor,
            "device:revoke-race"
        )).thenReturn(Optional.empty());
        when(repository.countMessagesInWindow(PROJECT_ID, actor, 10)).thenAnswer(invocation -> {
            locks.releaseAll();
            return 1;
        });
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
        properties.setMessagesPerTenSeconds(1);
        var writer = new CollaborationMessageWriteService(
            properties,
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            mock(ProjectAuthorizationApplicationService.class)
        );
        CountDownLatch revokeHasCoreUser = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var revoke = executor.submit(() -> {
                locks.lockUsers(List.of(actor.userId()));
                revokeHasCoreUser.countDown();
                Thread.sleep(100);
                locks.lockMembers(List.of(actor.id()));
                locks.releaseAll();
                return true;
            });
            assertThat(revokeHasCoreUser.await(1, TimeUnit.SECONDS)).isTrue();
            var send = executor.submit(() -> {
                try {
                    writer.execute(new CollaborationMessageWriteService.Command(
                        PROJECT_ID,
                        context(actor),
                        actor,
                        CONVERSATION_ID,
                        "device:revoke-race",
                        "a".repeat(64),
                        "撤权并发验证",
                        List.of()
                    ));
                    return false;
                } catch (MessagingRateLimitException expected) {
                    return true;
                } finally {
                    locks.releaseAll();
                }
            });

            assertThat(revoke.get(2, TimeUnit.SECONDS)).isTrue();
            assertThat(send.get(2, TimeUnit.SECONDS)).isTrue();
        }
        locks.assertEveryThreadUsedCoreUserBeforeMember();
    }

    @Test
    void oppositeDirectConversationRequestsUseTheSameSortedLockSet() throws Exception {
        LockProbe locks = new LockProbe();
        MessagingRepository repository = lockAwareRepository(locks);
        Member actorA = member(21L, 7L, "mbr_0123456789abcdef0123456789abcdef");
        Member actorB = member(22L, 8L, "mbr_ffffffffffffffffffffffffffffffff");
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actorA.id()))
            .thenReturn(Optional.of(actorA));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actorB.id()))
            .thenReturn(Optional.of(actorB));
        Conversation direct = new Conversation(
            41L,
            CONVERSATION_ID,
            Conversation.Type.DIRECT,
            0,
            actorA.id(),
            actorB.id()
        );
        when(repository.openDirect(eq(PROJECT_ID), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any())).thenReturn(direct);
        when(repository.describeVisibleConversation(
            eq(PROJECT_ID),
            eq(direct),
            org.mockito.ArgumentMatchers.any()
        )).thenAnswer(invocation -> {
            Member actor = invocation.getArgument(2);
            Member counterpart = actor.id().equals(actorA.id()) ? actorB : actorA;
            locks.releaseAll();
            return new ConversationView(direct, counterpart, null, 0, 0, 0);
        });
        var writer = new CollaborationConversationWriteService(
            repository,
            mock(ProjectAuthorizationApplicationService.class)
        );
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var aToB = executor.submit(() -> {
                start.await();
                try {
                    return writer.openDirect(
                        new CollaborationConversationWriteService.OpenDirectCommand(
                            PROJECT_ID,
                            context(actorA),
                            actorA,
                            actorB
                        )
                    );
                } finally {
                    locks.releaseAll();
                }
            });
            var bToA = executor.submit(() -> {
                start.await();
                try {
                    return writer.openDirect(
                        new CollaborationConversationWriteService.OpenDirectCommand(
                            PROJECT_ID,
                            context(actorB),
                            actorB,
                            actorA
                        )
                    );
                } finally {
                    locks.releaseAll();
                }
            });
            start.countDown();

            assertThat(aToB.get(2, TimeUnit.SECONDS).view().conversation()).isEqualTo(direct);
            assertThat(bToA.get(2, TimeUnit.SECONDS).view().conversation()).isEqualTo(direct);
        }
        locks.assertEveryThreadUsedExactOrder(
            List.of("U:7", "U:8", "M:21", "M:22")
        );
    }

    private static MessagingRepository lockAwareRepository(LockProbe locks) {
        MessagingRepository repository = mock(MessagingRepository.class);
        when(repository.lockCoreUsersInOrder(anyList())).thenAnswer(invocation -> {
            List<Long> ids = List.copyOf(invocation.getArgument(0));
            locks.lockUsers(ids);
            return ids;
        });
        when(repository.lockInternalMembersInOrder(eq(PROJECT_ID), anyList()))
            .thenAnswer(invocation -> {
                List<Long> ids = List.copyOf(invocation.getArgument(1));
                locks.lockMembers(ids);
                return ids.stream().map(id -> new LockedMember(id, 3)).toList();
            });
        return repository;
    }

    private static WorkspaceAccessContext context(Member actor) {
        return new WorkspaceAccessContext(
            1L,
            actor.userId(),
            PROJECT_ID,
            actor.id(),
            ProjectMembership.MemberType.INTERNAL,
            3,
            NOW.plusSeconds(600)
        );
    }

    private static Member member(long id, long userId, String publicId) {
        return new Member(
            id,
            publicId,
            userId,
            "员工" + userId,
            2,
            NOW.minusSeconds(60)
        );
    }

    private static Conversation discussion() {
        return new Conversation(
            31L,
            CONVERSATION_ID,
            Conversation.Type.PROJECT_DISCUSSION,
            7,
            null,
            null
        );
    }

    private static final class LockProbe {

        private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
        private final ThreadLocal<List<ReentrantLock>> held =
            ThreadLocal.withInitial(ArrayList::new);
        private final Map<String, List<String>> orderByThread = new ConcurrentHashMap<>();

        void lockUsers(List<Long> ids) {
            lock("U", ids);
        }

        void lockMembers(List<Long> ids) {
            lock("M", ids);
        }

        private void lock(String kind, List<Long> ids) {
            List<Long> sorted = ids.stream().distinct().sorted().toList();
            if (!ids.equals(sorted)) {
                throw new AssertionError("lock ids must already be sorted and unique");
            }
            for (Long id : ids) {
                String key = kind + ":" + id;
                ReentrantLock lock = locks.computeIfAbsent(key, ignored -> new ReentrantLock());
                lock.lock();
                held.get().add(lock);
                orderByThread.computeIfAbsent(
                    Thread.currentThread().getName(),
                    ignored -> new CopyOnWriteArrayList<>()
                ).add(key);
            }
        }

        void releaseAll() {
            List<ReentrantLock> acquired = held.get();
            for (int index = acquired.size() - 1; index >= 0; index--) {
                acquired.get(index).unlock();
            }
            acquired.clear();
        }

        void assertEveryThreadUsedCoreUserBeforeMember() {
            assertThat(orderByThread).isNotEmpty();
            orderByThread.values().forEach(order -> {
                int firstMember = firstIndexStartingWith(order, "M:");
                int lastUser = lastIndexStartingWith(order, "U:");
                assertThat(firstMember).isGreaterThan(lastUser);
            });
        }

        void assertEveryThreadUsedExactOrder(List<String> expected) {
            assertThat(orderByThread).hasSize(2);
            orderByThread.values().forEach(order -> assertThat(order).isEqualTo(expected));
        }

        private static int firstIndexStartingWith(List<String> values, String prefix) {
            for (int index = 0; index < values.size(); index++) {
                if (values.get(index).startsWith(prefix)) return index;
            }
            return Integer.MAX_VALUE;
        }

        private static int lastIndexStartingWith(List<String> values, String prefix) {
            for (int index = values.size() - 1; index >= 0; index--) {
                if (values.get(index).startsWith(prefix)) return index;
            }
            return -1;
        }
    }
}
