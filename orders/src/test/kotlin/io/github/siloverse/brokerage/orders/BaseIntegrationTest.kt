package io.github.siloverse.brokerage.orders

import io.github.siloverse.brokerage.ledger.api.holds.services.Holds
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc

@SpringBootTest(classes = [OrdersTestApplication::class])
@AutoConfigureMockMvc
abstract class BaseIntegrationTest {

    @Autowired
    protected lateinit var mvc: MockMvc

    @MockitoBean
    lateinit var holds: Holds
}
