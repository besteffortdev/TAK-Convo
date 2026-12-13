# TAK Convo documentation

How TAK Convo embeds the Conversations XMPP client in ATAK, why each piece is the way it is,
and how to build, test and maintain it. Pseudocode in these documents follows the real code
closely; the class named at the top of each section is the reference.

| # | Document | Read it for |
|---|---|---|
| 01 | [Architecture](01-architecture.md) | the constraint behind the design, components, lifecycle, where data lives |
| 02 | [Embedded engine](02-embedded-engine.md) | running `XmppConnectionService` as a plain object in ATAK's process: `EmbeddedContext`, service routing, start/stop, the fresh resource |
| 03 | [Provisioning and trust](03-provisioning-and-trust.md) | settings and `.pref` keys, an MDM's managed configuration (app config), TAK credentials, `provision()`, the trust sources, the account pane, tool preferences |
| 04 | [Chat pane: activity host](04-chat-pane-activity-host.md) | Conversations' own activities in an ATAK drop-down: creation, back stack, lifecycle, back, context menus, permissions, files |
| 05 | [The Conversations fork](05-conversations-fork.md) | the base (besteffortdev/conversation, a Conversations 2.20.4 fork) and **every change to it**, what the plugin relies on, how to move to a newer base |
| 06 | [ATAK runtime and class loading](06-atak-runtime-and-classloading.md) | parent-first loading, desugared default methods, `AtakLinkCheck`, SDK versions, plugin loading |
| 07 | [Development and testing](07-development-and-testing.md) | setup, build, deploy, debug broadcasts, logs, the device test checklist, gotchas |
| 08 | [ATAK contacts and notifications](08-contacts-and-notifications.md) | the XMPP connector handler, unread counts and presence in ATAK's contacts, the toolbar badge, notifications posted as ATAK's: taps, actions, icons |
| 09 | [Code guidelines](09-code-guidelines.md) | error handling, logging without user data, Android dos and don'ts, style, comments, with sources |
| 10 | [ATAK map integration](10-atak-map-integration.md) | locations on ATAK's map, positions in messages, quick messages, Show on map, TAK Convo in ATAK's Send dialog, imports into ATAK |
| 11 | [Findings](11-findings.md) | what we learned embedding a full Android app in ATAK: the platform, running activities in another app's window, server and provisioning, notifications and contacts, maintenance, security |
| 12 | [Radio mesh operators](12-mesh-contacts.md) | chatting with operators on an ATAK radio mesh through the SAMessage Openfire plugin: its contact feed, chat addresses that survive callsign changes, the mesh connector, and the contract with the server |

`user_manual/` holds the end-user manual (Typst) from the ATAK plugin template; it is not
written yet.

Tools referenced throughout:

| Tool | Purpose |
|---|---|
| `tools/AtakLinkCheck.java` | find `AbstractMethodError` / `NoSuch...Error` between the plugin and ATAK before running |
| `tools/atak-link-ignore.txt` | accepted link-check findings, with reasons |
| `tools/fork-diff.sh` | the fork's exact diff against upstream Conversations |
| `tools/deploy.ps1` | build, link-check, install on a device, restart ATAK with the plugin loaded |
| `tools/tpp-package.sh` | the source zips for TAK.gov's Third Party Pipeline, one per ATAK version |
