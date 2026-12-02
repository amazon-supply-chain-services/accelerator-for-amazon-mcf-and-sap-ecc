package com.amazon.mcf.inbound.test.shipment

import com.amazon.mcf.inbound.test.FlowResult
import com.amazon.mcf.inbound.test.TestSupport
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.securestore.SecureStoreService

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Drives the Shipment flows offline, as PlanFlows does for the Plan flows: the REAL scripts in the step order of each .iflw (printed by
 * tools/iflw_steps.py), adapter calls replaced by stand-ins, routers decided by their own conditions in the .iflw.
 * The Set Title Content Modifiers and the Log steps (script collection) are not run; they change nothing the next step reads.
 *
 * Stand-ins (closures), each defaulting to a success:
 *   token  : { Message m -> LWA token response body }
 *   amazon : { String operation, Message m -> response body, or throw an AdapterHttpError }   operation POST | PUT | GET
 *   rfc    : { String request -> RFC_SAVE_TEXT response }   (no Shipment step reads the RFC_SAVE_TEXT response)
 */
class ShipmentFlows {

    static final String TOKEN_RESPONSE = '{"access_token":"test-access-token","token_type":"bearer","expires_in":3600}'

    /**
     * The RFC_SAVE_TEXT stand-in: answers as SAP did in the recorded shipment-05 write (samples/shipment/submit/actual_shipment-05_rfc_save_text_response.xml):
     * empty MESSAGES and the saved text lines echoed back with MANDT 800 and COUNTER 000.
     */
    static String saveTextResponse(String request) {
        def d = new groovy.xml.XmlSlurper().parseText(request)
        def items = d.TEXT_LINES.item.collect {
            "<item><MANDT>800</MANDT><TDOBJECT>${it.TDOBJECT.text()}</TDOBJECT><TDNAME>${it.TDNAME.text()}</TDNAME><TDID>${it.TDID.text()}</TDID>" +
            "<TDSPRAS>${it.TDSPRAS.text()}</TDSPRAS><COUNTER>000</COUNTER><TDFORMAT>${it.TDFORMAT.text()}</TDFORMAT><TDLINE>${groovy.xml.XmlUtil.escapeXml(it.TDLINE.text())}</TDLINE></item>"
        }.join('')
        return '<?xml version="1.0" encoding="UTF-8" standalone="no"?><rfc:RFC_SAVE_TEXT.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions">' +
               '<MESSAGES/><TEXT_LINES>' + items + '</TEXT_LINES></rfc:RFC_SAVE_TEXT.Response>'
    }

    static void fakeCredentials(String flow) {
        def p = parameters('shipment', flow)
        SecureStoreService.register(p.getProperty('Selling Partner API Security Material'), 'test-client-id', 'test-client-secret')
        SecureStoreService.register(p.getProperty('Selling Partner API Security Parameter'), 'unused', 'test-refresh-token')
    }

    private static void step(FlowResult r, String flow, String file, String function = 'processData') {
        run('shipment', flow, file, function, r.message, r.log)
    }

    private static String decide(FlowResult r, String flow, String router) {
        def b = route('shipment', flow, router, r.message)
        r.branches << "${router} -> ${b}".toString()
        return b
    }

    private static void save(FlowResult r, Closure rfc) {
        r.sapWrites << r.message.getBody(String)
        r.message.setBody(rfc(r.message.getBody(String)))                                   // Save (RFC_SAVE_TEXT)
    }

    /** Flow 4 SubmitInboundShipment for one queue body. opts: amazon, token, rfc, parameters, monitorId. outcome submitted | retry | failed. */
    static FlowResult submit(String body, Map opts = [:]) {
        fakeCredentials('submit')
        def r = new FlowResult(message: message(body))
        def m = r.message
        initialParameters('shipment', 'submit', m, (opts.parameters ?: [:]) as Map)
        if (opts.monitorId) m.setHeader('SAP_MessageProcessingLogID', opts.monitorId)
        def amazon = (opts.amazon ?: { String op, Message x -> '{"id":"test-shipment-id"}' }) as Closure
        def rfc = (opts.rfc ?: { String req -> saveTextResponse(req) }) as Closure
        def token = (opts.token ?: { Message x -> TOKEN_RESPONSE }) as Closure
        def f = 'submit'
        try {
            step(r, f, '01_ParseIdoc.groovy')                                                // Parse Delivery IDoc
            step(r, f, '02_AssemblePayload.groovy')                                          // Assemble Payload
            step(r, f, 'buildSpAuthMetadata.groovy')                                         // Build SP-API Auth Request
            m.setBody(token(m))                                                              // Get LWA Token
            step(r, f, 'setAccessToken.groovy')                                              // Set Access Token
            def op = decide(r, f, 'POST or PUT?') == 'Route 1' ? 'POST' : 'PUT'
            r.amazonRequests << [operation: op, body: m.getBody(String)]
            m.setBody(amazon(op, m))                                                         // POST createInboundShipment / PUT updateInboundShipment
            step(r, f, '03_ExtractShipmentId.groovy')                                        // Extract Shipment Id
            if (decide(r, f, 'POST?') == 'POST') {
                step(r, f, '04_WritebackBuilder.groovy', 'buildShipmentId')                  // Build 0003 Shipment Id Write
                save(r, rfc)                                                                 // Save 0003
            }
            step(r, f, '05_BuildDataStoreEntry.groovy')                                      // Build Data Store Entry
            r.dataStoreEntry = m.getBody(String)                                             // Write Data Store Entry
            r.outcome = 'submitted'
        } catch (Throwable t) {
            r.error = t
            m.setProperty('CamelExceptionCaught', t)
            step(r, f, 'classifyAlert.groovy', 'classifyError')                             // Classify Error
            if (decide(r, f, 'Retry?') == 'Yes') { r.outcome = 'retry'; return r }           // Handle Failure: Error End
            step(r, f, '06_PrepareFailure.groovy', 'prepareFailure')                        // Report Failure
            step(r, f, '04_WritebackBuilder.groovy', 'buildResultStatus')                   //   Build 0011 Status Write
            save(r, rfc)                                                                     //   Save 0011
            step(r, f, '04_WritebackBuilder.groovy', 'buildResultAction')                   //   Build 0001 FAILURE Write
            save(r, rfc)                                                                     //   Save 0001
            notify(r, f)                                                                     // Notify Alert
            if (decide(r, f, 'Park in DLQ?') == 'Yes') {                                     // Park In DLQ
                step(r, f, 'prepareDlqMessage.groovy', 'prepareDlqMessage')
                step(r, f, 'prepareDlqMessage.groovy', 'logRejection')
                r.dlq = [headers: new LinkedHashMap(m.getHeaders()), body: m.getBody(String)]
            }
            r.outcome = 'failed'
        }
        return r
    }

    /** Flow 9 GetInboundShipment for one Data Store entry. opts: amazon (GET), token, rfc, parameters, monitorId, noteExists. outcome = shipmentOutcome | read-error. */
    static FlowResult get(String entry, Map opts = [:]) {
        fakeCredentials('get')
        def r = new FlowResult(message: message(entry))
        def m = r.message
        initialParameters('shipment', 'get', m, (opts.parameters ?: [:]) as Map)
        if (opts.monitorId) m.setHeader('SAP_MessageProcessingLogID', opts.monitorId)
        def amazon = opts.amazon as Closure
        def rfc = (opts.rfc ?: { String req -> saveTextResponse(req) }) as Closure
        def token = (opts.token ?: { Message x -> TOKEN_RESPONSE }) as Closure
        def f = 'get'
        try {
            step(r, f, '01_ParseEntry.groovy')                                               // Parse Entry
            step(r, f, 'buildSpAuthMetadata.groovy')                                         // Build SP-API Auth Request
            m.setBody(token(m))                                                              // Get LWA Token
            step(r, f, 'setAccessToken.groovy')                                              // Set Access Token
            r.amazonRequests << [operation: 'GET', shipmentId: m.getProperty('shipmentId')]
            m.setBody(amazon('GET', m))                                                      // GET getInboundShipment
            step(r, f, '02_EvaluateShipment.groovy')                                         // Evaluate Shipment
            r.outcome = m.getProperty('shipmentOutcome')
            if (decide(r, f, 'Terminal Outcome?') != 'Terminal') return r                    // NOT_READY: entry kept
            step(r, f, '04_WritebackBuilder.groovy', 'buildResultStatus')                   // Build 0011 Status Write
            save(r, rfc)
            step(r, f, '04_WritebackBuilder.groovy', 'buildResultAction')                   // Build 0001 Action Write
            save(r, rfc)
            step(r, f, 'classifyAlert.groovy', 'classifyOutcome')                           // Classify Outcome
            notify(r, f, (opts.noteExists ?: false) as boolean)                              // Notify Alert
            r.dataStoreDeleted = true                                                        // Delete Data Store Entry
        } catch (Throwable t) {
            r.error = t
            r.outcome = 'read-error'
            m.setProperty('CamelExceptionCaught', t)
            step(r, f, 'classifyAlert.groovy', 'classifyReadError')                         // Classify Read Error
            notify(r, f, (opts.noteExists ?: false) as boolean)                              // Notify Alert; the entry stays
        }
        return r
    }

    /**
     * Flow 1 InboundShipmentScheduler, one timer run: the LIKP scan (likp { String request -> RFC_READ_TABLE response }), the router
     * Has Deliveries?, then the Looping Process Call Loop Deliveries (condition and loopMaximum from the .iflw), one {vbeln, source} body
     * per delivery to CreateInboundShipmentFromDelivery (create { String body -> anything }).
     */
    static Map scheduler(Map opts) {
        def r = new FlowResult(message: message(''))
        def m = r.message
        initialParameters('shipment', 'scheduler', m, (opts.parameters ?: [:]) as Map)
        step(r, 'scheduler', '01_BuildLikpScanRequest.groovy')                               // Build LIKP Scan Request
        r.sapReads << [table: 'LIKP', request: m.getBody(String)]
        m.setBody((opts.likp as Closure)(m.getBody(String)))                                 // Read LIKP
        step(r, 'scheduler', '02_ParseLikpCandidates.groovy')                                // Parse LIKP Candidates
        def sent = []
        if (decide(r, 'scheduler', 'Has Deliveries?') == 'Has Deliveries') {
            def loop = TestSupport.loop('shipment', 'scheduler', 'Loop Deliveries')
            def create = (opts.create ?: { String b -> null }) as Closure
            int n = 0
            while (n < loop.max && com.amazon.mcf.inbound.test.plan.PlanFlows.loopHolds(loop.condition, m)) {
                step(r, 'scheduler', '03_EmitDeliveryForLoop.groovy')                        //   Emit Delivery For Loop
                sent << m.getBody(String)
                create(m.getBody(String))                                                    //   Call CreateInboundShipmentFromDelivery
                n++
            }
        }
        return [result: r, sent: sent, aedatFrom: m.getProperty('aedatFrom')]
    }

    /**
     * Flow 2 BuildInboundShipmentIDoc for one delivery: the reads in .iflw order, each answered by sap (default: opts.tables, a
     * ShipmentSapTables), with the five "... OK?" routers that jump to Build Response when the delivery does not qualify.
     * outcome = qualifies | not-qualified; the response JSON is r.message's body.
     */
    static FlowResult build(String vbeln, Map opts) {
        def r = new FlowResult(message: message(groovy.json.JsonOutput.toJson([vbeln: vbeln])))
        def m = r.message
        initialParameters('shipment', 'build', m, (opts.parameters ?: [:]) as Map)
        def tables = opts.tables as ShipmentSapTables
        def sap = (opts.sap ?: { String table, String req -> tables.respond(table, req) }) as Closure
        def read = { String builder, String parser ->
            step(r, 'build', '01_RfcRequestBuilders.groovy', builder)
            def req = m.getBody(String)
            def table = ShipmentSapTables.tableOf(req)
            r.sapReads << [table: table, request: req]
            m.setBody(sap(table, req))
            step(r, 'build', parser)
        }
        def ok = { String router -> decide(r, 'build', router) == 'Continue' }
        step(r, 'build', '00_ParseInput.groovy')                                             // Parse Input
        read('buildDeliveryTexts', '02_ParseDeliveryTexts.groovy')                           // Read Delivery Texts
        if (ok('Delivery Texts OK?')) {
            read('buildDeliveryGetList', '03_ParseDelivery.groovy')                          // Read Delivery (BAPI_DELIVERY_GETLIST)
            read('buildEkpo', '04_ParseReceivingPlant.groovy')                               // Read Receiving Plant (EKPO)
            if (ok('Receiving Plant OK?')) {
                read('buildPlanTexts', '05_ParsePlanTexts.groovy')                           // Read Plan Texts (F01/F02)
                if (ok('Plan Texts OK?')) {
                    read('buildVekp', '06_ParseVekp.groovy')                                 // Read Handling Units (VEKP)
                    if (ok('Handling Units OK?')) {
                        read('buildVttk', '07_ParseVttk.groovy')                             // Read Shipment Document (VTTK)
                        read('buildLfa1', '08_ParseLfa1.groovy')                             // Read Carrier SCAC (LFA1)
                        read('buildVepo', '09_ParseVepo.groovy')                             // Read HU Contents (VEPO)
                        if (ok('HU Contents OK?')) {
                            read('buildT001w', '10_ParseT001wPlant.groovy')                  // Read Plant (T001W)
                            read('buildAdrc', '11_ParseAdrcAddress.groovy')                  // Read Plant Address (ADRC)
                            step(r, 'build', '12_BuildIdocXml.groovy')                       // Build IDoc XML
                        }
                    }
                }
            }
        }
        step(r, 'build', '13_BuildResponse.groovy')                                          // Build Response
        r.outcome = new groovy.json.JsonSlurper().parseText(m.getBody(String)).qualifies ? 'qualifies' : 'not-qualified'
        return r
    }

    /** Flow 3 CreateInboundShipmentFromDelivery for one delivery. opts: build { Message m -> Build response JSON }, rfc, parameters. */
    static FlowResult create(String vbeln, Map opts) {
        def r = new FlowResult(message: message(groovy.json.JsonOutput.toJson([vbeln: vbeln, source: 'SCHEDULER'])))
        def m = r.message
        initialParameters('shipment', 'create', m, (opts.parameters ?: [:]) as Map)
        def rfc = (opts.rfc ?: { String req -> saveTextResponse(req) }) as Closure
        step(r, 'create', '00_SetMonitorReference.groovy', 'setMonitorReference')            // Set Monitor Reference
        m.setBody((opts.build as Closure)(m))                                                // Call BuildInboundShipmentIDoc
        step(r, 'create', '01_ParseBuilderResponse.groovy')                                  // Parse Builder Response
        if (decide(r, 'create', 'Qualifies?') != 'Qualified') { r.outcome = 'not-qualified'; return r }
        step(r, 'create', '02_WritebackBuilder.groovy', 'buildLock')                         // Build IN_PROGRESS Lock
        save(r, rfc)                                                                         // Save Lock
        step(r, 'create', '03_HandIdocToSubmit.groovy')                                      // Prepare Queue Message
        r.queueMessage = m.getBody(String)                                                   // Send to Shipment Queue
        r.outcome = 'queued'
        return r
    }

    /** Flow 8 ReadInboundShipmentsFromQueue for one queue message on delivery (retries + 1). */
    static FlowResult queue(String body, int retries = 0, Map opts = [:]) {
        def r = new FlowResult(message: message(body))
        def m = r.message
        initialParameters('shipment', 'queue', m, (opts.parameters ?: [:]) as Map)
        m.setHeader('SAPJMSRetries', retries.toString())
        step(r, 'queue', '08_QueueReader.groovy', 'setMonitorReference')
        step(r, 'queue', '08_QueueReader.groovy', 'setFinalAttempt')
        r.queueMessage = m.getBody(String)
        r.outcome = 'forwarded'
        return r
    }

    /** Flow 8 Exception Subprocess: Classify Final Failure, then Handle Final Failure. outcome = retry | notified. */
    static FlowResult queueFinalFailure(String body, Throwable error, int retries, Map opts = [:]) {
        def r = queue(body, retries, opts)
        r.error = error
        r.message.setProperty('CamelExceptionCaught', error)
        step(r, 'queue', 'classifyAlert.groovy', 'classifyFinalFailure')
        if (decide(r, 'queue', 'Final attempt?') != 'Yes') { r.outcome = 'retry'; return r }
        notify(r, 'queue')
        r.outcome = 'notified'
        return r
    }

    /** Flow 6 ReceiveInboundShipmentIDoc: Check Delivery IDoc, then the queue. */
    static FlowResult receive(String body, Map opts = [:]) {
        def r = new FlowResult(message: message(body))
        initialParameters('shipment', 'receive', r.message, (opts.parameters ?: [:]) as Map)
        step(r, 'receive', '01_UnwrapIdoc.groovy')
        r.queueMessage = r.message.getBody(String)
        r.outcome = 'queued'
        return r
    }

    /** A Data Store entry as PollInboundShipment's Select hands it to GetInboundShipment (synth), written hoursAgo hours ago. */
    static String entry(String vbeln, String shipmentId, long hoursAgo = 0) {
        def f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'")
        f.setTimeZone(TimeZone.getTimeZone('UTC'))
        def ts = f.format(new Date(System.currentTimeMillis() - hoursAgo * 3600_000L))
        return "<?xml version='1.0' encoding='UTF-8'?><messages><message id=\"${vbeln}\"><InboundShipmentEntry><vbeln>${vbeln}</vbeln><shipmentId>${shipmentId}</shipmentId><timestamp>${ts}</timestamp></InboundShipmentEntry></message></messages>".toString()
    }

    /** Local process Notify Alert: Build Mail, Send?; Flow 9 also Select Note, Check Note, Already notified?. */
    static void notify(FlowResult r, String flow, boolean noteExists = false) {
        def m = r.message
        step(r, flow, 'buildAlertMail.groovy', 'buildAlertMail')
        if (decide(r, flow, 'Send?') != 'Yes') return
        if (flow == 'get') {
            if (noteExists) m.setHeader('SAP_DataStoreEntryCreatedAt', '2026-11-23T00:00:00Z')
            step(r, flow, 'buildAlertMail.groovy', 'checkNote')
            def dup = decide(r, flow, 'Already notified?') == 'Yes'
            m.getHeaders().remove('SAP_DataStoreEntryCreatedAt')
            if (dup) return
        }
        r.email = [to: m.getHeader('CamelMailTo'), from: m.getHeader('CamelMailFrom'), subject: m.getHeader('CamelEmailSubject'), body: m.getBody(String)]
    }
}
