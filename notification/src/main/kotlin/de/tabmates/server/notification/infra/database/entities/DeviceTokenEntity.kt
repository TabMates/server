package de.tabmates.server.notification.infra.database.entities

import de.tabmates.server.common.domain.type.UserId
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.hibernate.annotations.CreationTimestamp
import java.time.Instant

@Entity
@Table(
    name = "device_tokens",
    schema = "notification_service",
    indexes = [
        Index(name = "idx_device_tokens_user_id", columnList = "user_id"),
        Index(name = "idx_device_tokens_token", columnList = "token", unique = true),
        Index(name = "idx_device_tokens_fid", columnList = "fid", unique = true),
    ],
)
class DeviceTokenEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0,
    @Column(nullable = false)
    var userId: UserId,
    // Legacy FCM registration token. Null for clients that register by FID only; at least one of
    // token and fid is set (device_tokens_target_check).
    var token: String?,
    // Firebase Installation ID: the preferred send target and the installation's stable identity.
    var fid: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var platform: PlatformEntity,
    // BCP-47 language tag; drives per-device localization of push content.
    @Column(nullable = false, length = 35)
    var locale: String = "en",
    @CreationTimestamp
    var createdAt: Instant = Instant.now(),
)
