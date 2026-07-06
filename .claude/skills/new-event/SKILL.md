---
name: new-event
description: >
  Wire a new cross-module RabbitMQ event in TabMates Server. Use when one module must
  react to something happening in another module (feature modules never call each other
  directly). Triggers: "new event", "publish event", "notify module", "rabbitmq listener",
  "cross-module communication".
---

# New Cross-Module Event

Feature modules (`user`, `tabgroup`, `notification`) never depend on each other — all cross-module communication goes through RabbitMQ topic exchanges defined in `common/`.

1. **Define the event** as a subtype of the relevant `sealed class` hierarchy under `TabMatesEvent` in `common/src/main/kotlin/…/domain/events/`. Use domain type aliases (`UserId`, `GroupId`, …) from `common/domain/type/`, not raw `UUID`.
2. **Add the routing key** as a constant in the companion `*EventConstants` object next to the event.
3. **Queue + binding** (only if a new queue is needed):
   - Queue name constant in `common/infra/messagequeue/MessageQueues.kt`.
   - Exchange/queue/binding beans in `common/infra/messagequeue/RabbitMqConfig.kt`.
   - Extend `common/src/test/kotlin/…/RabbitMqConfigTest.kt` to cover the new binding.
4. **Publish** from the producing module's service layer via `EventPublisher.publish(event)` (`common/infra/messagequeue/`).
5. **Consume** in the receiving module: listener class in `{module}/…/infra/messaging/` with `@RabbitListener(queues = [MessageQueues.QUEUE_NAME])` (see `notification` module or `tabgroup/…/infra/messaging/TabGroupUserEventListener.kt` for the pattern).
6. **Verify**: `./gradlew build`; listener retry behavior comes from `spring.rabbitmq.listener.simple.retry` in `app/src/main/resources/application.yml` (3 attempts, exponential backoff) — handlers must be idempotent because redelivery can occur.
