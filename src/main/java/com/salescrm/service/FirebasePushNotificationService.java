package com.salescrm.service;

import com.google.firebase.messaging.*;
import com.salescrm.domain.UserDeviceToken;
import com.salescrm.repository.UserDeviceTokenRepository;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Push notifications. The user_device_tokens table is the only record of who has which device: one row
 * per phone or browser, owned by whoever signed in on it last.
 */
@Service
public class FirebasePushNotificationService {

    private static final Logger LOG = LoggerFactory.getLogger(FirebasePushNotificationService.class);

    @Autowired(required = false)
    private FirebaseMessaging firebaseMessaging;

    @Autowired(required = false)
    private UserDeviceTokenRepository userDeviceTokenRepository;

    @Autowired(required = false)
    private NotificationLogService notificationLogService;

    @Autowired(required = false)
    private MarketingTeamService marketingTeamService;

    // ─── Devices ─────────────────────────────────────────────────────────────

    public void registerDevice(String login, String token, String deviceType, String deviceId) {
        if (userDeviceTokenRepository == null || login == null || token == null || token.isBlank()) return;
        String owner = login.trim().toLowerCase();
        String cleanToken = token.trim();
        String device = deviceId == null || deviceId.isBlank() || deviceId.length() > 64 ? null : deviceId.trim();

        // A phone has one token: a new one replaces the old
        Mono<Long> dropReplaced = device == null
            ? Mono.just(0L)
            : userDeviceTokenRepository.deleteReplaced(device, cleanToken);

        dropReplaced
            .then(userDeviceTokenRepository.findByToken(cleanToken))
            .defaultIfEmpty(new UserDeviceToken())
            .flatMap(row -> {
                row.setUserId(owner);
                row.setToken(cleanToken);
                if (device != null) row.setDeviceId(device);
                if (deviceType != null && !deviceType.isBlank()) row.setDeviceType(deviceType.trim().toUpperCase());
                row.setUpdatedAt(Instant.now());
                return userDeviceTokenRepository.save(row);
            })
            // Old app versions send no device id, so also keep only the most recently used few
            .then(userDeviceTokenRepository.deleteAllButNewest(owner))
            .subscribe(
                removed -> LOG.debug("Registered a device for {} ({} old removed)", owner, removed),
                error -> LOG.warn("Could not register a device for {}: {}", owner, error.getMessage())
            );
    }

    public void removeToken(String token) {
        if (userDeviceTokenRepository == null || token == null || token.isBlank()) return;
        userDeviceTokenRepository
            .deleteByToken(token.trim())
            .subscribe(count -> {}, error -> LOG.warn("Could not remove a device token: {}", error.getMessage()));
    }

    /** How many devices a push to this user would reach. */
    public Mono<Integer> countDevices(String userId) {
        return devicesOf(userId).count().map(Long::intValue);
    }

    private Flux<UserDeviceToken> devicesOf(String userId) {
        if (userDeviceTokenRepository == null || userId == null) return Flux.empty();
        return userDeviceTokenRepository.findAllByUserId(userId.toLowerCase());
    }

    private Flux<UserDeviceToken> allDevices() {
        return userDeviceTokenRepository == null ? Flux.empty() : userDeviceTokenRepository.findAll();
    }

    // ─── Sending ─────────────────────────────────────────────────────────────

    public void sendPushNotification(String userId, String title, String body, Map<String, String> data) {
        // Only ever the user's own devices: no fallback to anybody else's
        send(devicesOf(userId), userId, title, body, data);
    }

    public void sendPushNotificationToAll(String title, String body, Map<String, String> data) {
        send(allDevices(), "all users", title, body, data);
    }

    public void sendChatPushNotification(String recipientId, String recipientLogin, String title, String body, Map<String, String> data) {
        send(devicesOf(recipientLogin != null ? recipientLogin : recipientId), recipientLogin, title, body, data);
    }

    /** Team chat: every device except the author's. */
    public void sendGroupPushNotificationExcept(String senderId, String senderLogin, String title, String body, Map<String, String> data) {
        Flux<UserDeviceToken> others = allDevices()
            .filter(d -> !d.getUserId().equalsIgnoreCase(senderLogin) && !d.getUserId().equalsIgnoreCase(senderId));
        send(others, "team", title, body, data);
    }

    private void send(Flux<UserDeviceToken> devices, String intendedFor, String title, String body, Map<String, String> data) {
        // Alerts are about leads, chat and attendance, which the marketing team does not see
        Flux<UserDeviceToken> allowed = marketingTeamService == null
            ? devices
            : devices.filterWhen(d -> marketingTeamService.isMarketing(d.getUserId()).map(marketing -> !marketing));
        allowed
            .collectList()
            // Firebase's send call blocks, so keep it off the database and web threads
            .publishOn(Schedulers.boundedElastic())
            .subscribe(
                list -> {
                    if (firebaseMessaging == null) {
                        logPush(intendedFor, title, body, data, NotificationLogService.FAILED, "Push is not configured on the server");
                    } else if (list.isEmpty()) {
                        logPush(intendedFor, title, body, data, NotificationLogService.NO_DEVICE, "No phone or browser registered");
                    } else {
                        list.forEach(d -> sendToDevice(d.getToken(), d.getUserId(), title, body, data));
                    }
                },
                error -> LOG.warn("Could not send push to {}: {}", intendedFor, error.getMessage())
            );
    }

    private void sendToDevice(String token, String owner, String title, String body, Map<String, String> data) {
        try {
            String cleanTitle = cleanText(title);
            String cleanBody = cleanText(body);

            String collapseTag = null;
            if (data != null) {
                if ("REMINDER".equals(data.get("type")) && data.get("eventId") != null) {
                    // Per reminder, so one lead's reminders don't replace each other
                    collapseTag = "event_" + data.get("eventId");
                } else if (data.containsKey("leadId") && !data.get("leadId").isBlank()) {
                    collapseTag = "lead_" + data.get("leadId").trim();
                } else if (data.containsKey("messageId") && !data.get("messageId").isBlank()) {
                    collapseTag = "chat_" + data.get("messageId").trim();
                }
            }

            Notification notification = Notification.builder()
                .setTitle(cleanTitle)
                .setBody(cleanBody)
                .build();

            AndroidNotification.Builder androidNotificationBuilder = AndroidNotification.builder()
                .setChannelId("fcm_default_channel")
                .setSound("default")
                .setDefaultSound(true)
                .setDefaultVibrateTimings(true)
                .setPriority(AndroidNotification.Priority.HIGH)
                .setVisibility(AndroidNotification.Visibility.PUBLIC);

            if (collapseTag != null) {
                androidNotificationBuilder.setTag(collapseTag);
            }

            AndroidConfig.Builder androidConfigBuilder = AndroidConfig.builder()
                .setPriority(AndroidConfig.Priority.HIGH)
                .setNotification(androidNotificationBuilder.build());

            if (collapseTag != null) {
                androidConfigBuilder.setCollapseKey(collapseTag);
            }

            WebpushNotification.Builder webpushBuilder = WebpushNotification.builder()
                .setTitle(cleanTitle)
                .setBody(cleanBody)
                .setIcon("/favicon.ico")
                .setBadge("/favicon.ico");

            if (collapseTag != null) {
                webpushBuilder.setTag(collapseTag);
            }

            Map<String, String> payloadData = data != null ? new HashMap<>(data) : new HashMap<>();
            payloadData.putIfAbsent("title", cleanTitle);
            payloadData.putIfAbsent("body", cleanBody);

            WebpushConfig webpushConfig = WebpushConfig.builder()
                .setNotification(webpushBuilder.build())
                .putAllData(payloadData)
                .build();

            Message.Builder messageBuilder = Message.builder()
                .setToken(token)
                .setNotification(notification)
                .setAndroidConfig(androidConfigBuilder.build())
                .setWebpushConfig(webpushConfig)
                .putAllData(payloadData);

            firebaseMessaging.send(messageBuilder.build());
            logPush(owner, title, body, data, NotificationLogService.SENT, "Device " + maskToken(token));
        } catch (FirebaseMessagingException e) {
            LOG.warn("Push to {} failed: {}", owner, e.getMessage());
            logPush(owner, title, body, data, NotificationLogService.FAILED, "Device " + maskToken(token) + ": " + e.getMessage());
            // The app was uninstalled or the token expired
            if (e.getMessagingErrorCode() == MessagingErrorCode.UNREGISTERED) removeToken(token);
        } catch (Exception e) {
            LOG.warn("Push to {} failed: {}", owner, e.getMessage());
            logPush(owner, title, body, data, NotificationLogService.FAILED, e.getMessage());
        }
    }

    private void logPush(String recipient, String title, String body, Map<String, String> data, String status, String detail) {
        if (notificationLogService == null) return;
        String referenceType = null;
        String referenceId = null;
        String type = "GENERAL";
        if (data != null) {
            if (data.get("type") != null) type = data.get("type");
            if (data.get("eventId") != null) {
                referenceType = "EVENT";
                referenceId = data.get("eventId");
            } else if (data.get("leadId") != null) {
                referenceType = "LEAD";
                referenceId = data.get("leadId");
            }
        }
        notificationLogService.record(NotificationLogService.PUSH, type, recipient, cleanText(title), cleanText(body),
            status, detail, referenceType, referenceId);
    }

    String cleanText(String text) {
        if (text == null) return "";
        // Strip emojis and symbols to ensure clean professional notifications
        // Match by code point: a hand-written surrogate range here also deleted hyphens
        return text.replaceAll("[\\p{So}\\p{Cs}\\p{Cn}\\x{FE0F}\\x{200D}]", "").trim();
    }

    private String maskToken(String token) {
        if (token == null || token.length() <= 12) return "***";
        return token.substring(0, 6) + "..." + token.substring(token.length() - 6);
    }
}
