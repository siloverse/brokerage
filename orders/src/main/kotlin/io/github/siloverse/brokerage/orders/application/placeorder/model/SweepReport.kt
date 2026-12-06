package io.github.siloverse.brokerage.orders.application.placeorder.model

data class SweepReport(
    val placed: Int,
    val abandoned: Int,
    val failed: Int,
)