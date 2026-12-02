/*
 * Inbound Shipment error handling: classification (design Appendix H.1, R-ERROR).
 * The same file is a flow script in Flows 4, 5 and 8. Each step calls one function:
 *   classifyError        Flow 4, Exception Subprocess, after Log Exception
 *   classifyFinalFailure Flow 8, Exception Subprocess, after Log Exception
 *   classifyOutcome      Flow 5, terminal outcome, after the SAP writeback
 *   classifyReadError    Flow 5, per-shipment Exception Subprocess, after Log Exception
 *
 * Classes: F = functional (a person fixes the data in SAP), T = technical (support fixes it),
 *          R = retried (a transient condition; the queue delivers the message again).
 * Parameters read as properties (Set Initial Parameters): classByHttpStatus, classByErrorCode, shipmentDlqClasses, maxShipmentAgeHours.
 * Property written for the steps that follow:
 *   alertType    F | T | I (information) | R (retry, nothing to report yet) | NONE
 *   errorClass   the class the rules gave (F, T or R); the DLQ rule tests this one
 *   retryError   'true' = R before the last attempt: end with Error End, write nothing, notify nothing
 *   parkInDlq    'true' = the class is in shipmentDlqClasses and the failure is final
 *   errorText, errorCode, httpStatus, amazonMessage, unclassified, attempts
 *   alertDedupId Flow 5: vbeln_shipmentId_code_entryTimestamp (outcome or error code; the timestamp of the Data Store entry, new for every
 *                submission), the id of the Data Store note that keeps each case to one email; only letters, digits, '_', '-' and '.'
 *                (any other character becomes '_')
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }
String h(Message m, String k) { (m.getHeader(k, String) ?: '').toString().trim() }

/** 'a:F,b:T' -> [a:'F', b:'T']. An entry that cannot be read is skipped (the next rule applies). */
Map parseMap(String raw) {
    def out = [:]
    (raw ?: '').split(',').each { e ->
        def kv = e.split(':', 2)
        if (kv.length == 2 && kv[0].trim() && (kv[1].trim().toUpperCase() in ['F', 'T', 'R'])) out[kv[0].trim()] = kv[1].trim().toUpperCase()
        else if (e.trim()) println("classifyAlert: skipped unreadable entry '${e.trim()}'")
    }
    out
}

/** The HTTP status, the Amazon error code and message of an exception. The status and body come from the HTTP exception
 *  (getStatusCode / getResponseBody) when the exception or one of its causes has them, else from the message text. */
Map errorFacts(Throwable ex) {
    String status = '', body = '', detail = ''
    if (ex != null) {
        detail = (ex.getMessage() ?: ex.getClass().getSimpleName()).toString().replaceAll(/\s+/, ' ').trim()
        Throwable t = ex
        for (int i = 0; t != null && i < 8; i++) {
            try {
                if (!status && t.metaClass.respondsTo(t, 'getStatusCode')) status = t.getStatusCode().toString()
                if (!body && t.metaClass.respondsTo(t, 'getResponseBody')) body = (t.getResponseBody() ?: '').toString()
            } catch (ignored) { }
            t = (t.getCause() != t) ? t.getCause() : null
        }
        if (!status) {
            def mt = (detail =~ /(?i)status\s*code:?\s*(\d{3})/)
            if (mt.find()) status = mt.group(1)
        }
    }
    String code = '', amazonMessage = ''
    if (body.trim().startsWith('{')) {
        try {
            def e = new JsonSlurper().parseText(body).errors
            if (e instanceof List && !e.isEmpty()) { code = (e[0].code ?: '').toString(); amazonMessage = (e[0].message ?: '').toString() }
        } catch (ignored) { }
    }
    [status: status, code: code, amazonMessage: amazonMessage, detail: detail]
}

/** The id of the Data Store note: vbeln_shipmentId_code_entryTimestamp, restricted to characters a Data Store entry id is safe with.
 *  The timestamp of the Data Store entry is new for every submission (a REPROCESS writes a new entry on the same shipment id), so a later
 *  submission that ends the same way is notified again, while repeats of one submission are not. */
String dedupId(String vbeln, String shipmentId, String code, String entryTimestamp) {
    [vbeln, shipmentId, code, entryTimestamp].findAll { it }.collect { it.replaceAll(/[^A-Za-z0-9_.-]/, '_') }.join('_')
}

/** F, T or R from the code map, then the status map; null when nothing matches. */
String classOf(Message m, Map f) {
    def byCode = parseMap(p(m, 'classByErrorCode')), byStatus = parseMap(p(m, 'classByHttpStatus'))
    (f.code && byCode[f.code]) ? byCode[f.code] : (f.status && byStatus[f.status]) ? byStatus[f.status] : null
}

void setFacts(Message m, Map f) {
    m.setProperty('errorText', f.detail)
    m.setProperty('errorCode', f.code)
    m.setProperty('httpStatus', f.status)
    m.setProperty('amazonMessage', f.amazonMessage)
    int retries = 0
    try { retries = h(m, 'SAPJMSRetries') ? (h(m, 'SAPJMSRetries') as int) : 0 } catch (ignored) { }
    m.setProperty('attempts', retries + 1)
}

/** Flow 4. A missing finalAttempt header counts as the last attempt, so a failure is reported and never retried without end. */
def Message classifyError(Message message) {
    def f = errorFacts((Throwable) message.getProperty('CamelExceptionCaught'))
    setFacts(message, f)
    String cls
    boolean unclassified = false
    if (p(message, 'validationError') == 'true') cls = 'F'      // raised by the flow's own validation (IDoc parse, facility, unit maps, 0001/0003 state)
    else { cls = classOf(message, f); if (!cls) { cls = 'R'; unclassified = true } }
    boolean last = h(message, 'finalAttempt') != 'false'
    boolean retry = (cls == 'R' && !last)
    def dlq = p(message, 'shipmentDlqClasses').split(',').collect { it.trim().toUpperCase() }
    message.setProperty('errorClass', cls)
    message.setProperty('alertType', retry ? 'R' : (cls == 'R' ? 'T' : cls))   // R on the last attempt is reported as T
    message.setProperty('retryError', retry ? 'true' : 'false')
    message.setProperty('parkInDlq', (!retry && dlq.contains(cls)) ? 'true' : 'false')   // tests the class the rules gave
    message.setProperty('unclassified', unclassified ? 'true' : 'false')
    return message
}

/** Flow 8. Reached only when Flow 4 could not finish (for example the FAILURE write failed). Always a technical notice. */
def Message classifyFinalFailure(Message message) {
    def f = errorFacts((Throwable) message.getProperty('CamelExceptionCaught'))
    setFacts(message, f)
    message.setProperty('errorClass', 'T')
    message.setProperty('alertType', 'T')
    message.setProperty('wbReason', 'Not written to SAP: ' + f.detail)
    return message
}

/** Flow 5. The class of a terminal outcome: CONSTRAINT is F, OP_FAILED and TIMEOUT are T, COMPLETE with warnings is an information notice. */
def Message classifyOutcome(Message message) {
    String outcome = p(message, 'shipmentOutcome')
    String type = 'NONE'
    if (outcome == 'CONSTRAINT') type = 'F'
    else if (outcome in ['OP_FAILED', 'TIMEOUT']) type = 'T'
    else if (outcome == 'COMPLETE' && p(message, 'warningViolations')) type = 'I'
    message.setProperty('alertType', type)
    message.setProperty('alertOutcome', outcome)
    message.setProperty('alertDedupId', dedupId(p(message, 'vbeln'), p(message, 'shipmentId'), outcome, p(message, 'entryTimestamp')))
    return message
}

/** Flow 5. A shipment that cannot be read. F and T notify once per case. R is silent until the entry is older than maxShipmentAgeHours, then it is T. */
def Message classifyReadError(Message message) {
    def f = errorFacts((Throwable) message.getProperty('CamelExceptionCaught'))
    setFacts(message, f)
    String cls = classOf(message, f)
    boolean unclassified = (cls == null)
    if (unclassified) cls = 'R'
    int age = 0, max = 6
    try { age = p(message, 'ageHours', '0') as int; max = p(message, 'maxShipmentAgeHours', '6') as int } catch (ignored) { }
    message.setProperty('errorClass', cls)
    message.setProperty('alertType', cls == 'R' ? (age > max ? 'T' : 'NONE') : cls)
    message.setProperty('unclassified', unclassified ? 'true' : 'false')
    String code = f.code ?: (f.status ? 'HTTP' + f.status : 'ERROR')
    message.setProperty('alertDedupId', dedupId(p(message, 'vbeln'), p(message, 'shipmentId'), code, p(message, 'entryTimestamp')))
    message.setProperty('wbReason', 'Shipment could not be read: ' + f.detail)
    return message
}
