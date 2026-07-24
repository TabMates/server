package de.tabmates.server.common.infra.messagequeue

import de.tabmates.server.common.domain.events.TabMatesEvent
import org.slf4j.LoggerFactory
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.stereotype.Component

@Component
class EventPublisher(
    private val rabbitTemplate: RabbitTemplate,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * Publishes an event, returning `true` if it was handed to the broker without error and `false`
     * if the send failed (e.g. broker unreachable) — never throws. Most callers can ignore the
     * result (fire-and-forget); callers that must not lose the event (e.g. the account-deletion
     * cascade) act on `false` by keeping a retry marker so a sweep can re-publish it.
     */
    fun <T : TabMatesEvent> publish(event: T): Boolean {
        return try {
            rabbitTemplate.convertAndSend(
                event.exchange,
                event.eventKey,
                event,
            )
            logger.info("Published event: ${event.eventKey} to exchange: ${event.exchange}")
            true
        } catch (e: Exception) {
            logger.error("Failed to publish event: ${event.eventKey} to exchange: ${event.exchange}", e)
            false
        }
    }
}
