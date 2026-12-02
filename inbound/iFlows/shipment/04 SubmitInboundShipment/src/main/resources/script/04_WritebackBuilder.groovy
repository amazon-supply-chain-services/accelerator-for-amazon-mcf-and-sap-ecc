/*
 * Shared writeback builder for the Inbound Shipment flows (design Appendix E.4).
 * One RFC_SAVE_TEXT per text id on VBBK; the RFC receiver runs with Transaction Commit = 1.
 * The same file ships in Flows 3, 4 and 5; each Script step sets its Script Function:
 *   buildLock       (Flow 3)        0001 = IN_PROGRESS
 *   buildShipmentId (Flow 4, POST)  0003 = <shipmentId>
 *   buildResultStatus (Flow 4 failure, Flow 5)  0011 = OpStatus|DocStatus|Reason   (first call)
 *   buildResultAction (Flow 4 failure, Flow 5)  0001 = wbAction                    (second call)
 * Inputs: properties vbeln, textIdAction, textIdShipmentId, textIdStatus, shipmentId,
 *         wbOpStatus, wbDocStatus, wbReason, wbAction.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.xml.MarkupBuilder

def String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

def String vbelnOf(Message m) {
    def v = p(m, 'vbeln')
    return v.isNumber() ? v.padLeft(10, '0') : v
}

def void saveText(MarkupBuilder b, String vbeln, String id, String line) {
    b.'rfc:RFC_SAVE_TEXT'('xmlns:rfc': 'urn:sap-com:document:sap:rfc:functions') {
        HEADER { TDOBJECT('VBBK'); TDNAME(vbeln); TDID(id); TDSPRAS('E') }
        TEXT_LINES {
            item { TDOBJECT('VBBK'); TDNAME(vbeln); TDID(id); TDSPRAS('E'); TDFORMAT('*'); TDLINE(line) }
        }
    }
}

def Message write(Message message, String id, String line) {
    def w = new StringWriter()
    saveText(new MarkupBuilder(w), vbelnOf(message), id, line)
    message.setBody(w.toString())
    message.setHeader('Content-Type', 'application/xml')
    return message
}

// Flow 3: the pickup lock
def Message buildLock(Message message) {
    return write(message, p(message, 'textIdAction', '0001'), 'IN_PROGRESS')
}

// Flow 4: the shipment id, right after the 202 on a POST
def Message buildShipmentId(Message message) {
    def id = p(message, 'shipmentId')
    if (!id) throw new Exception("Writeback ${vbelnOf(message)}: shipmentId is blank, 0003 not written")
    return write(message, p(message, 'textIdShipmentId', '0003'), id)
}

// Flow 5, first call: 0011 = OpStatus|DocStatus|Reason, fitted to one 132-character line
def Message buildResultStatus(Message message) {
    def head = [p(message, 'wbOpStatus'), p(message, 'wbDocStatus')].join('|') + '|'
    def reason = p(message, 'wbReason').replace('|', '/')
    reason = reason.take(Math.max(0, 132 - head.length()))
    return write(message, p(message, 'textIdStatus', '0011'), head + reason)
}

// Flow 5, second call: 0001 = COMPLETE | FAILURE
def Message buildResultAction(Message message) {
    def action = p(message, 'wbAction')
    if (!(action in ['COMPLETE', 'FAILURE'])) throw new Exception("Writeback ${vbelnOf(message)}: unexpected action '${action}'")
    return write(message, p(message, 'textIdAction', '0001'), action)
}
