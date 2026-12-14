# tcap-dialog-idle-timeout Specification

## Purpose

Defines when a structured TCAP dialog is reported as timed out for lack of activity, and the opt-in sweeper mode that detects idle dialogs without arming a timer per message.

## Requirements

### Requirement: Idle dialogs are reported after the dialog idle timeout
The system SHALL report a structured dialog as timed out when no TCAP activity has happened on it for the configured dialog idle timeout, and SHALL NOT report it earlier. Each TCAP message on the dialog restarts the period. This applies in every mode.

#### Scenario: Quiet dialog
- **WHEN** a dialog has no activity after its creation
- **THEN** the timeout is reported no earlier than the dialog idle timeout after its creation

#### Scenario: Dialog with continuous activity
- **WHEN** messages arrive on a dialog more often than the dialog idle timeout
- **THEN** no timeout is reported for it

#### Scenario: Activity then silence
- **WHEN** activity on a dialog stops
- **THEN** the timeout is reported no earlier than the dialog idle timeout after the last activity, not after the first

### Requirement: Sweeper mode is opt-in
The system SHALL use the sweeper mode only when the system property `tcap.idle.sweeper` is `true` when the TCAP provider starts. When the property is unset or any other value, the system SHALL behave exactly as before this change. The mode SHALL NOT change while the provider is running.

#### Scenario: Property not set
- **WHEN** the provider starts without `tcap.idle.sweeper`
- **THEN** idle timeouts are handled as before this change and no sweeper thread is started

#### Scenario: Property enabled
- **WHEN** the provider starts with `tcap.idle.sweeper=true`
- **THEN** idle timeouts are detected by the sweeper

### Requirement: Sweeper timeout lateness is bounded by the tick
In sweeper mode a timeout SHALL be reported no earlier than the dialog idle timeout after the last activity and no later than that timeout plus the sweeper tick plus the time to hand the dialog over for notification. The tick SHALL be read from `tcap.idle.sweeper.tick.ms` when the provider starts, in milliseconds, with a default of 1000.

#### Scenario: Default tick
- **WHEN** sweeper mode is on, the tick is not set and a dialog becomes idle
- **THEN** its timeout is reported between the idle timeout and the idle timeout plus about 1000 ms after the last activity

#### Scenario: Custom tick
- **WHEN** `tcap.idle.sweeper.tick.ms` is `200`
- **THEN** the sweeper scans every 200 ms and the lateness bound is about 200 ms

### Requirement: Invalid sweeper configuration does not prevent startup
The system SHALL use the default tick of 1000 ms and log a warning naming the value when `tcap.idle.sweeper.tick.ms` is not a positive integer. Starting the provider MUST NOT fail because of the sweeper properties.

#### Scenario: Non-positive or non-numeric tick
- **WHEN** `tcap.idle.sweeper.tick.ms` is `0`, `-5` or `abc`
- **THEN** the provider starts, the tick is 1000 ms and a warning naming the value is logged

### Requirement: Sweeper mode adds no timer work per message
In sweeper mode, processing a TCAP message on a dialog SHALL NOT schedule or cancel a task on the shared timer executor for the idle timeout, so the number of pending timer tasks does not grow with the message rate.

#### Scenario: Sustained message rate
- **WHEN** many messages are processed on live dialogs for longer than the dialog idle timeout
- **THEN** the shared timer executor holds no pending idle-timeout tasks for those dialogs

### Requirement: Timeout handling keeps its keep-alive behavior
When a dialog is reported as timed out, in every mode, the system SHALL keep the dialog and report a new timeout after another idle period if the listener acted on the dialog during the notification, and SHALL release the dialog otherwise.

#### Scenario: Listener acts on the timeout
- **WHEN** the listener sends a message on the dialog while handling the timeout notification
- **THEN** the dialog stays alive and is reported again only after another idle period without activity

#### Scenario: Listener does nothing
- **WHEN** the listener takes no action on the timeout notification
- **THEN** the dialog is released

### Requirement: Sweeper failures are contained
In sweeper mode, an exception while examining or notifying one dialog MUST NOT stop the sweeper or prevent other idle dialogs from being reported. The sweeper SHALL stop when the provider stops.

#### Scenario: Listener throws
- **WHEN** a listener throws while handling the timeout of one dialog
- **THEN** other idle dialogs are still reported and later scans still run

#### Scenario: Provider stop
- **WHEN** the provider is stopped
- **THEN** no sweeper thread keeps running, and a restart creates a new sweeper

#### Scenario: Listener releases or ends the dialog during the timeout
- **WHEN** a listener releases the dialog, or sends a TC-END on it, while handling the timeout
- **THEN** no second timeout is reported for that dialog and no exception escapes
