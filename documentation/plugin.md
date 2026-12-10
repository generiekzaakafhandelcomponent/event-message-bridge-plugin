# Plugin Documentation

## Overview

Starts a case when the Event Message Bridge (EMB) receives an event. EMB listens to
event sources (Azure Event Hub, Kafka, RabbitMQ) through a Camel route per *event item*. A process link on a BPMN
message start event subscribes that process to one event item: every event EMB reports for it starts a case of the
case definition the process belongs to. A process link on a receive task or intermediate message catch event continues
the waiting case whose correlation variable matches the event (see [Actions](#actions)).

Matching uses only the event item id on the process link, never the BPMN message name.

## Dependencies

### Backend

```kotlin
dependencies {
    implementation("com.ritense.valtimoplugins:event-message-bridge:1.0.0")
}
```

### Frontend

```json
{
  "dependencies": {
    "@valtimo-plugins/event-message-bridge": "1.0.0"
  }
}
```

In your `app.module.ts`:

```typescript
import {
    EventMessageBridgePluginModule, eventMessageBridgePluginSpecification,
} from '@valtimo-plugins/event-message-bridge';

@NgModule({
    imports: [
        EventMessageBridgePluginModule,
    ],
    providers: [
        {
            provide: PLUGINS_TOKEN,
            useValue: [
                eventMessageBridgePluginSpecification,
            ]
        }
    ]
})
```

## Configuration

| Property         | Required | Description                                                                                                  |
|------------------|----------|--------------------------------------------------------------------------------------------------------------|
| `embAppUrl`      | Yes      | The URL of the EMB application, e.g. `https://emb.example.com`. GZAC's backend calls it server to server.      |
| `embApiSecret`   | Yes      | EMB's API secret: the value of `EMB_API_SECRET` in EMB. Stored encrypted and never sent to the browser; leave it empty when editing a configuration to keep the stored secret. |

## Actions

### Receive EMB event (`receive-emb-event`)

Link it to a **message start event** of a case process to start a case, or to a **receive task** or **intermediate
message catch event** to continue the case waiting there.

| Property              | Required                          | Description                                                                 |
|-----------------------|-----------------------------------|-----------------------------------------------------------------------------|
| `originId`            | Yes                               | The event origin in EMB; only used to fill the event item select            |
| `eventItemId`         | Yes                               | The event item in EMB whose events this link receives; matching uses only this id |
| `correlationKey`      | On a receive task or catch event  | JSON Pointer to the value in the event's data, e.g. `/CasusId`              |
| `correlationVariable` | On a receive task or catch event  | The process variable of the waiting case that must hold that value, e.g. `casusId` |

The origin and event item are chosen from select lists filled from EMB through the plugin configuration (see
[Origins and event items](#origins-and-event-items)). The link editor can't tell which BPMN element it is on, so it
only checks that the two correlation fields are filled in together; a receive task or catch event link without them
continues nothing and logs a warning. There is no "continue every waiting case" mode.

The action never runs as a process step: the process link is the subscription.

## Requirements

- GZAC with external plugin support: EMB is added to GZAC as an external plugin app by URL, and authenticates with
  the service token GZAC pushes to it.
- The process must belong to a case definition: the plugin only starts cases, not system processes.
- GZAC's backend can reach EMB at the configuration's `embAppUrl`.
- EMB runs on the same domain as Valtimo (e.g. `emb.example.com` next to `gzac.example.com`): EMB's UI is shown in an
  iframe in Valtimo, and browsers that block third-party cookies drop its login session cookie on any other domain.

## Setting up the Event Message Bridge

1. Add EMB to GZAC as an external plugin app and create a configuration for it. EMB's manifest asks for the endpoint
   grant `POST /api/v1/plugin/event-message-bridge/event`; accept it. On an existing configuration, accept the
   updated grants on its edit screen.
2. Set `EMB_API_SECRET` in EMB, and create a configuration of this plugin with EMB's URL and the same value as
   **EMB API secret**.
3. In EMB, create an event origin and an event item. In the process link on the message start event, choose the
   plugin configuration, then the origin and the event item.
4. End the event item's Camel route with EMB's built-in step, and give each event an id that stays the same when
   the source delivers it again, so the plugin can recognise a duplicate. For an Azure Event Hub:

   ```yaml
         steps:
           - setHeader:
               name: embEventId
               simple: "${header.CamelAzureEventHubsPartitionId}-${header.CamelAzureEventHubsSequenceNumber}"
           - to: "direct:emb:start-case"
   ```

   EMB reports the event to this plugin and stores one mapped event per started case, with the case's business key.

## Origins and event items

The process link editor fills its selects through GZAC, not from EMB directly, so EMB's API secret stays in GZAC:

```
GET /api/v1/plugin/event-message-bridge/configuration/{configurationId}/event-origins
GET /api/v1/plugin/event-message-bridge/configuration/{configurationId}/event-origins/{originId}/event-items
```

Both require the `ROLE_ADMIN` authority. GZAC's backend calls EMB's `GET /api/v1/event-origins` and
`GET /api/v1/event-origins/{originId}/event-items` at the configuration's `embAppUrl`, with the configuration's
`embApiSecret` in the `X-EMB-API-Key` header, and returns EMB's answer. A configuration id of another plugin gives
`404`.

## Receiving events

EMB reports each event with:

```
POST /api/v1/plugin/event-message-bridge/event
{ "eventId": "…", "eventItemId": "…", "data": { … } }
```

The endpoint requires the `ROLE_ADMIN` authority. EMB calls it with the service token GZAC pushes to it as an
external plugin app; GZAC gives that token `ROLE_ADMIN`, limited to the endpoints EMB's manifest grants. Any
administrator can call the endpoint too, which is useful for testing (see [Example Application](example-application.md)).

For every `receive-emb-event` link on a message start event whose `eventItemId` is the event's, the plugin:

1. Checks the start event belongs to the process itself (not an event subprocess) and the process definition is not
   suspended.
2. Finds the case definition linked to the process, and skips the link unless that is the active version and it may
   initialise a document.
3. Creates an empty case document.
4. Starts the process by correlating the start event's message to that process definition, with the document id as
   business key. Correlating, rather than starting by key, makes the process start at this start event even when it also
   has a plain one.
5. Associates the process instance with the document, unless Valtimo's start listener already did.

A link that cannot be started is skipped with a log line; the other links still start their cases.

For every link on a receive task or intermediate catch event whose `eventItemId` is the event's, the plugin reads the
value at `correlationKey` in the event's data and continues only the active case process instances of that process
definition whose `correlationVariable` equals it, and that wait at the linked element:

- a receive task is signalled;
- a catch event, also one behind an event-based gateway, receives its message.

The process must have stored the correlation variable as **text** before it waits, for example from `eventData` in its
start event or a script task. What waits is collected for all links before any link acts, so one event never continues
the same case twice. An event that arrives before the case waits continues nothing; EMB shows it as `NO_CASE`, and
**Resend** in EMB delivers it again once the case waits.

The response lists the started and continued cases; `businessKey` is the case document id:

```json
{
  "duplicate": false,
  "startedCases": [
    { "processLinkId": "…", "processInstanceId": "…", "businessKey": "…" }
  ],
  "continuedCases": []
}
```

### Process variables

| Variable         | Description                         |
|------------------|-------------------------------------|
| `embEventId`     | The event's id                      |
| `embEventItemId` | The EMB event item                  |
| `embEventData`   | The event payload, when EMB sent one |

## Database

The plugin creates an `emb_processed_event` table. An event id is recorded before its cases are started, so a
delivery of the same event again starts nothing and returns `"duplicate": true`. When starting a case fails with an
error, the record rolls back with it, and EMB can send the event again. When no case was started or continued, because every
matching link was skipped or no case waited, the record is removed too: EMB can then resend the event once the links are
fixed or the case waits. A record without started cases never counts as a duplicate. The `continued_cases` column
holds the continued cases.

| Column         | Description                     |
|----------------|---------------------------------|
| `event_id`     | Primary key. The EMB event id.  |
| `processed_at` | When the event was handled.     |
