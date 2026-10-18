package com.zhuoyu.delivery.collaboration.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;

import java.time.Instant;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class InMemoryCollaborationStoreTest {

    @Test
    void inMemoryStoreExposesOnlyDeferredWeComOAuthStateOperations() {
        assertThat(Arrays.stream(InMemoryCollaborationStore.class.getDeclaredMethods())
            .filter(method -> Modifier.isPublic(method.getModifiers()))
            .map(java.lang.reflect.Method::getName))
            .containsExactlyInAnyOrder("saveOAuthState", "consumeOAuthState");
    }

    @Test
    void oauthStateIsProjectInviteScopedAndCanOnlyBeConsumedOnce() {
        InMemoryCollaborationStore store = new InMemoryCollaborationStore();
        var state = new InMemoryCollaborationStore.OAuthState(
            "hashed-invitation",
            503L,
            "BIM",
            12L,
            Instant.parse("2026-07-13T10:05:00Z")
        );
        store.saveOAuthState("hashed-state", state, Instant.parse("2026-07-13T10:00:00Z"));

        assertThat(store.consumeOAuthState("hashed-state", Instant.parse("2026-07-13T10:01:00Z"))).contains(state);
        assertThat(store.consumeOAuthState("hashed-state", Instant.parse("2026-07-13T10:01:00Z"))).isEmpty();
    }

    @Test
    void oauthStateStorePurgesExpiredEntriesAndFailsClosedAtHardCapacity() {
        InMemoryCollaborationStore store = new InMemoryCollaborationStore(1);
        Instant now = Instant.parse("2026-07-13T10:00:00Z");
        store.saveOAuthState("first", new InMemoryCollaborationStore.OAuthState(
            null, 503L, "BIM", 12L, now.plusSeconds(60)
        ), now);

        assertThatThrownBy(() -> store.saveOAuthState("second", new InMemoryCollaborationStore.OAuthState(
            null, 503L, "BIM", 12L, now.plusSeconds(60)
        ), now))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_WECOM_STATE_CAPACITY_EXCEEDED");

        store.saveOAuthState("after-expiry", new InMemoryCollaborationStore.OAuthState(
            null, 503L, "BIM", 12L, now.plusSeconds(120)
        ), now.plusSeconds(61));
        assertThat(store.consumeOAuthState("after-expiry", now.plusSeconds(62))).isPresent();
    }
}
