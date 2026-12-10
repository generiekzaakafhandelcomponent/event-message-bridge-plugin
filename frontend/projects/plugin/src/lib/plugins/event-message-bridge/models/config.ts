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

import {PluginConfigurationData} from "@valtimo/plugin";

interface EventMessageBridgePluginConfig extends PluginConfigurationData {
  embAppUrl: string;
  /** Write-only: GZAC never returns it, so it is empty when editing; empty keeps the stored secret. */
  embApiSecret?: string;
  /** For testing with mock data only. */
  skipDuplicateCheck?: boolean;
}

interface ReceiveEmbEventConfig {
  originId: string;
  eventItemId: string;
  /** Receive task and catch event only: JSON Pointer into the event's data, e.g. /CasusId. */
  correlationKey?: string;
  /** Receive task and catch event only: the process variable of the waiting case that must hold that value. */
  correlationVariable?: string;
}

export {EventMessageBridgePluginConfig, ReceiveEmbEventConfig};
