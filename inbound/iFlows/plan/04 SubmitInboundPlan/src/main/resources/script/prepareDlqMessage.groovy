/*
 * Flow 4 - local process 'Park In DLQ' (design 4.6, Appendix H.3).
 *   prepareDlqMessage  body = the IDoc as received (property Plan_OriginalBody), headers PlanErrorType, PlanErrorText,
 *                      PlanErrorCode, PlanHttpStatus, PlanEbeln, PlanRetries, PlanFailedAt, PlanMonitorId
 *   logRejection       attaches the same facts to the run as 'PlanRejected'
 * Inputs: properties set by classifyAlert.groovy (errorClass, alertType, errorCode, httpStatus) and 06_PrepareFailure.groovy (wbReason).
 */
import com.sap.gateway.ip.core.customdev.util.Message
import java.text.SimpleDateFormat

String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }
String h(Message m, String k) { (m.getHeader(k, String) ?: '').toString().trim() }

Map facts(Message m) {
    def f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'"); f.setTimeZone(TimeZone.getTimeZone('UTC'))
    [PlanErrorType: (p(m, 'errorClass') == 'F') ? 'FUNCTIONAL' : 'TECHNICAL',   // R on the last attempt is reported as T
     PlanErrorText: p(m, 'wbReason') ?: p(m, 'errorText'),
     PlanErrorCode: p(m, 'errorCode'),
     PlanHttpStatus: p(m, 'httpStatus'),
     PlanEbeln: p(m, 'ebeln') ?: h(m, 'PlanEbeln'),
     PlanRetries: h(m, 'SAPJMSRetries') ?: '0',
     PlanFailedAt: f.format(new Date()),
     PlanMonitorId: h(m, 'SAP_MessageProcessingLogID') ?: p(m, 'SAP_MessageProcessingLogID')]
}

def Message prepareDlqMessage(Message message) {
    facts(message).each { k, v -> message.setHeader(k, v) }
    ['CamelMailTo', 'CamelMailFrom', 'CamelEmailSubject'].each { message.getHeaders().remove(it) }
    String original = p(message, 'Plan_OriginalBody')
    message.setBody(original)
    message.setHeader('Content-Type', 'application/xml')
    return message
}

def Message logRejection(Message message) {
    def log = messageLogFactory.getMessageLog(message)
    if (log != null) {
        log.addAttachmentAsString('PlanRejected', facts(message).collect { k, v -> "${k}: ${v}" }.join('\n'), 'text/plain')
    }
    return message
}
