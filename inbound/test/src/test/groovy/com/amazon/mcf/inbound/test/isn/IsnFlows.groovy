package com.amazon.mcf.inbound.test.isn

import com.amazon.mcf.inbound.test.FlowResult
import com.sap.gateway.ip.core.customdev.util.Message

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Drives ISN flow R3 "Receive Inbound Shipment Notification from Amazon To ECC" offline, as PlanFlows and ShipmentFlows do for the other
 * features: the REAL scripts in the step order of the .iflw (printed by tools/iflw_steps.py), adapter calls replaced by stand-ins,
 * routers decided by their own conditions in the .iflw. The Set Title Content Modifiers and the Log steps are not run.
 *
 * R1 (SQS receive) and R2 (queue read, retry, DLQ) pass the notification on unchanged, so the input here is the notification body.
 *
 * Stand-ins (closures):
 *   dedup : { String key -> entry text, or null }   the Data Store Get on ISN_DEDUP; null = no entry. A hit sets a timestamp header
 *                                                      (HIT_HEADER, see below; opts.hitHeader picks another name, or null for none) and replaces the body with the entry, as the Get does.
 *           opts.headers: extra headers on the message after the Get (the tenant's real ones are TENANT_HIT_HEADERS).
 *   rfc   : { String bapi, String request -> response body, or throw }   bapi = 'BAPI_DELIVERY_GETLIST' | 'BAPI_GOODSMVT_CREATE'
 *           defaults: the recorded isn-01 (happy path) responses
 *
 * outcome: posted | duplicate (rejected by an exception, no SAP call) | ignored | nothing-to-post | parked | error (Error End; R2 retries, then parks in its DLQ)
 */
class IsnFlows {

    /**
     * Name of the Data Store timestamp header the stand-in sets on a hit. checkDuplicate looks for several names because the exact one was
     * never recorded (the Trace Headers tab of the Dedup Select step was not pasted). This is one of its candidates, chosen by the harness.
     */
    static final String HIT_HEADER = 'SAP_DataStoreGeneratedEntryTimestamp'

    /** The headers on the message after the Data Store Get on the tenant, as listed by the recorded ISNDuplicateCheck attachment of the duplicate run (isn-03); the values are made up, only the names are recorded. */
    static final Map<String, String> TENANT_HIT_HEADERS = [
        functionName: 'checkDuplicate', SAP_ApplicationID: '0080018971', SAP_DataStoreCreatedAt: '2026-11-24T09:36:29', SAP_DataStoreEntryFound: 'true', SAP_DataStoreExpiresAt: '2026-12-01T09:36:29',
        SAP_MessageProcessingLogID: 'test', SAP_MplCorrelationId: 'test', SAP_PregeneratedMplId: 'test', SapDataStoreId: '3VRI64BOTNYDLM5PWMON',
        sapFunctionName: 'checkDuplicate', scriptFile: 'checkDuplicate.groovy', scriptFileType: 'groovy']

    /** The headers on the message after a Get that found no entry, as listed by the recorded ISNDuplicateCheck attachments of the happy-path and the rejected run (isn-01, isn-02). SAP_DataStoreEntryFound is present on a miss too; its value is not recorded. */
    static final Map<String, String> TENANT_MISS_HEADERS = [
        functionName: 'checkDuplicate', SAP_ApplicationID: '0080018967', SAP_DataStoreEntryFound: '(value not recorded)', SAP_MessageProcessingLogID: 'test', SAP_MplCorrelationId: 'test',
        SAP_PregeneratedMplId: 'test', SapDataStoreId: 'T32H6Z4SJTTGIARNNEBK', sapFunctionName: 'checkDuplicate', scriptFile: 'checkDuplicate.groovy', scriptFileType: 'groovy']

    // happy path (isn-01): delivery 0080018967 on STO 4500022882, material document 5000001841
    static final String DELIVERY_RESPONSE = 'isn/process/actual_isn-01_delivery_response.xml'
    static final String GR_RESPONSE = 'isn/process/actual_isn-01_goods_receipt_response.xml'
    // rejected run (isn-02): delivery 0080018971 on STO 4500022890; the GETLIST reads are those of the 014 run of the same delivery (the rejected run's own were not pasted)
    static final String REJECTED_DELIVERY_RESPONSE = 'isn/process/actual_isn-02_delivery_response.xml'
    static final String REJECTED_GR_RESPONSE = 'isn/process/actual_isn-02_goods_receipt_response_rejected.xml'
    // duplicate (isn-03): the first run of notification ...ad45014 posted material document 5000001840
    static final String FIRST_RUN_GR_RESPONSE = 'isn/process/actual_isn-03_first_run_goods_receipt_response.xml'

    private static final String F = 'process'

    private static void step(FlowResult r, String file, String function) { run('isn', F, file, function, r.message, r.log) }

    private static String decide(FlowResult r, String router) {
        def b = route('isn', F, router, r.message)
        r.branches << "${router} -> ${b}".toString()
        return b
    }

    /** One run of R3 for one notification body. opts: dedup, rfc, parameters (overrides of parameters.prop values). */
    static FlowResult process(String notification, Map opts = [:]) {
        def r = new FlowResult(message: message(notification))
        def m = r.message
        def dedup = (opts.dedup ?: { String key -> null }) as Closure
        def mail = (opts.mail ?: { Map x -> }) as Closure                                       // Send Mail (Mail receiver); may throw
        def rfc = (opts.rfc ?: { String bapi, String req -> bapi == 'BAPI_DELIVERY_GETLIST' ? sample(DELIVERY_RESPONSE) : sample(GR_RESPONSE) }) as Closure
        initialParameters('isn', F, m, (opts.parameters ?: [:]) as Map, 'Set ISN Config')
        try {
            step(r, 'computeDedupKey.groovy', 'computeDedupKey')                                // Compute Dedup Key
            def entry = dedup(m.getProperty('ISN_DedupKey').toString())                          // Dedup Select (Data Store Get)
            (opts.headers ?: [:]).each { k, v -> m.setHeader(k as String, v) }                   // headers the Get leaves on the message (opts.headers)
            if (entry != null) {
                if (opts.containsKey('hitHeader') ? opts.hitHeader : HIT_HEADER) m.setHeader((opts.containsKey('hitHeader') ? opts.hitHeader : HIT_HEADER) as String, '2026-11-24T10:00:00.000Z')
                m.setBody(entry)
            }
            step(r, 'checkDuplicate.groovy', 'checkDuplicate')                                   // Check Duplicate
            if (decide(r, 'Already Processed?') == 'Duplicate') { r.outcome = 'duplicate'; return r }
            step(r, 'parseNotification.groovy', 'parseNotification')                             // Parse Notification
            if (decide(r, 'Relevant?') == 'Ignored') { r.outcome = 'ignored'; return r }
            step(r, 'buildDeliveryRequest.groovy', 'buildDeliveryRequest')                       // Build GetList Request
            r.sapReads << [table: 'BAPI_DELIVERY_GETLIST', request: m.getBody(String)]
            m.setBody(rfc('BAPI_DELIVERY_GETLIST', m.getBody(String)))                           // Get Delivery (RFC receiver)
            step(r, 'parseDelivery.groovy', 'parseDelivery')                                     // Parse Delivery
            if (decide(r, 'Delivery Found?') == 'Rejected') return park(r, mail)
            step(r, 'buildGoodsReceipt.groovy', 'buildGoodsReceipt')                             // Build GR BAPI
            def post = decide(r, 'Anything To Post?')
            if (post == 'Rejected') return park(r, mail)
            if (post != 'Post') { r.outcome = 'nothing-to-post'; return r }
            r.sapWrites << m.getBody(String)
            m.setBody(rfc('BAPI_GOODSMVT_CREATE', m.getBody(String)))                            // Post BAPI_GOODSMVT_CREATE (RFC receiver)
            step(r, 'checkBapiReturn.groovy', 'checkBapiReturn')                                 // Check BAPI Return
            if (decide(r, 'Posted?') != 'Posted') return park(r, mail)
            r.dataStoreEntry = m.getBody(String)                                                 // Write Dedup Key
            r.outcome = 'posted'
        } catch (Throwable t) {
            r.error = t                                                                          // Error Start > Log Exception > Error End
            r.outcome = (t.message ?: '').startsWith('Duplicate notification rejected') ? 'duplicate' : 'error'   // a duplicate is rejected by an exception from checkDuplicate
        }
        return r
    }

    /**
     * R2 "Read Inbound Shipment Notifications from Message Queue": one JMS message in. The flow sets title and enableLogging, calls R3 over
     * ProcessDirect, and on an error from R3 runs "Call standard retry handling": if the header SAPJMSRetries is above the retry count
     * the status is "Max Retries Exceeded" and the message goes to the DLQ, else the status is "Automatic Retry" and the flow ends in Error End
     * (the JMS sender redelivers). The Log steps (script collection) are not run.
     *
     * opts: retries (the value of SAPJMSRetries the JMS sender sets; default 0), r3 { Message -> void, may throw } (default: the real R3 through
     *       process(), an 'error' outcome thrown as its exception), parameters.
     * outcome: delivered | retry | dlq | duplicate-rejected (R3 rejected a duplicate with an error: no retry, no DLQ). The DLQ body is the notification as R2 read it. Which body R2 holds after R3 failed halfway
     * (R3 sets the body to its RFC requests before the SAP calls) is not recorded; this driver assumes the body R2 received.
     */
    static FlowResult queue(String body, Map opts = [:]) {
        def r = new FlowResult(message: message(body))
        def m = r.message
        m.setHeader('SAPJMSRetries', (opts.retries ?: 0).toString())
        initialParameters('isn', 'queue', m, (opts.parameters ?: [:]) as Map)
        run('isn', 'queue', 'setMonitorReference.groovy', 'setMonitorReference', m, r.log)           // Set Monitor Reference (header SAP_ApplicationID)
        def r3 = (opts.r3 ?: { Message x ->
            def res = process(x.getBody(String))
            r.r3 = res
            if (res.error) throw res.error                                                       // an error or a rejected duplicate goes back to R2
        }) as Closure
        try {
            r3(m)
            r.outcome = 'delivered'
        } catch (Throwable t) {
            r.error = t                                                                          // Error Start 1 > Log Exception > Call standard retry handling
            m.setProperty('CamelExceptionCaught', t)
            run('isn', 'queue', 'classifyError.groovy', 'classifyError', m, r.log)               // Classify Error (script of Exception Subprocess 1): sets ISN_Duplicate
            def b = route('isn', 'queue', 'Max # of retries reached?', m, (opts.parameters ?: [:]) as Map)
            r.branches << "Max # of retries reached? -> ${b}".toString()
            def which = b.startsWith('Duplicate') ? 'Duplicate' : b.startsWith('Yes') ? 'Yes' : 'No'
            def cm = contentModifierAfter('isn', 'queue', 'Max # of retries reached?', which)
            allRows(cm.propertyTable).each { row -> m.setProperty(row.Name, row.Value) }          // Set custom status
            if (which == 'Duplicate') {
                r.outcome = 'duplicate-rejected'                                                   // End: the message is consumed; Log Exception keeps the error text
            } else if (which == 'Yes') {
                r.dlq = [headers: new LinkedHashMap(m.getHeaders()), body: body]                   // Send to DLQ (JMS receiver), then End
                r.outcome = 'dlq'
            } else {
                r.outcome = 'retry'                                                                // Error End: the JMS sender redelivers
            }
        }
        return r
    }

    /** R1 "Receive Inbound Shipment Notifications via SQS": one SQS message in; Set Initial Parameters, Set Monitor Reference, then the body goes on to the JMS queue unchanged. */
    static FlowResult receive(String body, Map opts = [:]) {
        def r = new FlowResult(message: message(body))
        initialParameters('isn', 'receive', r.message, (opts.parameters ?: [:]) as Map)
        run('isn', 'receive', 'setMonitorReference.groovy', 'setMonitorReference', r.message, r.log)
        r.queueMessage = r.message.getBody(String)                                                // Send to the JMS queue
        r.outcome = 'queued'
        return r
    }

    /** Park In DLQ: the "Prepare DLQ Message" Content Modifier of the flow (headers from its rows, body = ISN_OriginalBody) and the JMS send. */
    private static FlowResult park(FlowResult r, Closure mail) {
        def m = r.message
        def cm = contentModifier('isn', F, 'Prepare DLQ Message')
        allRows(cm.headerTable).each { row ->
            def v = row.Value.replaceAll(/\$\{property\.([^}]+)\}/) { all, n -> m.getProperty(n)?.toString() ?: '' }
            m.setHeader(row.Name, v)
        }
        m.setBody(m.getProperty('ISN_OriginalBody').toString())
        r.dlq = [headers: new LinkedHashMap(m.getHeaders()), body: m.getBody(String)]                  // Send to DLQ (JMS receiver)
        // Notify Alert (local process): Build Mail -> Send? -> Send Mail -> End. Its Exception Subprocess ends normally,
        // so a mail problem never stops the caller: the message stays parked and the run goes on.
        try {
            run('isn', F, 'buildAlertMail.groovy', 'buildAlertMail', m, r.log)
            if (decide(r, 'Send?') == 'Yes') {
                def sent = [to: m.getHeader('CamelMailTo'), from: m.getHeader('CamelMailFrom'), subject: m.getHeader('CamelEmailSubject'), body: m.getBody(String)]
                mail(sent)
                r.email = sent
            }
        } catch (Throwable t) {
            r.mailError = t
        }
        r.outcome = 'parked'
        return r
    }
}
