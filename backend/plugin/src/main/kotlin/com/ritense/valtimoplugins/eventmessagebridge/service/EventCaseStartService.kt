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

package com.ritense.valtimoplugins.eventmessagebridge.service

import com.ritense.authorization.AuthorizationContext
import com.ritense.case.service.CaseDefinitionService
import com.ritense.document.domain.impl.request.NewDocumentRequest
import com.ritense.document.service.DocumentService
import com.ritense.plugin.domain.PluginProcessLink
import com.ritense.plugin.service.PluginService
import com.ritense.processdocument.domain.ProcessDefinitionId
import com.ritense.processdocument.domain.impl.OperatonProcessInstanceId
import com.ritense.processdocument.service.ProcessDefinitionCaseDefinitionService
import com.ritense.processdocument.service.ProcessDocumentAssociationService
import com.ritense.processlink.domain.ActivityTypeWithEventName
import com.ritense.processlink.repository.ValtimoPluginProcessLinkRepository
import com.ritense.valtimo.contract.json.LegacyJsonNodes
import com.ritense.valtimoplugins.eventmessagebridge.domain.ProcessedEvent
import com.ritense.valtimoplugins.eventmessagebridge.domain.ReceiveEventProperties
import com.ritense.valtimoplugins.eventmessagebridge.plugin.EventMessageBridgePlugin
import com.ritense.valtimoplugins.eventmessagebridge.plugin.EventMessageBridgePlugin.Companion.RECEIVE_EVENT_ACTION_KEY
import com.ritense.valtimoplugins.eventmessagebridge.repository.ProcessedEventRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.operaton.bpm.engine.RepositoryService
import org.operaton.bpm.engine.RuntimeService
import org.operaton.bpm.engine.runtime.ActivityInstance
import org.operaton.bpm.model.bpmn.instance.CatchEvent
import org.operaton.bpm.model.bpmn.instance.MessageEventDefinition
import org.operaton.bpm.model.bpmn.instance.Process
import org.operaton.bpm.model.xml.instance.ModelElementInstance
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.module.kotlin.readValue
import java.util.UUID

/** An event EMB received for one of its event items. */
data class EmbEvent(
    /** Unique per event; a second call with the same id starts nothing. */
    val eventId: String,
    val eventItemId: String,
    val data: JsonNode? = null,
)

/** A case started, or continued, for an event. [businessKey] is the id of the case document. */
data class StartedCase(
    val processLinkId: UUID,
    /** The process definition's name, or its key when it has no name. */
    val processDefinitionName: String,
    val processInstanceId: String,
    val businessKey: String,
)

data class EventResult(
    /** True when the event was handled before; nothing was done this time and the cases are those of the first time. */
    val duplicate: Boolean,
    val startedCases: List<StartedCase>,
    val continuedCases: List<StartedCase> = emptyList(),
)

/** A case waiting for the event: [id] is the receive task's activity instance or the catch event's message subscription. */
private data class Wait(
    val processInstanceId: String,
    val businessKey: String,
    val id: String,
)

/**
 * Handles every receive-emb-event process link whose eventItemId is the event's. Matching uses only
 * that property, never the BPMN message name. A link on a message start event starts a case; a link
 * on a receive task or intermediate catch event continues only the cases waiting there whose
 * correlation variable holds the event's correlation value, never every waiting case.
 * Ported from the cloud-event-plugin's CloudEventProcessLinkListener.
 */
open class EventCaseStartService(
    private val pluginProcessLinkRepository: ValtimoPluginProcessLinkRepository,
    private val runtimeService: RuntimeService,
    private val repositoryService: RepositoryService,
    private val processDefinitionCaseDefinitionService: ProcessDefinitionCaseDefinitionService,
    private val documentService: DocumentService,
    private val processDocumentAssociationService: ProcessDocumentAssociationService,
    private val caseDefinitionService: CaseDefinitionService,
    private val objectMapper: ObjectMapper,
    private val processedEventRepository: ProcessedEventRepository,
    private val pluginService: PluginService,
) {
    // One transaction: when a case cannot be started, the processed-event row rolls back with it, so EMB can retry.
    @Transactional
    open fun handle(event: EmbEvent): EventResult {
        val processLinks =
            pluginProcessLinkRepository
                .findByPluginActionDefinitionKey(RECEIVE_EVENT_ACTION_KEY)
                .filter { it.activityType in SUPPORTED_ACTIVITY_TYPES }
                .filter { propertiesOf(it)?.eventItemId?.trim() == event.eventItemId }
        if (processLinks.isEmpty()) {
            logger.debug {
                "EMB event '${event.eventId}' for event item '${event.eventItemId}' matched no process link"
            }
            return EventResult(duplicate = false, startedCases = emptyList())
        }

        if (processLinks.any { skipsDuplicateCheck(it) }) {
            logger.warn { "Duplicate check skipped for EMB event '${event.eventId}': a plugin configuration has skipDuplicateCheck on" }
            return handleLinks(processLinks, event, null)
        }

        val processed = processedEventRepository.findById(event.eventId).orElse(null)
        if (processed?.startedCases != null) {
            logger.debug { "Skipping duplicate EMB event '${event.eventId}'" }
            return EventResult(
                duplicate = true,
                startedCases = objectMapper.readValue(processed.startedCases!!),
                continuedCases = processed.continuedCases?.let { objectMapper.readValue(it) } ?: emptyList(),
            )
        }

        // A row without started cases is left from a delivery that started nothing: not a duplicate, handle it again.
        if (processed != null) processedEventRepository.deleteByEventId(event.eventId)
        // Inserted and flushed now, so a concurrent delivery of the same event fails on this row
        // before it acts on anything, rather than after.
        val processedEvent = ProcessedEvent(eventId = event.eventId)
        processedEventRepository.saveAndFlush(processedEvent)
        return handleLinks(processLinks, event, processedEvent)
    }

    /** Without [processedEvent] nothing is recorded, so the event can be handled again. */
    private fun handleLinks(
        processLinks: List<PluginProcessLink>,
        event: EmbEvent,
        processedEvent: ProcessedEvent?,
    ): EventResult {
        val variables = buildProcessVariables(event)
        // What waits at each link is collected before any link acts: a case this event moves onto
        // another linked activity, or a case it starts, must not receive the same event again.
        val linksWithWaits =
            processLinks.map {
                it to if (it.activityType == ActivityTypeWithEventName.MESSAGE_START_EVENT_START) null else findWaits(it, event)
            }
        val startedCases = mutableListOf<StartedCase>()
        val continuedCases = mutableListOf<StartedCase>()
        linksWithWaits.forEach { (processLink, waits) ->
            if (waits == null) {
                startCase(processLink, variables)?.let(startedCases::add)
            } else {
                waits.mapNotNullTo(continuedCases) { continueWait(processLink, it, variables) }
            }
        }
        if (startedCases.isEmpty() && continuedCases.isEmpty()) {
            // Nothing to guard against handling twice: forget the event, so EMB can resend it once a link is
            // fixed or the case waits for it.
            if (processedEvent != null) processedEventRepository.deleteByEventId(event.eventId)
            return EventResult(duplicate = false, startedCases = emptyList())
        }
        // processedEvent is managed since its insert: these changes are written on commit.
        processedEvent?.startedCases = objectMapper.writeValueAsString(startedCases)
        processedEvent?.continuedCases = objectMapper.writeValueAsString(continuedCases)
        return EventResult(duplicate = false, startedCases = startedCases, continuedCases = continuedCases)
    }

    private fun skipsDuplicateCheck(processLink: PluginProcessLink): Boolean =
        processLink.pluginConfigurationId
            ?.let { pluginService.createInstance(it) as? EventMessageBridgePlugin }
            ?.skipDuplicateCheck == true

    private fun propertiesOf(processLink: PluginProcessLink): ReceiveEventProperties? =
        processLink.actionProperties?.let { objectMapper.treeToValue(it, ReceiveEventProperties::class.java) }

    /**
     * The cases waiting at the link's activity whose correlation variable equals the event's value at the
     * correlation key. Empty, with a log line, when the link or the event lacks a correlation: a link is
     * never allowed to continue every waiting case. Only cases (process instances with a business key) count.
     */
    private fun findWaits(
        processLink: PluginProcessLink,
        event: EmbEvent,
    ): List<Wait> {
        val properties = propertiesOf(processLink)
        val key = properties?.correlationKey?.trim()?.takeUnless { it.isEmpty() }
        val variable = properties?.correlationVariable?.trim()?.takeUnless { it.isEmpty() }
        if (key == null || variable == null || !key.startsWith("/")) {
            logger.warn {
                "Skipping process link for '${processLink.processDefinitionId}' at '${processLink.activityId}': a receive " +
                    "task or catch event needs a correlation key (a JSON Pointer such as /CasusId) and a correlation variable"
            }
            return emptyList()
        }
        val value = event.data?.at(key)?.takeIf { it.isValueNode && !it.isNull }?.asText()
        if (value == null) {
            logger.debug { "EMB event '${event.eventId}' has no value at '$key' to correlate on" }
            return emptyList()
        }

        // Suspended process instances are left waiting: the engine refuses to continue them.
        val cases =
            runtimeService
                .createProcessInstanceQuery()
                .processDefinitionId(processLink.processDefinitionId)
                .variableValueEquals(variable, value)
                .active()
                .list()
                .filter { it.businessKey != null }
        return cases.flatMap { case ->
            when (processLink.activityType) {
                // Behind an event-based gateway the execution waits at the gateway, and only its message
                // subscription is on the catch event.
                ActivityTypeWithEventName.INTERMEDIATE_CATCH_EVENT_END ->
                    runtimeService
                        .createEventSubscriptionQuery()
                        .eventType(MESSAGE_EVENT_TYPE)
                        .processInstanceId(case.id)
                        .activityId(processLink.activityId)
                        .list()
                        .map { Wait(case.id, case.businessKey, it.id) }

                else -> enteredReceiveTasks(case.id, processLink).map { Wait(case.id, case.businessKey, it.id) }
            }
        }
    }

    /**
     * Only a receive task that was entered and not yet left has an activity instance. An execution
     * parked on an asynchronous continuation before or after it has a transition instance instead.
     */
    private fun enteredReceiveTasks(
        processInstanceId: String,
        processLink: PluginProcessLink,
    ): List<ActivityInstance> =
        runtimeService
            .getActivityInstance(processInstanceId)
            ?.getActivityInstances(processLink.activityId)
            ?.toList()
            .orEmpty()

    /** Null when an earlier link of this event has already ended the wait. */
    private fun continueWait(
        processLink: PluginProcessLink,
        wait: Wait,
        variables: Map<String, Any>,
    ): StartedCase? {
        if (processLink.activityType == ActivityTypeWithEventName.INTERMEDIATE_CATCH_EVENT_END) {
            val subscription =
                runtimeService.createEventSubscriptionQuery().eventSubscriptionId(wait.id).singleResult() ?: return null
            logger.info { "Correlating message to execution '${subscription.executionId}' at '${processLink.activityId}'" }
            // The subscription's name has any expression in the BPMN message name resolved.
            runtimeService.messageEventReceived(subscription.eventName, subscription.executionId, variables)
        } else {
            val executionId =
                enteredReceiveTasks(wait.processInstanceId, processLink)
                    .firstOrNull { it.id == wait.id }
                    ?.executionIds
                    ?.firstOrNull() ?: return null
            logger.info { "Signaling execution '$executionId' at '${processLink.activityId}'" }
            runtimeService.signal(executionId, variables)
        }
        val processDefinitionName = repositoryService.getProcessDefinition(processLink.processDefinitionId).let { it.name ?: it.key }
        return StartedCase(processLink.id, processDefinitionName, wait.processInstanceId, wait.businessKey)
    }

    /** Null, with a log line, when the link is skipped: configuration is skipped, not thrown, so one link cannot block the others. */
    private fun startCase(
        processLink: PluginProcessLink,
        variables: Map<String, Any>,
    ): StartedCase? {
        // An event subprocess's start event has the same activity type, but no process can be started there.
        val startEvent =
            repositoryService
                .getBpmnModelInstance(processLink.processDefinitionId)
                .getModelElementById<ModelElementInstance>(processLink.activityId)
        if (startEvent?.parentElement !is Process) {
            logger.warn {
                "Skipping process link for '${processLink.processDefinitionId}': " +
                    "'${processLink.activityId}' is not a start event of the process itself"
            }
            return null
        }

        if (repositoryService.getProcessDefinition(processLink.processDefinitionId).isSuspended) {
            logger.warn {
                "Skipping process link for '${processLink.processDefinitionId}': the process definition is suspended"
            }
            return null
        }

        val processDefinitionCaseDefinition =
            processDefinitionCaseDefinitionService
                .findByProcessDefinitionIdOrNull(ProcessDefinitionId(processLink.processDefinitionId))
                ?: run {
                    logger.debug {
                        "Skipping process link for '${processLink.processDefinitionId}': " +
                            "no case definition is linked to it, typically because it is a system process " +
                            "or an earlier, detached version of the process"
                    }
                    return null
                }

        // Only the deployed, active version of a case definition may be started. Without this an
        // old process link would keep creating cases against a superseded version.
        val activeCaseDefinition =
            caseDefinitionService.getActiveCaseDefinition(processDefinitionCaseDefinition.id.caseDefinitionId.key)
        if (activeCaseDefinition?.id != processDefinitionCaseDefinition.id.caseDefinitionId) {
            logger.debug {
                "Skipping process link for '${processLink.processDefinitionId}': " +
                    "it points at a case definition version that is no longer active"
            }
            return null
        }

        if (!processDefinitionCaseDefinition.canInitializeDocument) {
            logger.warn {
                "Not starting a case for process definition '${processLink.processDefinitionId}': " +
                    "canInitializeDocument is false on the linked case definition"
            }
            return null
        }

        val messageName = getMessageName(processLink) ?: return null

        val documentResult =
            AuthorizationContext.runWithoutAuthorization {
                documentService.createDocument(
                    NewDocumentRequest(
                        activeCaseDefinition.id.key,
                        activeCaseDefinition.id.key,
                        activeCaseDefinition.id.versionTag.toString(),
                        JsonNodeFactory.instance.objectNode(),
                    ),
                )
            }
        val document =
            documentResult.resultingDocument().orElse(null)
                ?: run {
                    // Typically a document schema with required fields, which an empty document cannot meet.
                    logger.warn {
                        "Not starting a case for process definition '${processLink.processDefinitionId}': " +
                            "its document could not be created: ${documentResult.errors()}"
                    }
                    return null
                }
        val businessKey = document.id().toString()

        logger.info {
            "Creating a case for case definition " +
                "'${activeCaseDefinition.id.key}' (${activeCaseDefinition.id.versionTag}) " +
                "by correlating start message '$messageName' to '${processLink.activityId}'"
        }
        // Correlated to the start message rather than started by process definition key: "by key"
        // enters a process at its plain start event when it also has one, so this start event and
        // its listeners would never run. The message name is read from the linked element; it is
        // never configured or matched on.
        val processInstance =
            runtimeService
                .createMessageCorrelation(messageName)
                .processDefinitionId(processLink.processDefinitionId)
                // Valtimo resolves `doc:` for a process instance from its business key, and associates
                // the instance with that document when its start event runs.
                .processInstanceBusinessKey(businessKey)
                .setVariables(variables)
                .correlateStartMessage()

        val processDefinitionName =
            repositoryService
                .getProcessDefinition(processLink.processDefinitionId)
                .let { it.name ?: it.key }
        // Usually already associated by Valtimo's start event listener; only fill the gap, the same
        // way Valtimo's own start paths do.
        AuthorizationContext.runWithoutAuthorization {
            if (processDocumentAssociationService
                    .findProcessDocumentInstance(OperatonProcessInstanceId(processInstance.id))
                    .isEmpty
            ) {
                processDocumentAssociationService.createProcessDocumentInstance(
                    processInstance.id,
                    UUID.fromString(businessKey),
                    processDefinitionName,
                )
            }
        }
        return StartedCase(processLink.id, processDefinitionName, processInstance.id, businessKey)
    }

    private fun buildProcessVariables(event: EmbEvent): Map<String, Any> {
        val variables =
            mutableMapOf<String, Any>(
                "eventId" to event.eventId,
                "eventItemId" to event.eventItemId,
            )
        event.data?.let { variables["eventData"] = LegacyJsonNodes.toJackson2(it) }
        return variables
    }

    /** Null, with a warning, when the linked element has no message. */
    private fun getMessageName(processLink: PluginProcessLink): String? {
        val messageName =
            repositoryService
                .getBpmnModelInstance(processLink.processDefinitionId)
                .getModelElementById<CatchEvent>(processLink.activityId)
                ?.eventDefinitions
                ?.filterIsInstance<MessageEventDefinition>()
                ?.firstOrNull()
                ?.message
                ?.name
        if (messageName == null) {
            logger.warn {
                "Skipping process link for '${processLink.processDefinitionId}': element " +
                    "'${processLink.activityId}' is not a catch event with a message"
            }
        }
        return messageName
    }

    companion object {
        private const val MESSAGE_EVENT_TYPE = "message"
        private val SUPPORTED_ACTIVITY_TYPES =
            setOf(
                ActivityTypeWithEventName.MESSAGE_START_EVENT_START,
                ActivityTypeWithEventName.RECEIVE_TASK_END,
                ActivityTypeWithEventName.INTERMEDIATE_CATCH_EVENT_END,
            )
        private val logger = KotlinLogging.logger {}
    }
}
