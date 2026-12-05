package io.github.siloverse.brokerage.orders.infrastructure.web.controllers

import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderInstruction
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderReceipt
import io.github.siloverse.brokerage.orders.application.placeorder.services.PlaceOrderService
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.order.exception.IdempotencyKeyReusedException
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.infrastructure.web.model.request.PlaceOrderRequest
import io.github.siloverse.brokerage.orders.infrastructure.web.model.response.OrderRefusedResponse
import io.github.siloverse.brokerage.orders.infrastructure.web.model.response.OrderResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/orders")
class OrderController(private val placeOrderService: PlaceOrderService) {

    private val logger = LoggerFactory.getLogger(javaClass)

    @PostMapping
    fun placeOrder(
        @RequestHeader("Idempotency-Key") idempotencyKey: UUID,
        @RequestBody request: PlaceOrderRequest,
    ): ResponseEntity<*> {
        logger.info("order requested: key={} user={}", idempotencyKey, request.userUuid)
        val receipt = placeOrderService.placeOrder(
            PlaceOrderInstruction(
                userUuid = request.userUuid,
                idempotencyKey = idempotencyKey,
                instrument = Instrument(request.instrument),
                side = request.side,
                quantity = Quantity(request.quantity),
                limitPrice = Price(request.limitPriceMinor),
            )
        )
        return when (receipt) {
            is PlaceOrderReceipt.Placed -> {
                val status = if (receipt.replayed) HttpStatus.OK else HttpStatus.CREATED
                ResponseEntity.status(status).body(receipt.order.toResponse())
            }

            is PlaceOrderReceipt.Abandoned ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(OrderRefusedResponse(orderUuid = receipt.order.uuid, reason = receipt.reason))

            is PlaceOrderReceipt.InProgress ->
                ResponseEntity.status(HttpStatus.ACCEPTED).body(receipt.order.toResponse())
        }
    }

    @ExceptionHandler(IdempotencyKeyReusedException::class)
    fun keyReused(e: IdempotencyKeyReusedException): ResponseEntity<Map<String, String?>> =
        ResponseEntity.unprocessableEntity().body(mapOf("error" to e.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(e: IllegalArgumentException): ResponseEntity<Map<String, String?>> =
        ResponseEntity.badRequest().body(mapOf("error" to e.message))

    private fun Order.toResponse() = OrderResponse(
        uuid = uuid,
        userUuid = userUuid,
        instrument = instrument.symbol,
        side = side,
        quantity = quantity.shares,
        limitPriceMinor = limitPrice.minorUnits,
        status = status,
    )
}
