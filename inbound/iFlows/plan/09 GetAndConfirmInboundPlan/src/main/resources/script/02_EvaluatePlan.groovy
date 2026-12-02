/*
 * Flow 5 — PollInboundPlan
 * Step 2c: evaluate the getInboundPlan response. Source: design Appendix D.1 + D.2.
 * operation.status gated FIRST (COMPLETE before reading status/violations); CRITICAL is the only
 * blocker. Builds the per-line map (externalReferenceId=PO_ITEM -> Amazon line id) for the
 * writeback, the single header-level amazonReferenceId (-> REF_1), and the F16 summary.
 * Sets planOutcome: SUCCESS | CONSTRAINT | CLOSED | NEEDS_CONFIRM | NOT_READY | OP_FAILED | TIMEOUT.
 * Also sets criticalViolations and warningViolations ('code: message' entries joined by ' | '); the notification (classifyAlert.groovy,
 * buildAlertMail.groovy) lists them.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper
import groovy.json.JsonOutput

def Message processData(Message message) {
    def plan = new JsonSlurper().parseText(message.getBody(String))
    def status     = plan.status ?: 'DRAFT'
    def opStatus   = (plan.operation?.status) ?: 'IN_PROGRESS'
    def violations = plan.constraintViolations ?: []
    def critical   = violations.findAll { it.severity == 'CRITICAL' }
    def warnings   = violations.findAll { it.severity == 'WARNING' }

    // Per-line identifiers: externalReferenceId is the SAP PO_ITEM (EBELP) echoed back by Amazon.
    def lineMap = [:]; def amazonRefId = ''
    try {
        (plan.lineItems ?: []).each { li ->
            def poItem = (li.externalReferenceId ?: '').toString()
            if (poItem) lineMap[poItem] = (li.id ?: '')
            if (!amazonRefId && li.amazonReferenceId) amazonRefId = li.amazonReferenceId
        }
    } catch(e) { }
    message.setProperty('lineItemMapJson', JsonOutput.toJson(lineMap.collect { k, v -> [poItem: k, amazonLineItemId: v] }))
    message.setProperty('amazonReferenceId', amazonRefId)

    // Max-age timeout (our bound, not Amazon's) — only when not yet terminal.
    def ageHours = (message.getProperty('planAgeHours') ?: 0) as int
    def maxAge   = (message.getProperty('maxPlanAgeHours') ?: 6) as int

    def outcome
    if (opStatus == 'IN_PROGRESS') {
        outcome = (ageHours > maxAge) ? 'TIMEOUT' : 'NOT_READY'
    } else if (opStatus == 'FAILED') {
        outcome = (ageHours > maxAge) ? 'TIMEOUT' : 'OP_FAILED'
    } else {   // COMPLETE
        if (!critical.isEmpty())        outcome = 'CONSTRAINT'
        else if (status == 'CONFIRMED') outcome = 'SUCCESS'
        else if (status == 'CLOSED')    outcome = 'CLOSED'
        else if (status == 'DRAFT')     outcome = (ageHours > maxAge) ? 'TIMEOUT' : 'NEEDS_CONFIRM'
        else                            outcome = 'NOT_READY'
    }
    message.setProperty('planOutcome', outcome)
    message.setProperty('planStatus',  status)
    message.setProperty('operationStatus', opStatus)
    message.setProperty('criticalViolations', critical.collect { "${it.code}: ${it.message}" }.join(' | '))
    message.setProperty('warningViolations', warnings.collect { "${it.code}: ${it.message}" }.join(' | '))

    // F16 summary (<=132 chars, one SAPscript line)
    def f16 = ''
    if (outcome == 'CONSTRAINT') {
        def first = critical[0]
        def prefix = critical.size() > 1 ? "${critical.size()} CONSTRAINTS; 1st " : "CONSTRAINT "
        f16 = "${prefix}${first.code}: ${first.message}"
    } else if (outcome == 'CLOSED') {
        f16 = 'ABORTED CLOSED: Amazon closed the inbound plan before confirmation'
    } else if (outcome == 'TIMEOUT') {
        f16 = "ABORTED TIMEOUT: plan not confirmed within ${maxAge}h"
    }
    if (f16.length() > 132) f16 = f16.substring(0, 132)
    message.setProperty('f16Summary', f16)
    // Status line for F16 (04_WritebackBuilder.groovy): OpStatus|DocStatus|Reason
    message.setProperty('wbOpStatus', opStatus)
    message.setProperty('wbDocStatus', status)
    message.setProperty('wbReason', f16)
    return message
}
