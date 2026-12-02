package com.amazon.mcf.inbound.test.plan

import com.amazon.mcf.inbound.test.FlowResult
import com.amazon.mcf.inbound.test.TestSupport
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.securestore.SecureStoreService

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Drives the Plan flows offline: the REAL scripts in the step order of each .iflw, with the adapter calls replaced by stand-ins
 * the test passes in, and every router decided by its own condition in the .iflw (TestSupport.route).
 *
 * The steps that only write to the Monitor (Set Title ... Content Modifiers, logMessage / logException from the script collection)
 * are not run; they change nothing the next step reads.
 *
 * Adapter stand-ins (closures), each defaulting to a success:
 *   token  : { Message m -> LWA token response body }
 *   amazon : { String operation, Message m -> response body, or throw an AdapterHttpError }   operation POST | PUT | GET | CONFIRM
 *   bapi   : { String request -> BAPI response body }
 */
class PlanFlows {

    static final String TOKEN_RESPONSE = '{"access_token":"test-access-token","token_type":"bearer","expires_in":3600}'
    static final String BAPI_OK = '<rfc:BAPI_PO_CHANGE.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions"><RETURN/></rfc:BAPI_PO_CHANGE.Response>'

    /** Fake LWA credentials in the Secure Store stub, under the names the flow's configuration uses. */
    static void fakeCredentials(String flow) {
        def p = parameters('plan', flow)
        SecureStoreService.register(p.getProperty('Selling Partner API Security Material'), 'test-client-id', 'test-client-secret')
        SecureStoreService.register(p.getProperty('Selling Partner API Security Parameter'), 'unused', 'test-refresh-token')
    }

    private static void step(FlowResult r, String flow, String file, String function = 'processData') {
        run('plan', flow, file, function, r.message, r.log)
    }

    private static String decide(FlowResult r, String flow, String router) {
        def b = route('plan', flow, router, r.message)
        r.branches << "${router} -> ${b}".toString()
        return b
    }

    /**
     * Flow 4 SubmitInboundPlan for one queue body (the IDoc with its PLANMETA comment, as Flow 8 passes it on).
     * opts: amazon, token, bapi (stand-ins), parameters (overrides by parameter name), monitorId (SAP_MessageProcessingLogID).
     */
    static FlowResult submit(String body, Map opts = [:]) {
        fakeCredentials('submit')
        def r = new FlowResult(message: message(body))
        def m = r.message
        initialParameters('plan', 'submit', m, (opts.parameters ?: [:]) as Map)
        if (opts.monitorId) m.setHeader('SAP_MessageProcessingLogID', opts.monitorId)
        def amazon = (opts.amazon ?: { String op, Message x -> op == 'PUT' ? '{"id":"' + x.getProperty('f02Text') + '"}' : '{"id":"test-plan-id"}' }) as Closure
        def bapi = (opts.bapi ?: { String req -> BAPI_OK }) as Closure
        def token = (opts.token ?: { Message x -> TOKEN_RESPONSE }) as Closure
        String stage = 'parse'
        try {
            step(r, 'submit', '01_ParseIdoc.groovy')                                         // Parse Plan IDoc
            if (decide(r, 'submit', 'SKIP?') == 'Skip') { r.outcome = 'skipped'; return r }
            step(r, 'submit', '02_AssemblePayload.groovy')                                   // Assemble Payload
            step(r, 'submit', 'buildSpAuthMetadata.groovy')                                  // Build SP-API Auth Request
            m.setBody(token(m))                                                              // Get LWA Token (HTTP)
            step(r, 'submit', 'setAccessToken.groovy')                                       // Set Access Token
            def op = decide(r, 'submit', 'POST or PUT?')
            r.amazonRequests << [operation: op, body: m.getBody(String)]
            stage = 'amazon'
            m.setBody(amazon(op, m))                                                         // POST createAndConfirmInboundPlan / PUT updateInboundPlan
            stage = 'after'
            step(r, 'submit', '03_ExtractPlanId.groovy')                                     // Extract Plan Id
            if (decide(r, 'submit', 'POST?') == 'POST') {
                step(r, 'submit', '04_WritebackBuilder.groovy', 'buildPlanId')               // Build F02 Plan Id Write
                r.sapWrites << m.getBody(String)
                m.setBody(bapi(m.getBody(String)))                                           // Save F02 Plan Id (BAPI_PO_CHANGE)
                step(r, 'submit', 'CheckBapiReturn.groovy')                                  // Check F02 Write
            }
            step(r, 'submit', '05_BuildDataStoreEntry.groovy')                               // Build Data Store Entry
            r.dataStoreEntry = m.getBody(String)                                             // Write Data Store Entry
            r.outcome = 'submitted'
        } catch (Throwable t) {
            r.error = t
            handleSubmitFailure(r, t, bapi)
        }
        return r
    }

    /** Flow 4 Exception Subprocess: Classify Error, then the local process Handle Failure (Report Failure, Notify Alert, Park In DLQ). */
    private static void handleSubmitFailure(FlowResult r, Throwable t, Closure bapi) {
        def m = r.message
        m.setProperty('CamelExceptionCaught', t)
        step(r, 'submit', 'classifyAlert.groovy', 'classifyError')                          // Classify Error
        if (decide(r, 'submit', 'Retry?') == 'Yes') { r.outcome = 'retry'; return }          // Error End: the queue redelivers
        step(r, 'submit', '06_PrepareFailure.groovy', 'prepareFailure')                     // Report Failure: Prepare Failure Result
        step(r, 'submit', '04_WritebackBuilder.groovy', 'buildFailure')                     //                 Build FAILURE Write
        r.sapWrites << m.getBody(String)
        m.setBody(bapi(m.getBody(String)))                                                   //                 Save FAILURE (BAPI_PO_CHANGE)
        step(r, 'submit', 'CheckBapiReturn.groovy')
        notify(r, 'submit')                                                                  // Notify Alert
        if (decide(r, 'submit', 'Park in DLQ?') == 'Yes') {                                  // Park In DLQ
            step(r, 'submit', 'prepareDlqMessage.groovy', 'prepareDlqMessage')
            step(r, 'submit', 'prepareDlqMessage.groovy', 'logRejection')
            r.dlq = [headers: new LinkedHashMap(m.getHeaders()), body: m.getBody(String)]
        }
        r.outcome = 'failed'
    }

    /**
     * Flow 9 GetAndConfirmInboundPlan for one Data Store entry (the body PollInboundPlan sends over ProcessDirect).
     * opts: amazon { op, m -> body } for GET and CONFIRM, token, bapi, parameters, monitorId, noteExists (the dedup note is already there).
     * outcome = the evaluator's planOutcome, or 'read-error' when the run went to the Exception Subprocess.
     */
    static FlowResult getAndConfirm(String entry, Map opts = [:]) {
        fakeCredentials('getandconfirm')
        def r = new FlowResult(message: message(entry))
        def m = r.message
        initialParameters('plan', 'getandconfirm', m, (opts.parameters ?: [:]) as Map)
        if (opts.monitorId) m.setHeader('SAP_MessageProcessingLogID', opts.monitorId)
        def amazon = opts.amazon as Closure
        def bapi = (opts.bapi ?: { String req -> BAPI_OK }) as Closure
        def token = (opts.token ?: { Message x -> TOKEN_RESPONSE }) as Closure
        def f = 'getandconfirm'
        try {
            step(r, f, '01_ParseEntry.groovy')                                               // Parse Entry
            step(r, f, '03_BuildApiPaths.groovy')                                            // Build API Paths
            step(r, f, 'buildSpAuthMetadata.groovy')                                         // Build SP-API Auth Request
            m.setBody(token(m))                                                              // Get LWA Token (HTTP)
            step(r, f, 'setAccessToken.groovy')                                              // Set Access Token
            r.amazonRequests << [operation: 'GET', planId: m.getProperty('planId')]
            m.setBody(amazon('GET', m))                                                      // GET getInboundPlan
            step(r, f, '02_EvaluatePlan.groovy')                                             // Evaluate Plan
            r.outcome = m.getProperty('planOutcome')
            def b = decide(r, f, 'Outcome?')
            if (b == 'Needs Confirm') {
                r.amazonRequests << [operation: 'CONFIRM', planId: m.getProperty('planId'), body: m.getBody(String)]
                m.setBody(amazon('CONFIRM', m))                                              // POST confirmInboundPlan
                return r
            }
            if (b != 'Success' && b != 'Terminal') return r                                  // NOT READY OR FAILED: entry kept
            step(r, f, '04_WritebackBuilder.groovy', b == 'Success' ? 'buildSuccess' : 'buildTerminal')
            r.sapWrites << m.getBody(String)
            m.setBody(bapi(m.getBody(String)))                                               // Save Result (BAPI_PO_CHANGE)
            step(r, f, 'CheckBapiReturn.groovy')
            step(r, f, 'classifyAlert.groovy', 'classifyOutcome')                            // Classify Outcome
            notify(r, f, (opts.noteExists ?: false) as boolean)                              // Notify Alert
            r.dataStoreDeleted = true                                                        // Delete Data Store Entry
        } catch (Throwable t) {                                                              // Exception Subprocess of ProcessOnePlan
            r.error = t
            r.outcome = 'read-error'
            m.setProperty('CamelExceptionCaught', t)
            step(r, f, 'classifyAlert.groovy', 'classifyReadError')                         // Classify Read Error
            notify(r, f, (opts.noteExists ?: false) as boolean)                              // Notify Alert; the entry stays
        }
        return r
    }

    /**
     * Flow 2 BuildInboundPlanIDoc for one order number: the reads in the .iflw order, each answered by sap (default: the rows of
     * opts.tables, a SapTables). The flow has no router. outcome = qualifies | not-qualified; the response JSON is r.message's body.
     */
    static FlowResult build(String ebeln, Map opts) {
        def r = new FlowResult(message: message(groovy.json.JsonOutput.toJson([ebeln: ebeln, source: 'SCHEDULER'])))
        def m = r.message
        initialParameters('plan', 'build', m, (opts.parameters ?: [:]) as Map)
        def tables = opts.tables as SapTables
        def sap = (opts.sap ?: { String table, String req -> tables.respond(table, req) }) as Closure
        def read = { String builder, String parser ->
            step(r, 'build', '01_RfcRequestBuilders.groovy', builder)
            def req = m.getBody(String)
            def table = SapTables.tableOf(req)
            r.sapReads << [table: table, request: req]
            m.setBody(sap(table, req))                                                       // Request Reply, RFC receiver
            step(r, 'build', parser)
        }
        step(r, 'build', '00_ParseInput.groovy')                                             // Parse Input
        read('buildEkko', '01a_ParseEkkoHeader.groovy')                                      // Read EKKO, Parse EKKO Header
        read('buildEkpo', '02_ParseEkpoItems.groovy')                                        // Read EKPO, Parse EKPO Items
        read('buildEket', '03_ParseEketWindow.groovy')                                       // Read EKET, Parse EKET Window
        read('buildReadText', '04_ParseTextsQualify.groovy')                                 // Read Header Texts, Parse Texts Qualify
        read('buildT001w', '05_ParseT001wPlant.groovy')                                      // Read Plant T001W, Parse T001W Plant
        read('buildAdrc', '06_ParseAdrcAddress.groovy')                                      // Read Plant Address ADRC, Parse ADRC Address
        read('buildT001wReceiving', '05a_ParseReceivingPlantKunnr.groovy')                   // Read Receiving Plant T001W, Parse KUNNR
        step(r, 'build', '07_BuildIdocXml.groovy')                                           // Build IDoc XML
        step(r, 'build', '08_BuildResponse.groovy')                                          // Build Response
        r.outcome = new groovy.json.JsonSlurper().parseText(m.getBody(String)).qualifies ? 'qualifies' : 'not-qualified'
        return r
    }

    /**
     * Flow 1 InboundPlanScheduler, one timer run: the EKKO scan (answered by ekko { String request -> RFC_READ_TABLE response }), then
     * the Looping Process Call ProcessOneOrder, which sends one {ebeln, source} body per candidate to CreateInboundPlanFromSTO (create
     * { String body -> anything }; default: recorded only). The loop runs while its own condition in the .iflw holds, at most loopMaximum.
     * aedatFrom is an expression row of Set Initial Parameters (${date:now-Nd:yyyyMMdd}); it is evaluated here. r.queueMessage is unused;
     * the bodies sent are r.sent.
     */
    static Map scheduler(Map opts) {
        def r = new FlowResult(message: message(''))
        def m = r.message
        initialParameters('plan', 'scheduler', m, (opts.parameters ?: [:]) as Map)
        def rowsAll = TestSupport.allRows(TestSupport.contentModifier('plan', 'scheduler', 'Set Initial Parameters').propertyTable)
        def aedat = rowsAll.find { it.Name == 'aedatFrom' }
        def dm = (aedat.Value =~ /^\$\{date:now-(\d+)d:yyyyMMdd\}$/)
        assert aedat.Type == 'expression' && dm.matches() : "aedatFrom: unsupported expression ${aedat.Value}"
        def now = (opts.now ?: new Date()) as Date
        m.setProperty('aedatFrom', new Date(now.time - (dm.group(1) as long) * 86400_000L).format('yyyyMMdd'))
        step(r, 'scheduler', '01_BuildEkkoScanRequest.groovy')                               // Build EKKO Scan Request
        r.sapReads << [table: 'EKKO', request: m.getBody(String)]
        m.setBody((opts.ekko as Closure)(m.getBody(String)))                                 // Read EKKO (RFC)
        step(r, 'scheduler', '02_ParseEkkoCandidates.groovy')                                // Parse EKKO Candidates
        def loop = TestSupport.loop('plan', 'scheduler', 'Loop Orders')
        def sent = []
        def create = (opts.create ?: { String b -> null }) as Closure
        int n = 0
        while (n < loop.max && loopHolds(loop.condition, m)) {                               // Loop Orders (Looping Process Call)
            step(r, 'scheduler', '03_EmitOrderForLoop.groovy')                               //   Emit Order For Loop
            sent << m.getBody(String)
            create(m.getBody(String))                                                        //   Call CreateInboundPlanFromSTO (ProcessDirect)
            n++
        }
        return [result: r, sent: sent, aedatFrom: m.getProperty('aedatFrom')]
    }

    /** The loop condition form the Scheduler uses: ${property.A} < ${property.B}, compared as numbers. */
    static boolean loopHolds(String condition, Message m) {
        def c = (condition.trim() =~ /^\$\{property\.(\w+)\}\s*<\s*\$\{property\.(\w+)\}$/)
        assert c.matches() : "Unsupported loop condition: ${condition}"
        return (m.getProperty(c.group(1)) as int) < (m.getProperty(c.group(2)) as int)
    }

    /**
     * Flow 3 CreateInboundPlanFromSTO for one order number. opts: build { Message m -> Build response JSON } (the ProcessDirect call
     * to Flow 2), bapi, parameters. outcome = queued | not-qualified.
     */
    static FlowResult create(String ebeln, Map opts) {
        def r = new FlowResult(message: message(groovy.json.JsonOutput.toJson([ebeln: ebeln, source: 'SCHEDULER'])))
        def m = r.message
        initialParameters('plan', 'create', m, (opts.parameters ?: [:]) as Map)
        def bapi = (opts.bapi ?: { String req -> BAPI_OK }) as Closure
        step(r, 'create', '00_SetMonitorReference.groovy', 'setMonitorReference')            // Set Monitor Reference
        m.setBody((opts.build as Closure)(m))                                                // Call BuildInboundPlanIDoc (ProcessDirect)
        step(r, 'create', '01_ParseBuilderResponse.groovy')                                  // Parse Builder Response
        if (decide(r, 'create', 'Qualifies?') != 'Qualified') { r.outcome = 'not-qualified'; return r }
        step(r, 'create', '02_WritebackBuilder.groovy', 'buildLock')                         // Build IN_PROGRESS Lock
        r.sapWrites << m.getBody(String)
        m.setBody(bapi(m.getBody(String)))                                                   // Save Lock (BAPI_PO_CHANGE)
        step(r, 'create', 'CheckBapiReturn.groovy')
        step(r, 'create', '03_HandIdocToSubmit.groovy')                                      // Prepare Queue Message
        r.queueMessage = m.getBody(String)                                                   // Send to Plan Queue (JMS)
        r.outcome = 'queued'
        return r
    }

    /**
     * Flow 8 ReadInboundPlansFromQueue for one queue message, delivered for the (retries + 1)th time (JMS header SAPJMSRetries).
     * The body it hands to SubmitInboundPlan over ProcessDirect is r.queueMessage. outcome = forwarded.
     */
    static FlowResult queue(String body, int retries = 0, Map opts = [:]) {
        def r = new FlowResult(message: message(body))
        def m = r.message
        initialParameters('plan', 'queue', m, (opts.parameters ?: [:]) as Map)
        m.setHeader('SAPJMSRetries', retries.toString())
        step(r, 'queue', '08_QueueReader.groovy', 'setMonitorReference')                    // Set Monitor Reference
        step(r, 'queue', '08_QueueReader.groovy', 'setFinalAttempt')                        // Set Final Attempt
        r.queueMessage = m.getBody(String)                                                   // End: ProcessDirect to SubmitInboundPlan
        r.outcome = 'forwarded'
        return r
    }

    /**
     * Flow 8 Exception Subprocess, when SubmitInboundPlan could not finish (for example its FAILURE write failed): Classify Final Failure,
     * then Handle Final Failure. outcome = retry (not the last attempt) | notified.
     */
    static FlowResult queueFinalFailure(String body, Throwable error, int retries, Map opts = [:]) {
        def r = queue(body, retries, opts)
        def m = r.message
        r.error = error
        m.setProperty('CamelExceptionCaught', error)
        step(r, 'queue', 'classifyAlert.groovy', 'classifyFinalFailure')                    // Classify Final Failure
        if (decide(r, 'queue', 'Final attempt?') != 'Yes') { r.outcome = 'retry'; return r } // Error End: redelivered
        notify(r, 'queue')
        r.outcome = 'notified'
        return r
    }

    /** Flow 6 ReceiveInboundPlanIDoc for what the IDoc sender adapter delivers. outcome = queued; the JMS body is r.queueMessage. */
    static FlowResult receive(String body, Map opts = [:]) {
        def r = new FlowResult(message: message(body))
        initialParameters('plan', 'receive', r.message, (opts.parameters ?: [:]) as Map)
        step(r, 'receive', '01_UnwrapIdoc.groovy')                                           // Unwrap IDoc
        r.queueMessage = r.message.getBody(String)                                           // Send to Plan Queue (JMS)
        r.outcome = 'queued'
        return r
    }

    /** A Data Store entry as PollInboundPlan's Select returns it, written hoursAgo hours ago (synth: built here, not captured). */
    static String entry(String ebeln, String planId, long hoursAgo = 0) {
        def f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'")
        f.setTimeZone(TimeZone.getTimeZone('UTC'))
        def ts = f.format(new Date(System.currentTimeMillis() - hoursAgo * 3600_000L))
        return "<?xml version='1.0' encoding='UTF-8'?><messages><message id=\"${ebeln}\"><InboundPlanEntry><ebeln>${ebeln}</ebeln><inboundPlanId>${planId}</inboundPlanId><timestamp>${ts}</timestamp></InboundPlanEntry></message></messages>".toString()
    }

    /** Local process Notify Alert: Build Mail, then Send? ; the mail is captured instead of sent. Flow 9 also checks the dedup note. */
    static void notify(FlowResult r, String flow, boolean noteExists = false) {
        def m = r.message
        step(r, flow, 'buildAlertMail.groovy', 'buildAlertMail')
        if (decide(r, flow, 'Send?') == 'Yes') {
            boolean send = true
            if (flow == 'getandconfirm') {                                                   // Select Note, Check Note, Already notified?
                if (noteExists) m.setHeader('SAP_DataStoreEntryCreatedAt', '2026-11-23T00:00:00Z')
                step(r, flow, 'buildAlertMail.groovy', 'checkNote')
                send = decide(r, flow, 'Already notified?') != 'Yes'
                m.getHeaders().remove('SAP_DataStoreEntryCreatedAt')
            }
            if (send) r.email = [to: m.getHeader('CamelMailTo'), from: m.getHeader('CamelMailFrom'),
                                 subject: m.getHeader('CamelEmailSubject'), body: m.getBody(String)]
        }
    }
}
