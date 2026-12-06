package io.github.siloverse.brokerage.orders.infrastructure.persistence.entities

import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.UpdateTimestamp
import java.time.OffsetDateTime
import java.util.UUID

@Entity
@Table(name = "orders")
class OrderEntity(

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", updatable = false)
    var id: Long? = null,

    @Column(name = "uuid", nullable = false, updatable = false)
    var uuid: UUID = UUID(0, 0),

    @Column(name = "user_uuid", nullable = false, updatable = false)
    var userUuid: UUID = UUID(0, 0),

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    var idempotencyKey: UUID = UUID(0, 0),

    @Column(name = "instrument", nullable = false, updatable = false)
    var instrument: String = "",

    @Enumerated(EnumType.STRING)
    @Column(name = "side", nullable = false, updatable = false)
    var side: Side = Side.BUY,

    @Column(name = "quantity", nullable = false, updatable = false)
    var quantity: Long = 0,

    @Column(name = "limit_price_minor", nullable = false, updatable = false)
    var limitPriceMinor: Long = 0,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    var status: OrderStatus = OrderStatus.RESERVING,

    @Enumerated(EnumType.STRING)
    @Column(name = "abandon_reason")
    var abandonReason: AbandonReason? = null,

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: OffsetDateTime = OffsetDateTime.now(),

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    var updatedAt: OffsetDateTime = OffsetDateTime.now(),
)
