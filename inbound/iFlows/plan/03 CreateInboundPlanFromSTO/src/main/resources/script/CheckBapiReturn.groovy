/*
 * SHARED — CheckBapiReturn
 * Parse the RFC RETURN table after BAPI_PO_CHANGE (or BAPI_TRANSACTION_COMMIT).
 * Source: design Appendix D.3 / section 8.4.
 * SUCCESS = no row with TYPE E or A (empty RETURN is success; do not require S).
 * On E/A -> throw (routes to Exception Subprocess; entry/lock NOT finalized, retried next tick).
 * Use after PO_CHANGE and again after COMMIT (WAIT=X). On commit error, call ROLLBACK.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def bad = []
    xml.RETURN.item.each { r ->
        def type = r.TYPE.text().trim()
        if (type == 'E' || type == 'A')
            bad << "${type} ${r.ID.text()}/${r.NUMBER.text()} ${r.MESSAGE.text()}"
    }
    if (!bad.isEmpty())
        throw new Exception("BAPI RETURN error: " + bad.join(' | '))
    return message   // clean -> proceed (COMMIT, then delete Data Store entry on the poll side)
}
