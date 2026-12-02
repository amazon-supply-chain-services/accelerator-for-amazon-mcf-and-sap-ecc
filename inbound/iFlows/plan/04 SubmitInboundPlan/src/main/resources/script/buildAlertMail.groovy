/*
 * Inbound Plan notifications: builds one email (design Appendix H.3 and H.4, R-ALERT).
 * The same file is a flow script in Flows 4, 5 and 8 (step 'Build Mail' of the local process Notify Alert).
 * Reads the property alertType set by classifyAlert.groovy: F (functional group), T (technical group),
 * I (information notice, functional group), anything else sends nothing.
 * Flow 5 also calls checkNote after the Data Store Get of the note (alertDedupId).
 * Sets the property alertSend ('true' | 'false') for the router after this step, and for a mail the headers
 * CamelMailTo, CamelMailFrom and CamelEmailSubject and the body (text; no payload is put in an email).
 * Parameters read as properties: alertsEnabled, alertInfoEnabled, alertMailFrom, alertMailToFunctional, alertMailToTechnical, alertSubjectPrefix.
 */
import com.sap.gateway.ip.core.customdev.util.Message

String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }
String h(Message m, String k) { (m.getHeader(k, String) ?: '').toString().trim() }

String lines(String joined) { joined.split(/ \| /).collect { it.trim() }.findAll { it }.join('\n  ') }

String clip(String s, int n) { s.length() > n ? s.substring(0, n - 3) + '...' : s }

/** Flow 5, after the Data Store Get of the note: alertNoteFound = 'true' when the case was notified before.
 *  A Get leaves the incoming body in place on a miss, so the signal is the timestamp header, which is set only when the entry exists. */
def Message checkNote(Message message) {
    def hdrs = message.getHeaders()
    boolean found = ['SAP_DataStoreGeneratedEntryTimestamp', 'SAP_DataStoreEntryCreatedAt', 'SAP_DataStoreGetCreatedAt', 'SAP_DataStoreEntryExpireAt',
                     'CamelDataStoreCreatedAt'].any { hdrs.get(it) != null && !hdrs.get(it).toString().trim().isEmpty() }
    message.setProperty('alertNoteFound', found ? 'true' : 'false')
    return message
}

def Message buildAlertMail(Message message) {
    String type = p(message, 'alertType')
    boolean enabled = p(message, 'alertsEnabled', 'true').toLowerCase() != 'false'
    boolean infoOn = p(message, 'alertInfoEnabled', 'false').toLowerCase() == 'true'
    boolean send = enabled && (type == 'F' || type == 'T' || (type == 'I' && infoOn))
    String to = (type == 'T') ? p(message, 'alertMailToTechnical') : p(message, 'alertMailToFunctional')
    if (send && !to) { println("buildAlertMail: no recipient for class ${type}; nothing sent"); send = false }
    message.setProperty('alertSend', send ? 'true' : 'false')
    if (!send) return message

    String ebeln = p(message, 'ebeln') ?: (h(message, 'PlanEbeln') ?: h(message, 'SAP_ApplicationID'))
    String planId = p(message, 'inboundPlanId')
    String outcome = p(message, 'alertOutcome')
    String monitorId = h(message, 'SAP_MessageProcessingLogID') ?: p(message, 'SAP_MessageProcessingLogID')
    String prefix = p(message, 'alertSubjectPrefix', '[UIB Plan]')
    String reason = p(message, 'wbReason') ?: p(message, 'errorText')
    String code = p(message, 'errorCode'), status = p(message, 'httpStatus'), amazonMessage = p(message, 'amazonMessage')
    String attempts = p(message, 'attempts', '1')
    String planLine = planId ?: 'none'

    String subject, body
    if (type == 'F') {
        String problem, shortWhy, todo = 'correct the order in SAP, then set F01 to REPROCESS\n            (set F01 to blank when no plan was created).'
        if (outcome == 'CONSTRAINT') {
            problem = lines(p(message, 'criticalViolations')) ?: reason
            shortWhy = 'CONSTRAINT ' + (p(message, 'criticalViolations').split(':')[0].trim())
        } else if (outcome == 'CLOSED') {
            problem = reason
            shortWhy = 'plan closed by Amazon'
            todo = 'Amazon closed the plan. Set F01 to blank, and the order runs as a new plan.'
        } else {
            problem = reason + (amazonMessage ? "\n  Amazon: ${code ? code + ': ' : ''}${amazonMessage}" : '')
            shortWhy = clip(reason.replaceFirst(/^Submit failed:\s*/, ''), 80)
        }
        subject = "${prefix} ACTION: STO ${ebeln} - ${shortWhy}"
        body = "Action needed in SAP.\n\nSTO: ${ebeln}\nAmazon plan id: ${planLine}\nProblem: ${problem}\n" +
               "What to do: ${todo}\nMonitor message id: ${monitorId}\n"
    } else if (type == 'T') {
        String err = (outcome == 'TIMEOUT') ? reason : (reason + (amazonMessage ? " (${amazonMessage})" : ''))
        String shortWhy = (outcome == 'TIMEOUT') ? reason.replaceFirst(/^ABORTED TIMEOUT:\s*/, '')
                        : (status ? "HTTP ${status} after ${attempts} attempts" : clip(reason.replaceFirst(/^Submit failed:\s*/, ''), 80))
        subject = "${prefix} TECHNICAL: STO ${ebeln} - ${shortWhy}"
        body = "Technical failure in the UIB integration.\n\nSTO: ${ebeln}\nAmazon plan id: ${planId}\n" +
               "Error: ${err}   Amazon code: ${code}   HTTP status: ${status}\n" +
               (outcome == 'TIMEOUT' ? '' : "Attempts: ${attempts}\n") +
               (p(message, 'unclassified') == 'true' ? "Unclassified: HTTP ${status} / code ${code}. Add it to classByHttpStatus or classByErrorCode.\n" : '') +
               "Monitor message id: ${monitorId}\n" +
               "Check: the Monitor run, the connection to Amazon and SAP, and the credentials.\n" +
               "For a repeated Amazon failure, contact Amazon support with the request id from the run log.\n"
    } else {   // I
        subject = "${prefix} INFO: STO ${ebeln} - plan confirmed with warnings"
        body = "STO: ${ebeln}\nAmazon plan id: ${planId}\nWarnings:\n  ${lines(p(message, 'warningViolations'))}\nNo action is required.\n"
    }
    message.setHeader('CamelMailTo', to)
    message.setHeader('CamelMailFrom', p(message, 'alertMailFrom'))
    message.setHeader('CamelEmailSubject', clip(subject.replaceAll(/[\r\n]+/, ' '), 200))
    message.setBody(body.toString())
    return message
}
