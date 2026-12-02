/*
 * Flow 4 - local process 'Park In DLQ' (design 4.6, Appendix H.3).
 *   prepareDlqMessage  body = the IDoc as queued (property Shipment_OriginalBody), headers ShipmentErrorType, ShipmentErrorText,
 *                      ShipmentErrorCode, ShipmentHttpStatus, ShipmentVbeln, ShipmentRetries, ShipmentFailedAt, ShipmentMonitorId
 *   logRejection       attaches the same facts to the run as 'ShipmentRejected'
 * Inputs: properties set by classifyAlert.groovy (errorClass, alertType, errorCode, httpStatus) and 06_PrepareFailure.groovy (wbReason).
 */
import com.sap.gateway.ip.core.customdev.util.Message
import java.text.SimpleDateFormat

String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }
String h(Message m, String k) { (m.getHeader(k, String) ?: '').toString().trim() }

Map facts(Message m) {
    def f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'"); f.setTimeZone(TimeZone.getTimeZone('UTC'))
    [ShipmentErrorType: (p(m, 'errorClass') == 'F') ? 'FUNCTIONAL' : 'TECHNICAL',   // R on the last attempt is reported as T
     ShipmentErrorText: p(m, 'wbReason') ?: p(m, 'errorText'),
     ShipmentErrorCode: p(m, 'errorCode'),
     ShipmentHttpStatus: p(m, 'httpStatus'),
     ShipmentVbeln: p(m, 'vbeln') ?: h(m, 'ShipmentVbeln'),
     ShipmentRetries: h(m, 'SAPJMSRetries') ?: '0',
     ShipmentFailedAt: f.format(new Date()),
     ShipmentMonitorId: h(m, 'SAP_MessageProcessingLogID') ?: p(m, 'SAP_MessageProcessingLogID')]
}

def Message prepareDlqMessage(Message message) {
    facts(message).each { k, v -> message.setHeader(k, v) }
    ['CamelMailTo', 'CamelMailFrom', 'CamelEmailSubject'].each { message.getHeaders().remove(it) }
    String original = p(message, 'Shipment_OriginalBody')
    message.setBody(original)
    message.setHeader('Content-Type', 'application/xml')
    return message
}

def Message logRejection(Message message) {
    def log = messageLogFactory.getMessageLog(message)
    if (log != null) {
        log.addAttachmentAsString('ShipmentRejected', facts(message).collect { k, v -> "${k}: ${v}" }.join('\n'), 'text/plain')
    }
    return message
}
