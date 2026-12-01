package com.occupify.identity.listener;

import static com.occupify.identity.constant.RedisConstants.KEY_PREFIX_USER_SESSIONS;

import com.occupify.identity.entity.User;
import com.occupify.identity.enums.UserStatus;
import com.occupify.identity.event.UserStatusChangedEvent;
import com.occupify.identity.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Slf4j
@Component
@RequiredArgsConstructor
public class UserStatusEventListener {

    private final UserRepository userRepository;
    private final StringRedisTemplate redisTemplate;
    private final RedisScript<Long> revokeAllSessionsScript;

    @RabbitListener(queues = "${app.rabbitmq.user-status-queue:occupify.identity.user-status.queue}")
    @Transactional
    public void handleUserStatusChanged(UserStatusChangedEvent event) {
        if (event == null || event.userId() == null || !StringUtils.hasText(event.status())) {
            log.warn("[Identity User Status Listener] Received invalid UserStatusChangedEvent: {}", event);
            return;
        }

        UserStatus targetStatus;
        try {
            targetStatus = UserStatus.valueOf(event.status().trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            log.warn("[Identity User Status Listener] Unknown target status [{}] for user [{}], ignoring",
                    event.status(), event.userId());
            return;
        }

        User user = userRepository.findById(event.userId()).orElse(null);
        if (user == null) {
            log.warn("[Identity User Status Listener] User [{}] not found in identity database, skipping",
                    event.userId());
            return;
        }

        String normalizedReason = targetStatus == UserStatus.ACTIVE
                ? null
                : (StringUtils.hasText(event.reason()) ? event.reason().trim() : null);

        boolean sameStatus = targetStatus.name().equalsIgnoreCase(user.getStatus());
        boolean sameReason = Objects.equals(user.getStatusReason(), normalizedReason);
        boolean needsDeletedTimestamp = targetStatus == UserStatus.DELETED && user.getDeletedAt() == null;

        if (!sameStatus || !sameReason || needsDeletedTimestamp) {
            user.setStatus(targetStatus.name());
            user.setStatusReason(normalizedReason);
            if (targetStatus == UserStatus.DELETED && user.getDeletedAt() == null) {
                user.setDeletedAt(event.occurredAt() != null ? event.occurredAt() : Instant.now());
            }
            userRepository.save(user);
            log.info("[Identity User Status Listener] Updated user [{}] status to [{}] (admin=[{}])",
                    user.getId(), targetStatus, event.changedByAdminId());
        } else {
            log.info("[Identity User Status Listener] User [{}] already at status [{}]; idempotent no-op on DB",
                    user.getId(), targetStatus);
        }

        if (targetStatus == UserStatus.BANNED || targetStatus == UserStatus.DELETED) {
            revokeAllUserSessions(user.getEmail());
        }
    }

    private void revokeAllUserSessions(String email) {
        if (!StringUtils.hasText(email)) {
            return;
        }
        String sessionKey = KEY_PREFIX_USER_SESSIONS + email.trim().toLowerCase();
        Long revoked = redisTemplate.execute(revokeAllSessionsScript, List.of(sessionKey));
        log.info("[Identity User Status Listener] Revoked {} active session(s) for user [{}]",
                revoked != null ? revoked : 0L, email);
    }
}
