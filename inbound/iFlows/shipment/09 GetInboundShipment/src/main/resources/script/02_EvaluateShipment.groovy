/*
 * Flow 5 — PollInboundShipment
 * Evaluate the getInboundShipment response (design Appendix D.1). operation.status is read first;
 * constraintViolations[] are trusted only once the operation is COMPLETE.
 *   NOT_READY  IN_PROGRESS and younger than {{maxShipmentAgeHours}}       -> no write, entry kept
 *   TIMEOUT    IN_PROGRESS and older                                       -> FAILURE
 *   OP_FAILED  FAILED                                                      -> FAILURE
 *   CONSTRAINT COMPLETE with a CRITICAL violation                          -> FAILURE
 *   COMPLETE   COMPLETE, no CRITICAL (warnings go to the reason)           -> COMPLETE
 * Sets shipmentOutcome, wbAction, wbOpStatus, wbDocStatus (as returned), wbReason, and criticalViolations / warningViolations
 * (one text per violation, joined by ' | ') for the notification.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message processData(Message message) {
    def s      = new JsonSlurper().parseText(message.getBody(String))
    def opSt   = (s.operation?.status ?: '').toString()
    def status = (s.status ?: '').toString()
    def vs     = (s.constraintViolations ?: []) as List
    def ageH   = (message.getProperty('ageHours') ?: 0) as long
    def maxH   = ((message.getProperty('maxShipmentAgeHours') ?: '6').toString().trim() ?: '6') as long
    def crit   = vs.findAll { it.severity == 'CRITICAL' }
    def warn   = vs.findAll { it.severity == 'WARNING' }

    def outcome, action = '', reason = ''
    if (opSt == 'IN_PROGRESS' && ageH < maxH) { outcome = 'NOT_READY' }
    else if (opSt == 'IN_PROGRESS')           { outcome = 'TIMEOUT';    action = 'FAILURE'
                                                reason  = "Timed out: operation not complete within ${maxH}h" }
    else if (opSt == 'FAILED')                { outcome = 'OP_FAILED';  action = 'FAILURE'
                                                reason  = 'Amazon operation failed' }
    else if (opSt == 'COMPLETE' && crit)      { outcome = 'CONSTRAINT'; action = 'FAILURE'
                                                reason  = summary(crit + warn) }
    else if (opSt == 'COMPLETE')              { outcome = 'COMPLETE';   action = 'COMPLETE'
                                                reason  = warn ? summary(warn) : '' }
    else                                      { outcome = 'NOT_READY' }

    message.setProperty('shipmentOutcome', outcome)
    message.setProperty('wbAction',    action)
    message.setProperty('wbOpStatus',  opSt)
    message.setProperty('wbDocStatus', status)
    message.setProperty('wbReason',    reason.toString())   // fitted to the 0011 line by the writeback builder
    // every violation, for the notification (buildAlertMail.groovy): "CODE: message | CODE: message"
    message.setProperty('criticalViolations', crit.collect { "${it.code}: ${it.message}" }.join(' | '))
    message.setProperty('warningViolations',  warn.collect { "${it.code}: ${it.message}" }.join(' | '))
    return message
}

def String summary(List v) {
    def first = "${v[0].severity} ${v[0].code}: ${v[0].message}"
    (v.size() == 1 ? first : "${v.size()} CONSTRAINTS; 1st ${first}").toString()
}
