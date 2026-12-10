/*
 * Copyright 2026 Ritense BV, the Netherlands.
 *
 * Licensed under EUPL, Version 1.2 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://joinup.ec.europa.eu/collection/eupl/eupl-text-eupl-12
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import {PluginSpecification} from "@valtimo/plugin";
import {EventMessageBridgeConfigurationComponent} from "./components/event-message-bridge-configuration/event-message-bridge-configuration.component";
import {ReceiveEmbEventConfigurationComponent} from "./components/receive-emb-event-configuration/receive-emb-event-configuration.component";
import {EVENT_MESSAGE_BRIDGE_PLUGIN_LOGO_BASE64} from "./assets";

const eventMessageBridgePluginSpecification: PluginSpecification = {
  pluginId: "event-message-bridge",
  pluginConfigurationComponent: EventMessageBridgeConfigurationComponent,
  pluginLogoBase64: EVENT_MESSAGE_BRIDGE_PLUGIN_LOGO_BASE64,
  functionConfigurationComponents: {
    "receive-emb-event": ReceiveEmbEventConfigurationComponent,
  },
  pluginTranslations: {
    nl: {
      title: "Event Message Bridge",
      description: "Start of vervolgt een zaak wanneer de Event Message Bridge een event ontvangt.",
      configurationTitle: "Configuratienaam",
      configurationTitleTooltip:
        "De naam van de huidige plugin-configuratie. Onder deze naam kan de configuratie in de rest van de applicatie teruggevonden worden.",
      embAppUrl: "EMB-applicatie URL",
      embAppUrlTooltip: "De URL van de Event Message Bridge-applicatie.",
      embApiSecret: "EMB API-secret",
      embApiSecretTooltip:
        "Het secret waarmee GZAC de bronnen en event items van de Event Message Bridge ophaalt (EMB_API_SECRET van de EMB-applicatie). Laat leeg bij wijzigen om het opgeslagen secret te behouden.",
      skipDuplicateCheck: "Dubbele-eventcontrole overslaan (alleen voor testen)",
      skipDuplicateCheckTooltip:
        "Verwerkt een event opnieuw, ook als het id al eerder is verwerkt, zodat mockdata opnieuw afgespeeld kan worden. Nooit aanzetten in productie: een opnieuw afgeleverd event start dan een tweede zaak.",
      "receive-emb-event": "EMB-event ontvangen",
      receiveEmbEventDescription:
        "Start een zaak van dit proces bij een message start event, of vervolgt bij een receive task of intermediate catch event de wachtende zaak, wanneer de Event Message Bridge een event voor het gekozen event item ontvangt.",
      originId: "Bron",
      originIdTooltip: "De bron (event origin) in de Event Message Bridge waaruit het event item komt.",
      eventItemId: "Event item",
      eventItemIdTooltip: "Het event item van de gekozen bron waarvoor een zaak van dit proces gestart of vervolgd wordt.",
      correlationKey: "Correlatiesleutel",
      correlationKeyTooltip:
        "Verplicht bij een receive task of intermediate catch event: JSON Pointer naar de waarde in het event, bijvoorbeeld /CasusId. Leeg laten bij een message start event.",
      correlationVariable: "Correlatievariabele",
      correlationVariableTooltip:
        "Verplicht bij een receive task of intermediate catch event: de procesvariabele (tekst) van de wachtende zaak die dezelfde waarde moet hebben, bijvoorbeeld casusId. Alleen die zaak wordt vervolgd.",
    },
    en: {
      title: "Event Message Bridge",
      description: "Starts or continues a case when the Event Message Bridge receives an event.",
      configurationTitle: "Configuration name",
      configurationTitleTooltip:
        "The name of the current plugin configuration. Under this name, the configuration can be found in the rest of the application.",
      embAppUrl: "EMB application URL",
      embAppUrlTooltip: "The URL of the Event Message Bridge application.",
      embApiSecret: "EMB API secret",
      embApiSecretTooltip:
        "The secret GZAC uses to fetch the origins and event items from the Event Message Bridge (EMB_API_SECRET of the EMB application). Leave empty when editing to keep the stored secret.",
      skipDuplicateCheck: "Skip duplicate check (testing only)",
      skipDuplicateCheckTooltip:
        "Handles an event again even when its id was processed before, so mock data can be replayed. Never turn this on in production: a redelivered event then starts a second case.",
      "receive-emb-event": "Receive EMB event",
      receiveEmbEventDescription:
        "Starts a case of this process at a message start event, or continues the waiting case at a receive task or intermediate catch event, when the Event Message Bridge receives an event for the chosen event item.",
      originId: "Origin",
      originIdTooltip: "The event origin in the Event Message Bridge the event item belongs to.",
      eventItemId: "Event item",
      eventItemIdTooltip: "The event item of the chosen origin for which a case of this process is started or continued.",
      correlationKey: "Correlation key",
      correlationKeyTooltip:
        "Required on a receive task or intermediate catch event: JSON Pointer to the value in the event, for example /CasusId. Leave empty on a message start event.",
      correlationVariable: "Correlation variable",
      correlationVariableTooltip:
        "Required on a receive task or intermediate catch event: the process variable (text) of the waiting case that must hold the same value, for example casusId. Only that case is continued.",
    },
  },
};

export {eventMessageBridgePluginSpecification};
