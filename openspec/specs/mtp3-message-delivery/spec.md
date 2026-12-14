# mtp3-message-delivery Specification

## Purpose

Defines how incoming MTP3 transfer messages are handed to local MTP3 users when the `CACHED_LQ` delivery executor is selected: queue capacity configuration, thread growth, and behavior when the system is saturated.

## Requirements

### Requirement: Configurable delivery queue capacity
When the `CACHED_LQ` executor is selected, the system SHALL read the delivery queue capacity from the `mtp3.executor.queue.size` system property and use `1000` when the property is not set.

#### Scenario: Property not set
- **WHEN** the MTP3 user part starts with `CACHED_LQ` and `mtp3.executor.queue.size` is not defined
- **THEN** the delivery queue capacity is 1000

#### Scenario: Valid property value
- **WHEN** the MTP3 user part starts with `CACHED_LQ` and `mtp3.executor.queue.size` is `5000`
- **THEN** the delivery queue capacity is 5000

### Requirement: Invalid queue capacity does not prevent startup
The system SHALL fall back to the default capacity of 1000 and log a warning when `mtp3.executor.queue.size` is not a positive integer. Starting the MTP3 user part MUST NOT fail because of this property.

#### Scenario: Zero or negative value
- **WHEN** `mtp3.executor.queue.size` is `0` or `-5`
- **THEN** startup succeeds, the capacity is 1000, and a warning naming the invalid value is logged

#### Scenario: Non-numeric value
- **WHEN** `mtp3.executor.queue.size` is `abc`
- **THEN** startup succeeds, the capacity is 1000, and a warning naming the invalid value is logged

### Requirement: Threads are created before messages are queued
The system SHALL create delivery threads, up to the configured thread count, before queueing messages, so that queued messages are not left waiting while the pool is below its maximum size. Idle threads SHALL terminate after a period of inactivity.

#### Scenario: Burst below pool size
- **WHEN** a burst of messages smaller than the configured thread count arrives while the pool is empty
- **THEN** the pool grows to as many threads as there are messages and no message waits in the queue

#### Scenario: Burst above pool size
- **WHEN** more messages arrive than there are threads
- **THEN** the pool never exceeds the configured thread count and the excess messages wait in the queue

#### Scenario: Idle pool shrinks
- **WHEN** no messages arrive for longer than the thread keep-alive period
- **THEN** the idle delivery threads terminate and are created again on demand

### Requirement: Saturation drops messages without failing the caller
When the delivery queue is full and all delivery threads are busy, the system SHALL drop the new message, MUST NOT throw an exception to the code that submitted it, and MUST continue delivering messages already accepted.

#### Scenario: Queue and pool saturated
- **WHEN** a message arrives while the queue is full and the pool is at its maximum size
- **THEN** the message is dropped and the submitting thread returns normally without an exception

#### Scenario: Recovery after saturation
- **WHEN** the load falls and the queue has free capacity again
- **THEN** new messages are accepted and delivered normally

### Requirement: Dropped messages are counted and reported
The system SHALL keep a count of messages dropped by saturation, log an error for the first drop and then once every 1000 drops (including the current queue size and the total dropped), and expose the count as a metric when a meter registry is enabled.

#### Scenario: Rate-limited logging
- **WHEN** 2001 messages are dropped consecutively
- **THEN** error logs are emitted for the 1st, 1000th and 2000th drop only, and the counter reads 2001

#### Scenario: Metric exposure
- **WHEN** metrics are enabled with a meter registry and messages are dropped
- **THEN** the registry reports a dropped-message counter equal to the number of dropped messages
