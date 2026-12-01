package com.occupify.identity.listener;

import static com.occupify.identity.constant.RedisConstants.KEY_PREFIX_USER_SESSIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.occupify.identity.entity.User;
import com.occupify.identity.enums.UserRole;
import com.occupify.identity.enums.UserStatus;
import com.occupify.identity.event.UserStatusChangedEvent;
import com.occupify.identity.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

@ExtendWith(MockitoExtension.class)
class UserStatusEventListenerTest {

    @Mock private UserRepository userRepository;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private RedisScript<Long> revokeAllSessionsScript;

    private UserStatusEventListener listener;
    private UUID userId;
    private User user;

    @BeforeEach
    void setUp() {
        listener = new UserStatusEventListener(userRepository, redisTemplate, revokeAllSessionsScript);
        userId = UUID.randomUUID();
        user = new User(
                userId,
                "user@occupify.app",
                "hashed-pw",
                UserRole.USER.name(),
                UserStatus.ACTIVE.name(),
                Instant.now(),
                Instant.now());
    }

    @Test
    @DisplayName("Should lock (BANNED) user, store reason, and revoke all Redis sessions")
    void handleUserStatusChanged_shouldLockUserAndRevokeSessions() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(redisTemplate.execute(eq(revokeAllSessionsScript), eq(List.of(KEY_PREFIX_USER_SESSIONS + "user@occupify.app"))))
                .thenReturn(2L);

        UserStatusChangedEvent event = new UserStatusChangedEvent(
                userId, "BANNED", "Abuse detected", UUID.randomUUID(), Instant.now());

        listener.handleUserStatusChanged(event);

        assertThat(user.getStatus()).isEqualTo(UserStatus.BANNED.name());
        assertThat(user.getStatusReason()).isEqualTo("Abuse detected");
        assertThat(user.getDeletedAt()).isNull();
        verify(userRepository).save(user);
        verify(redisTemplate).execute(eq(revokeAllSessionsScript), eq(List.of(KEY_PREFIX_USER_SESSIONS + "user@occupify.app")));
    }

    @Test
    @DisplayName("Should soft delete user, set deletedAt and nullable reason, and revoke all sessions")
    void handleUserStatusChanged_shouldDeleteUserAndRevokeSessions() {
        Instant occurredAt = Instant.parse("2026-11-25T10:00:00Z");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        UserStatusChangedEvent event = new UserStatusChangedEvent(
                userId, "DELETED", null, UUID.randomUUID(), occurredAt);

        listener.handleUserStatusChanged(event);

        assertThat(user.getStatus()).isEqualTo(UserStatus.DELETED.name());
        assertThat(user.getStatusReason()).isNull();
        assertThat(user.getDeletedAt()).isEqualTo(occurredAt);
        verify(userRepository).save(user);
        verify(redisTemplate).execute(eq(revokeAllSessionsScript), eq(List.of(KEY_PREFIX_USER_SESSIONS + "user@occupify.app")));
    }

    @Test
    @DisplayName("Should unlock user back to ACTIVE, clear statusReason, and not revoke sessions")
    void handleUserStatusChanged_shouldUnlockUser() {
        user.setStatus(UserStatus.BANNED.name());
        user.setStatusReason("Previous violation");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        UserStatusChangedEvent event = new UserStatusChangedEvent(
                userId, "ACTIVE", null, UUID.randomUUID(), Instant.now());

        listener.handleUserStatusChanged(event);

        assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE.name());
        assertThat(user.getStatusReason()).isNull();
        verify(userRepository).save(user);
        verifyNoInteractions(redisTemplate);
    }

    @Test
    @DisplayName("Should be idempotent when user already has target status and reason")
    void handleUserStatusChanged_shouldBeIdempotent() {
        user.setStatus(UserStatus.BANNED.name());
        user.setStatusReason("Same reason");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        UserStatusChangedEvent event = new UserStatusChangedEvent(
                userId, "BANNED", "Same reason", UUID.randomUUID(), Instant.now());

        listener.handleUserStatusChanged(event);

        verify(userRepository, never()).save(any());
        verify(redisTemplate).execute(eq(revokeAllSessionsScript), eq(List.of(KEY_PREFIX_USER_SESSIONS + "user@occupify.app")));
    }

    @Test
    @DisplayName("Should skip invalid events or unknown status gracefully")
    void handleUserStatusChanged_shouldIgnoreInvalidEvents() {
        listener.handleUserStatusChanged(null);
        listener.handleUserStatusChanged(new UserStatusChangedEvent(null, "BANNED", null, null, Instant.now()));
        listener.handleUserStatusChanged(new UserStatusChangedEvent(userId, "UNKNOWN_STATE", null, null, Instant.now()));

        verify(userRepository, never()).save(any());
        verifyNoInteractions(redisTemplate);
    }
}
