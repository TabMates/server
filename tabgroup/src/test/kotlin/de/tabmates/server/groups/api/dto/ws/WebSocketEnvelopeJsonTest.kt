package de.tabmates.server.groups.api.dto.ws

import org.junit.jupiter.api.Test
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The envelope's `requestId` is what makes an inbound write addressable, so it is required rather
 * than optional — a frame the server cannot answer by name is one the client cannot safely hold a
 * pending write for. These pin down that a missing or null id is a parse failure (answered with
 * `INVALID_JSON`) rather than something that quietly slips through as an unacknowledgeable write.
 */
class WebSocketEnvelopeJsonTest {
    private val mapper = JsonMapper.builder().addModule(kotlinModule()).build()

    @Test
    fun `an envelope carrying a requestId deserializes`() {
        val json = """{"type":"NEW_TAB_ENTRY","payload":"{}","requestId":"req-1"}"""

        val message = mapper.readValue(json, IncomingWebSocketMessage::class.java)

        assertEquals(IncomingWebSocketMessageType.NEW_TAB_ENTRY, message.type)
        assertEquals("req-1", message.requestId)
    }

    @Test
    fun `an envelope without a requestId fails to deserialize`() {
        val json = """{"type":"NEW_TAB_ENTRY","payload":"{}"}"""

        assertFailsWith<JacksonException> {
            mapper.readValue(json, IncomingWebSocketMessage::class.java)
        }
    }

    @Test
    fun `an envelope with an explicit null requestId fails to deserialize`() {
        val json = """{"type":"UPDATED_TAB_ENTRY","payload":"{}","requestId":null}"""

        assertFailsWith<JacksonException> {
            mapper.readValue(json, IncomingWebSocketMessage::class.java)
        }
    }

    @Test
    fun `a broadcast serializes with a null requestId`() {
        val json =
            mapper.writeValueAsString(
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.NEW_TAB_ENTRY,
                    payload = "{}",
                ),
            )

        assertTrue(json.contains(""""requestId":null"""), json)
    }

    @Test
    fun `a correlated frame serializes with its requestId`() {
        val json =
            mapper.writeValueAsString(
                OutgoingWebSocketMessage(
                    type = OutgoingWebSocketMessageType.ACK,
                    payload = "{}",
                    requestId = "req-1",
                ),
            )

        assertTrue(json.contains(""""requestId":"req-1""""), json)
    }
}
