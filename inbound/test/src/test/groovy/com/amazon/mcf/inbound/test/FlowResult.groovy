package com.amazon.mcf.inbound.test

import com.sap.gateway.ip.core.customdev.util.Message

/**
 * What one simulated flow run produced, captured at the points where the real flow hands data to an adapter:
 * the requests to Amazon, the RFC/BAPI writes to SAP, the queue message, the Data Store entry, the email and the DLQ message.
 * Tests assert on these, so a test reads like the flow's outputs on the tenant.
 */
class FlowResult {
    /** submitted | skipped | retry (Error End, the queue redelivers) | failed (final failure handled) | not-qualified | queued | ... */
    String outcome
    Message message
    MessageLogRecorder log = new MessageLogRecorder()
    final List<String> branches = []          // router decisions, as "<router> -> <branch>"
    final List<Map> amazonRequests = []      // [operation: 'POST'|'PUT'|'GET'|'CONFIRM', body: ...]
    final List<String> sapWrites = []        // RFC/BAPI request bodies sent to SAP, in order
    final List<Map> sapReads = []            // [table: 'EKKO'|...|'T001W_RECEIVING'|'TEXTS', request: body], in order
    String queueMessage                      // body sent to the JMS queue
    String dataStoreEntry                    // body written to the Data Store
    boolean dataStoreDeleted
    Map email                                // [to, from, subject, body] when a mail is sent
    Map dlq                                  // [headers: Map, body: String] when the message is parked
    Throwable error                          // the exception the run raised (before classification)
    Throwable mailError                      // the exception of the Send Mail step, when it failed (the run goes on)
    FlowResult r3                            // the R3 run a relay flow (ISN R2) called

    String branch(String router) { branches.find { it.startsWith(router + ' -> ') }?.substring(router.length() + 4) }
}
