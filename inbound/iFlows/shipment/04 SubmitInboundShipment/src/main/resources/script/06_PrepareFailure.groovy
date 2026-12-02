/*
 * Flow 4 - SubmitInboundShipment. Exception Subprocess -> local process 'Report Failure' (design 7.3, Appendix E.3a).
 * Step 1 of the failure write: sets the inputs that 04_WritebackBuilder.groovy reads in the two steps that follow
 * (buildResultStatus for 0011, buildResultAction for 0001):
 *   0011 = ||<reason>   (OpStatus and DocStatus are blank: Amazon returned none)
 *   0001 = FAILURE
 * Reason:
 *   - after a successful POST create, shipment id saved in 0003 (shipmentIdSaved = true):
 *       Submit failed after create, shipment <id> is in <text id>: <exception message>
 *   - after a successful POST create, shipment id not saved (the 0003 write itself failed):
 *       Submit failed after create: shipment <id> exists, enter the id in <text id> before REPROCESS
 *   - otherwise:
 *       Submit failed: <exception message>
 * Inputs: properties CamelExceptionCaught, operation, shipmentId, shipmentIdSaved, textIdShipmentId.
 * buildResultStatus cuts the line to 132 characters and replaces '|' inside the reason with '/'.
 */
import com.sap.gateway.ip.core.customdev.util.Message

def String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

def Message prepareFailure(Message message) {
    def ex = message.getProperty('CamelExceptionCaught')
    def detail = (ex ? (ex.getMessage() ?: ex.getClass().getSimpleName()) : 'unknown error').toString().replaceAll(/\s+/, ' ').trim()
    def id = p(message, 'shipmentId')
    def t0003 = p(message, 'textIdShipmentId', '0003')
    def afterCreate = (p(message, 'operation') == 'POST') && id
    def reason
    if (afterCreate && p(message, 'shipmentIdSaved') == 'true') {
        reason = "Submit failed after create, shipment ${id} is in ${t0003}: ${detail}"
    } else if (afterCreate) {
        reason = "Submit failed after create: shipment ${id} exists, enter the id in ${t0003} before REPROCESS"
    } else {
        reason = "Submit failed: ${detail}"
    }
    message.setProperty('wbOpStatus', '')
    message.setProperty('wbDocStatus', '')
    message.setProperty('wbReason', reason.toString())
    message.setProperty('wbAction', 'FAILURE')
    return message
}
