# AGENTS.md

Guide for agents working in this repository. It only contains facts verified in the code/POMs; anything uncertain is listed explicitly at the end.

## What this project is

Internal fork (versioned `7.0.0-SUMMA-1.3.x`, Summa Networks) of **RestComm jSS7**: a Java SS7/SIGTRAN stack (M3UA, SCCP, TCAP, MAP, CAP, INAP, ISUP, MTP) that lets Java applications talk to legacy signalling equipment. Other products (SMSC, USSD GW, GMLC, HSS, ...) use it as a library. License: AGPL v3 (see `README.md`).

- `groupId`: `org.mobicents.protocols.ss7`; root artifact `ss7-parent` (`pom.xml`), which inherits from `org.mobicents:restcomm-parent:2.27.32`.
- Main branch of the repo: `master`. Maintenance work happens on `7.0.0-SUMMA-1.3.x`.
- Releases are produced by `maven-release-plugin` (commits `[maven-release-plugin] ...`); never edit versions by hand.

## Module map (active modules in the root `pom.xml`)

Build order: `scheduler, congestion, statistics, management, mtp, m3ua, hardware, isup, sccp, tcap, tcap-ansi, map, inap, cap, oam, service, sgw, topic`.

| Module | Content |
|---|---|
| `mtp/` (`mtp-api`, `mtp-impl`) | MTP2/MTP3. `Mtp3UserPartBaseImpl` delivers incoming MTP3 messages to local users through executors. |
| `m3ua/` (`api`, `impl`, `cli`) | M3UA (SIGTRAN) over SCTP: AS/ASP, PC-to-AS routes. |
| `sccp/` (`sccp-api`, `sccp-impl`, `sccp-cli`) | SCCP routing and GTT. Core: `SccpRoutingControl`, `router/`, `SccpResourceImpl`. |
| `tcap/`, `tcap-ansi/` | TCAP (ITU and ANSI). |
| `map/` (`map-api`, `map-impl`, `load`) | MAP. See `map/MapServiceImplementation.txt` and `map/MAPMessagesImplemented.ods`. |
| `cap/`, `inap/`, `isup/` | CAMEL, INAP, ISUP. |
| `scheduler/`, `congestion/`, `statistics/`, `management/` | Cross-cutting utilities (scheduler, congestion control, statistics, management shell). |
| `hardware/` | Hardware support (Dialogic/DAHDI). |
| `oam/`, `service/`, `sgw/`, `topic/` | OAM/UI, deployment service, signalling gateway (`gateway`, `boot`), topic module. |
| `docs/` | jDocBook/asciidoc documentation (user guide, installation guide, release notes). Only built with the `docs` profile. |
| `tools/` | **Disabled** in the reactor (commented out in `pom.xml`: depends on unavailable sun libraries). |
| `release/`, `releasing/` | Ant packaging/release scripts. Do not touch unless the task is about releasing. |

Per-protocol convention: `*-api` (interfaces) / `*-impl` (implementation) / `*-cli` (management-shell commands). Java packages are `org.mobicents.protocols.ss7.<module>...`.

## Build and tests

- Maven build. The root POM sets `compile.source` to `1.7` (some modules use 1.8, e.g. `scheduler`). The code is old-style: **do not introduce syntax/APIs newer than what the module already uses** without checking it compiles with the POM's configuration.
- Build everything: `mvn -DskipTests clean install` from the root. One module plus what it needs: `mvn -pl sccp/sccp-impl -am test`.
- Tests use **TestNG** (`org.testng.annotations.Test`, ~780 test classes); do not use JUnit. Single test: `mvn -pl <module> test -Dtest=SomeTest`.
- Own external dependencies (`asn`, `sctp` as `2.0.16-SUMMA-*`, `stream`, `commons`) are resolved via Maven; `~/.m2/settings.xml` already has repositories configured. Do not print or edit that file.
- Profiles in the root `pom.xml`: `maven-release`, `release`, `docs`, `summa-release`. Read them before activating any.
- Checkstyle (`telscale.checkstyle`) is configured; follow the style of the file you edit (existing indentation, license header).

## Runtime configuration

The stacks persist their configuration as XML (e.g. `SccpStack_sccprouter*.xml`, `SccpStack_sccpresource*.xml`, `M3uaStack_m3ua*.xml`) and are managed through the CLI shell. Reference/real configurations live in `doc/xml_example/` and `doc/xml_working/`.

Design notes to read before touching SCCP routing:
- `doc/sccp-relay-routing.md` - PC-to-PC relay by configuration; relies on RI = "route on GT" and on the `routeMssgFromMtp()` -> `translationFunction()` flow in `SccpRoutingControl`.
- `doc/pc-route-without-rules.md` - `ruleType="Originated"` to answer many PCs without one rule per PC.

## Working efficiently

- The repo is large: start from the affected module and use `-pl <module> -am` instead of a full build.
- Ignore `target/` and `.idea/` (generated, already in `.gitignore`).
- For structural questions (who calls what) the `codebase-memory` graph can be used; use grep for literals.
- Only commit when the user asks.

## Not verified (check before assuming)

- Actual target Java version per module (root POM says 1.7, but Micrometer is used and some modules are at 1.8).
- Which Maven profile CI uses to build and publish.
- Deployment status of `service/`, `topic/` and `oam/new-ui`.
