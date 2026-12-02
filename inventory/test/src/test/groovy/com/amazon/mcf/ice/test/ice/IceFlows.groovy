package com.amazon.mcf.ice.test.ice

import com.amazon.mcf.ice.test.FlowResult
import com.amazon.mcf.ice.test.MessageLogRecorder
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.ITApiFactory
import com.sap.it.api.mapping.ValueMappingApi
import groovy.xml.XmlSlurper

import static com.amazon.mcf.ice.test.TestSupport.*

/**
 * Drives the ICE flows offline, as IsnFlows does for ISN: the REAL scripts in the step order of the .iflw (print it with
 * tools/iflw_steps.py), the adapter calls replaced by stand-ins, the routers decided by their own conditions in the .iflw.
 *
 *   process(event, opts)   R3 "Receive Inventory Change Event from Amazon MCF To ECC"
 *   queue(event, opts)     R2 "Read Inventory Change Events from Message Queue" (retry router, DLQ), calling R3
 *   receive(event, opts)   R1 "Receive Inventory Change Events via SQS"
 *   R4 only relays to R3 and has no script; IflowWiringTest and ReadIceFromQueueTest check its settings.
 *
 * The Set Title Content Modifiers are run from the .iflw and the Log steps by the collection's own logMessage.groovy (script-collection/,
 * the copy of the tenant collection export), so the attachments (ICEIncoming, GoodsMovementRequest, GoodsMovementResponse, ICERejected) are recorded
 * as on the tenant. The attachments the scripts write themselves (ICEDuplicateCheck, ICEMappingResult) are recorded too: r.log.attachment('title').
 *
 * Stand-ins (opts):
 *   dedup   { String key -> entry text, or null }  the Data Store Get on ICE_DEDUP. A hit replaces the body with the entry and (headers) adds the
 *                                                   timestamp headers the tenant leaves. opts.headers sets other headers after the Get.
 *   rfc     { String request -> response text, or throw }   BAPI_GOODSMVT_CREATE. Default: the recorded response of ice-01.
 *   vm      the Value Mapping: null = the tenant's table (shipped table with the row the tenant changed), 'shipped' = the shipped table,
 *           'none' = the API is not available (ITApiFactory returns null), 'error' = every lookup throws, or a ValueMappingApi.
 *   parameters  overrides of parameters.prop values, as on the Configure tab.
 *
 * outcome: posted | duplicate (rejected by an exception, no SAP call) | nothing-to-post (no item mapped, or an empty body) | parked | error
 *          (Error End; R2 retries, then parks in its DLQ)
 */
class IceFlows {

    static final String PROCESS = 'process'

    /** Data Store Get headers on a miss and on a hit, as listed by the recorded ICEDuplicateCheck attachments (ice-01, ice-03, ice-04: miss; ice-02: hit). Only the names are recorded. */
    static Map<String, String> missHeaders(String applicationId = 'TG60') {
        [functionName: 'checkDuplicate', SAP_ApplicationID: applicationId, SAP_DataStoreEntryFound: '(value not recorded)', SAP_MessageProcessingLogID: 'test',
         SAP_MplCorrelationId: 'test', SAP_PregeneratedMplId: 'test', SapDataStoreId: 'test', sapFunctionName: 'checkDuplicate',
         scriptFile: 'checkDuplicate.groovy', scriptFileType: 'groovy']
    }

    static Map<String, String> hitHeaders(String applicationId = 'TG60') {
        missHeaders(applicationId) + [SAP_DataStoreCreatedAt: '2026-11-25T03:36:29', SAP_DataStoreExpiresAt: '2026-12-02T03:36:29']
    }

    static final String EVENT = 'ice/process/actual_ice-01_incoming_event.json'               // happy path, SKU TG60, material document 4900000121
    static final String RESPONSE = 'ice/process/actual_ice-01_goods_movement_response.xml'
    static final String ENTRY = 'ice/process/synth_ice-02_dedup_entry.json'                      // the entry the happy-path run writes (derived; see SOURCES_SYNTH.md)

    // ------------------------------------------------------------------------------------------------ the Value Mapping stand-in

    /** The shipped Value Mapping artifact as a lookup table: source value -> [MOVE_TYPE:, MOVE_REAS:]. */
    static Map<String, Map<String, String>> shippedTable() {
        def table = [:].withDefault { [:] }
        def doc = new XmlSlurper().parse(new File(System.getProperty('valuemapping.file')))
        doc.group.each { g ->
            def entries = g.entry.collect { [agency: it.agency.text(), schema: it.schema.text(), value: it.value.text()] }
            def src = entries.find { it.agency == 'AmazonICE' }, tgt = entries.find { it.agency == 'SAP' }
            table[src.value][tgt.schema] = tgt.value
        }
        return table
    }

    /** The table the tenant held for the recorded runs: the shipped one, with FOUND|FC_PROCESS|FC|DEFECTIVE|+ giving MOVE_TYPE 322 and no MOVE_REAS. */
    static Map<String, Map<String, String>> tenantTable() {
        def t = shippedTable()
        t['FOUND|FC_PROCESS|FC|DEFECTIVE|+'] = [MOVE_TYPE: '322']
        return t
    }

    static ValueMappingApi api(Map<String, Map<String, String>> table) {
        return [getMappedValue: { String sa, String si, String sv, String ta, String ti ->
            assert sa == 'AmazonICE' && ta == 'SAP' : "lookup with agencies ${sa}/${ta}"
            assert si == 'ICE_' + ti : "lookup ${si} -> ${ti}"
            table.containsKey(sv) ? table[sv][ti] : null
        }] as ValueMappingApi
    }

    private static ValueMappingApi vmFor(Object vm) {
        if (vm == null) return api(tenantTable())
        if (vm == 'shipped') return api(shippedTable())
        if (vm == 'none') return null
        if (vm == 'error') return [getMappedValue: { String a, String b, String c, String d, String e -> throw new RuntimeException('Value Mapping not deployed') }] as ValueMappingApi
        return (ValueMappingApi) vm
    }

    // ------------------------------------------------------------------------------------------------ steps

    private static void step(FlowResult r, String file, String function) { run('ice', PROCESS, file, function, r.message, r.log) }

    private static String decide(FlowResult r, String router) {
        def b = route('ice', PROCESS, router, r.message)
        r.branches << "${router} -> ${b}".toString()
        return b
    }

    /** A Set Title Content Modifier, then the Log step of the script collection (logMessage.groovy: attaches the body under the property title). */
    private static void logStep(FlowResult r, String titleStep) {
        initialParameters('ice', PROCESS, r.message, [:], titleStep)
        def binding = new Binding()
        binding.setVariable('messageLogFactory', r.log)
        new GroovyShell(IceFlows.classLoader, binding).parse(new File(System.getProperty('collection.dir'), 'logMessage.groovy'))
            .invokeMethod('processData', r.message)
    }

    /** One run of R3 for one event body. */
    static FlowResult process(String event, Map opts = [:]) {
        def r = new FlowResult(message: message(event))
        def m = r.message
        def dedup = (opts.dedup ?: { String key -> null }) as Closure
        def rfc = (opts.rfc ?: { String req -> sample(RESPONSE) }) as Closure
        initialParameters('ice', PROCESS, m, (opts.parameters ?: [:]) as Map, 'Set ICE Config')
        ITApiFactory.valueMapping = vmFor(opts.vm)
        try {
            logStep(r, 'Set Title Incoming')                                                     // Set Title Incoming > Log ICEIncoming
            step(r, 'computeDedupKey.groovy', 'computeDedupKey')                                 // Compute Dedup Key
            def entry = dedup(m.getProperty('ICE_DedupKey').toString())                          // Dedup Select (Data Store Get)
            (entry != null ? hitHeaders() : missHeaders()).each { k, v -> if (k != 'SAP_ApplicationID') m.setHeader(k as String, v) }   // the headers the tenant leaves after the Get (names recorded; SAP_ApplicationID is the one computeDedupKey set)
            (opts.headers ?: [:]).each { k, v -> m.setHeader(k as String, v) }
            if (entry != null) m.setBody(entry)                                                  // a hit returns the stored entry as the body
            step(r, 'checkDuplicate.groovy', 'checkDuplicate')                                   // Check Duplicate (throws for a duplicate)
            if (decide(r, 'Already Processed?') == 'Duplicate') { r.outcome = 'duplicate'; return r }
            step(r, 'transformInventoryChange.groovy', 'processInventoryChange')                 // Transform To BAPI
            if (decide(r, 'Any Mapped Items?') == 'Skip') { r.outcome = 'nothing-to-post'; return r }
            logStep(r, 'Set Title Request')                                                      // Log GoodsMovementRequest
            r.sapWrites << m.getBody(String)
            m.setBody(rfc(m.getBody(String)))                                                    // Post BAPI_GOODSMVT_CREATE (RFC receiver)
            logStep(r, 'Set Title Response')                                                     // Log GoodsMovementResponse
            step(r, 'checkBapiReturn.groovy', 'checkBapiReturn')                                 // Check BAPI Return
            if (decide(r, 'Posted?') != 'Posted') return park(r)
            r.dataStoreEntry = m.getBody(String)                                                 // Write Dedup Key
            r.outcome = 'posted'
        } catch (Throwable t) {
            r.error = t                                                                          // Error Start > Log Exception > Error End
            r.outcome = (t.message ?: '').startsWith('Duplicate event rejected') ? 'duplicate' : 'error'
        } finally {
            ITApiFactory.valueMapping = null
        }
        return r
    }

    /** Park In DLQ: the "Prepare DLQ Message" Content Modifier (headers from its rows, body = ICE_OriginalBody), Set Title Rejected, Log ICERejected, Send to DLQ. */
    private static FlowResult park(FlowResult r) {
        def m = r.message
        def cm = contentModifier('ice', PROCESS, 'Prepare DLQ Message')
        allRows(cm.headerTable).each { row ->
            def v = row.Value.replaceAll(/\$\{property\.([^}]+)\}/) { all, n -> m.getProperty(n)?.toString() ?: '' }
            m.setHeader(row.Name, v)
        }
        m.setBody(m.getProperty('ICE_OriginalBody').toString())
        logStep(r, 'Set Title Rejected')                                                         // Log ICERejected
        r.dlq = [headers: new LinkedHashMap(m.getHeaders()), body: m.getBody(String)]            // Send to DLQ (JMS receiver)
        r.outcome = 'parked'
        return r
    }

    /**
     * R2: one JMS message in. The flow sets title and enableLogging, sets the Monitor reference (SAP_ApplicationID), calls R3 over ProcessDirect and, on an
     * error from R3, runs Classify Error and "Call standard retry handling": the route Duplicate (a duplicate rejected by R3) sets the status
     * "Duplicate Rejected" and ends; above the retry count the status is "Max Retries Exceeded" and the message goes to the DLQ; else "Automatic Retry"
     * and Error End (the JMS sender redelivers). The Log steps are not run.
     *
     * opts: retries (the value of SAPJMSRetries the JMS sender sets; default 0), r3 { Message -> void, may throw } (default: the real R3 through process(),
     *       an error thrown as its exception), parameters, and the R3 options in r3opts.
     * outcome: delivered | retry | dlq | duplicate-rejected. The DLQ body is the event as R2 read it. Which body R2 holds after R3 failed halfway is not
     * recorded; this driver assumes the body R2 received.
     */
    static FlowResult queue(String body, Map opts = [:]) {
        def r = new FlowResult(message: message(body))
        def m = r.message
        m.setHeader('SAPJMSRetries', (opts.retries ?: 0).toString())
        initialParameters('ice', 'queue', m, (opts.parameters ?: [:]) as Map)
        run('ice', 'queue', 'setMonitorReference.groovy', 'setMonitorReference', m, r.log)           // Set Monitor Reference
        def r3 = (opts.r3 ?: { Message x ->
            def res = process(x.getBody(String), (opts.r3opts ?: [:]) as Map)
            r.r3 = res
            if (res.error) throw res.error                                                       // an error or a rejected duplicate goes back to R2
        }) as Closure
        try {
            r3(m)
            r.outcome = 'delivered'
        } catch (Throwable t) {
            r.error = t                                                                          // Error Start 1 > Log Exception > Classify Error > retry handling
            m.setProperty('CamelExceptionCaught', t)
            run('ice', 'queue', 'classifyError.groovy', 'classifyError', m, r.log)               // sets ICE_Duplicate
            def b = route('ice', 'queue', 'Max # of retries reached?', m, (opts.parameters ?: [:]) as Map)
            r.branches << "Max # of retries reached? -> ${b}".toString()
            def which = b.startsWith('Duplicate') ? 'Duplicate' : b.startsWith('Yes') ? 'Yes' : 'No'
            def cm = contentModifierAfter('ice', 'queue', 'Max # of retries reached?', which)
            allRows(cm.propertyTable).each { row -> m.setProperty(row.Name, row.Value) }          // Set custom status
            if (which == 'Duplicate') {
                r.outcome = 'duplicate-rejected'                                                   // End: the message is consumed
            } else if (which == 'Yes') {
                r.dlq = [headers: new LinkedHashMap(m.getHeaders()), body: body]                   // Send to DLQ (JMS receiver), then End
                r.outcome = 'dlq'
            } else {
                r.outcome = 'retry'                                                                // Error End: the JMS sender redelivers
            }
        }
        return r
    }

    /** R1: one SQS message in; Set Initial Parameters, Set Monitor Reference, then the body goes on to the JMS queue unchanged. */
    static FlowResult receive(String body, Map opts = [:]) {
        def r = new FlowResult(message: message(body))
        initialParameters('ice', 'receive', r.message, (opts.parameters ?: [:]) as Map)
        run('ice', 'receive', 'setMonitorReference.groovy', 'setMonitorReference', r.message, r.log)
        r.queueMessage = r.message.getBody(String)                                                // Send to the JMS queue
        r.outcome = 'queued'
        return r
    }
}
