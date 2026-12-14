# Spec Delta

## Purpose
Defines how outgoing M3UA messages are encoded into a transmit buffer that is reused by each sending thread, so that sending a message does not allocate native memory and does not corrupt other messages.

## ADDED Requirements

### Requirement: Transmit buffer reused per sending thread
The system SHALL use a single transmit buffer per sending thread and reuse it for every M3UA message that thread sends, instead of allocating a new native buffer per message.

#### Scenario: Repeated sends from one thread
- **WHEN** one thread sends many M3UA messages in sequence
- **THEN** the same transmit buffer instance is used for all of them and no additional direct buffers are allocated per message

#### Scenario: Concurrent senders
- **WHEN** several threads send M3UA messages at the same time
- **THEN** each thread uses its own buffer and no thread observes bytes written by another

### Requirement: Messages are encoded independently
The system SHALL clear the transmit buffer before encoding each message, so the bytes sent for a message depend only on that message.

#### Scenario: Large message followed by a small one
- **WHEN** a thread sends a message that fills most of the buffer and then a smaller message
- **THEN** the second frame contains exactly the encoding of the second message, with no residual bytes from the first

### Requirement: No reference to the buffer outlives a send
The system MUST complete the encoding and copy the bytes before a send returns, and MUST NOT hand the transmit buffer, or a view of it, to the SCTP layer or retain it afterwards.

#### Scenario: Asynchronous SCTP delivery
- **WHEN** the SCTP layer processes a payload after `send` has returned and the same thread has already sent another message
- **THEN** the payload of the first message is unchanged
