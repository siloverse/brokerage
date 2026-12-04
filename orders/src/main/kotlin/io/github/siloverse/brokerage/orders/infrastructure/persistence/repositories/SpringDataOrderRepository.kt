package io.github.siloverse.brokerage.orders.infrastructure.persistence.repositories

import io.github.siloverse.brokerage.orders.infrastructure.persistence.entities.OrderEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SpringDataOrderRepository : JpaRepository<OrderEntity, Long> {

    fun findByUuid(uuid: UUID): OrderEntity?

    fun findByUserUuidAndIdempotencyKey(userUuid: UUID, idempotencyKey: UUID): OrderEntity?
}
