/*
 * Flow 4 - SubmitInboundPlan. Exception Subprocess -> local process 'Report Failure'.
 * Step 1 of the failure write: sets the inputs that 04_WritebackBuilder.groovy (buildFailure) reads in the step that follows:
 *   F01 = FAILURE
 *   F16 = ||<reason>   (OpStatus and DocStatus are blank: Amazon returned none)
 * Reason:
 *   - after a successful POST create, plan id saved in F02 (planIdSaved = true):
 *       Submit failed after create, plan <id> is in F02: <exception message>
 *   - after a successful POST create, plan id not saved (the F02 write itself failed):
 *       Submit failed after create: plan <id> exists, enter the id in F02 before REPROCESS
 *   - otherwise:
 *       Submit failed: <exception message>
 * Inputs: properties CamelExceptionCaught, operation, inboundPlanId, planIdSaved, textIdPlanId.
 * buildFailure cuts the line to 132 characters and replaces '|' inside the reason with '/'.
 */
import com.sap.gateway.ip.core.customdev.util.Message

def String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

def Message prepareFailure(Message message) {
    def ex = message.getProperty('CamelExceptionCaught')
    def detail = (ex ? (ex.getMessage() ?: ex.getClass().getSimpleName()) : 'unknown error').toString().replaceAll(/\s+/, ' ').trim()
    def id = p(message, 'inboundPlanId')
    def f02 = p(message, 'textIdPlanId', 'F02')
    def afterCreate = (p(message, 'operation') == 'POST') && id
    def reason
    if (afterCreate && p(message, 'planIdSaved') == 'true') {
        reason = "Submit failed after create, plan ${id} is in ${f02}: ${detail}"
    } else if (afterCreate) {
        reason = "Submit failed after create: plan ${id} exists, enter the id in ${f02} before REPROCESS"
    } else {
        reason = "Submit failed: ${detail}"
    }
    message.setProperty('wbOpStatus', '')
    message.setProperty('wbDocStatus', '')
    message.setProperty('wbReason', reason.toString())
    return message
}
