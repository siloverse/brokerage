package io.github.siloverse.brokerage.orders.infrastructure.persistence.repositories

import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.infrastructure.persistence.entities.OrderEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import java.util.UUID

interface SpringDataOrderRepository : JpaRepository<OrderEntity, Long> {

    fun findByUuid(uuid: UUID): OrderEntity?

    fun findByUserUuidAndIdempotencyKey(userUuid: UUID, idempotencyKey: UUID): OrderEntity?

    @Modifying
    @Transactional(transactionManager = "ordersTransactionManager")
    @Query(
        """
    update OrderEntity o
       set o.status = :to, o.updatedAt = :now
     where o.uuid = :uuid and o.status = :from
"""
    )
    fun changeStatus(uuid: UUID, from: OrderStatus, to: OrderStatus, now: OffsetDateTime): Int

    @Modifying
    @Transactional(transactionManager = "ordersTransactionManager")
    @Query("delete from OrderEntity o where o.uuid = :uuid and o.status = :status")
    fun deleteInStatus(uuid: UUID, status: OrderStatus): Int
}
