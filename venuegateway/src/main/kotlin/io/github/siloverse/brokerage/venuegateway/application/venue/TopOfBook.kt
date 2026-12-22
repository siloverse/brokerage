package io.github.siloverse.brokerage.venuegateway.application.venue

import io.github.siloverse.brokerage.venuegateway.domain.Price
import io.github.siloverse.brokerage.venuegateway.domain.Instrument
import java.time.Instant

data class TopOfBook(
    val instrument: Instrument,
    val bid: Price?,
    val ask: Price?,
    val venueTime: Instant,
)
