# tcap-timer-executors Specification

## Purpose

Defines the opt-in sharded timer queues used for the TCAP dialog idle timers and invoke timers, so that cancelling timers does not accumulate pending tasks nor serialize every dialog on one queue.

## Requirements

### Requirement: Sharded timer queues are opt-in
The system SHALL run the provider's timers on N independent single-thread timer queues only when the system property `tcap.timer.shards` is an integer N >= 1 when the TCAP provider starts. When the property is unset, `0` or invalid, the system SHALL behave exactly as before this change. The setting SHALL NOT change while the provider is running.

#### Scenario: Property not set
- **WHEN** the provider starts without `tcap.timer.shards`
- **THEN** timers run on the shared pool as before and no shard threads are created

#### Scenario: Property set to 16
- **WHEN** the provider starts with `tcap.timer.shards=16`
- **THEN** dialog idle timers and invoke timers run on 16 independent single-thread queues

### Requirement: Invalid shard count does not prevent startup
The system SHALL ignore a `tcap.timer.shards` value that is not a non-negative integer (`0` means off, like unset), behave as if it were unset, and log a warning naming the value. Starting the provider MUST NOT fail because of this property.

#### Scenario: Negative or non-numeric value
- **WHEN** `tcap.timer.shards` is `-3` or `abc`
- **THEN** the provider starts with the shared pool and a warning naming the value is logged

### Requirement: Cancelled timers do not accumulate
With sharded timer queues, a cancelled timer SHALL leave its queue at once, so the number of pending timer tasks does not exceed the number of live timers regardless of how many times timers were restarted.

#### Scenario: Many restarts on live dialogs
- **WHEN** every one of D live dialogs has had its idle timer restarted many times
- **THEN** the shard queues hold at most D pending idle-timer tasks in total

### Requirement: Timers keep their timeout semantics on shards
Idle timers and invoke timers on the sharded queues SHALL fire after the configured dialog idle timeout and invoke timeout, with the same behavior as on the shared pool.

#### Scenario: Invoke timeout
- **WHEN** an invoke gets no response and `tcap.timer.shards` is set
- **THEN** the invoke timeout is reported after the configured invoke timeout

#### Scenario: Dialog idle timeout
- **WHEN** a dialog is idle and `tcap.timer.shards` is set
- **THEN** the dialog timeout is reported no earlier than the dialog idle timeout after its last activity

### Requirement: Shards stop with the provider
When the provider stops, the system SHALL stop every timer queue it created, discarding pending delayed tasks, so that no shard thread keeps running and none keeps the JVM alive. Starting the provider again SHALL create new queues.

#### Scenario: Provider stop with pending timers
- **WHEN** the provider with `tcap.timer.shards=16` is stopped while 60 s idle timers are pending
- **THEN** none of the 16 shard threads is running shortly after the stop

#### Scenario: Restart
- **WHEN** the provider is started again after a stop
- **THEN** new shard queues are created and timers work on them

### Requirement: Dialogs use the shards however they are created
In shard mode every structured dialog SHALL arm its timers on the shards, including dialogs created outside the provider (for example by a dialog replicator), spread over all the shards.

#### Scenario: Externally created dialog
- **WHEN** a dialog is constructed outside the provider with the provider's default executor and `tcap.timer.shards=16`
- **THEN** its idle timer runs on one of the 16 shards, not always on the same one

### Requirement: Shards and sweeper are independent
`tcap.timer.shards` and `tcap.idle.sweeper` SHALL be usable in any combination. With both on, the invoke timers and the timeout notifications run on the shards and no idle timer is armed per message.

#### Scenario: Both enabled
- **WHEN** the provider starts with `tcap.timer.shards=16` and `tcap.idle.sweeper=true`
- **THEN** dialogs are timed out by the sweeper and invoke timers use the 16 shards
