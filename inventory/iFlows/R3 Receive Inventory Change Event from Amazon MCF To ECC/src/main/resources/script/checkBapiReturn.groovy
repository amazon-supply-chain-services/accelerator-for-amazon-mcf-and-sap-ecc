import groovy.util.XmlSlurper
import groovy.json.JsonOutput
import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ICE R3 step 11 - Check BAPI Return (design Appendix B, rule R-RETURN).
 * Same script as ISN R3 'Check BAPI Return', with ICE_ property names and the ICE dedup entry fields.
 *
 * Input body: BAPI_GOODSMVT_CREATE response.
 * MATERIALDOCUMENT is the success flag.
 *   POSTED   : MATERIALDOCUMENT filled and no RETURN row of type E or A.
 *              Sets ICE_MaterialDocument, ICE_MaterialDocumentYear and replaces the body with the
 *              dedup entry (Appendix C) for 'Write Dedup Key'.
 *   REJECTED : otherwise. ICE_ErrorText holds the change id and every RETURN row, for the DLQ.
 * Router 'Posted?' (step 12): ${property.ICE_Result} = 'POSTED' -> Write Dedup Key; default -> Park In DLQ.
 */
Message checkBapiReturn(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def matDoc = xml.MATERIALDOCUMENT.text().trim()
    def rows = xml.RETURN.item.collect { r ->
        "${r.TYPE.text()} ${r.ID.text()}/${r.NUMBER.text()} ${r.MESSAGE.text()}".toString() }
    def bad = xml.RETURN.item.findAll { it.TYPE.text().trim() in ['E', 'A'] }

    if (!matDoc || bad.size() > 0) {
        message.setProperty('ICE_Result', 'REJECTED')
        message.setProperty('ICE_ErrorText', ("Goods movement not posted for changeId ${p(message, 'ICE_ChangeId')}: " +
                            (rows ? rows.join(' | ') : 'no material document returned')).toString())
        println("ICE: " + message.getProperty('ICE_ErrorText'))
        return message
    }

    def year = xml.MATDOCUMENTYEAR.text().trim()
    message.setProperty('ICE_Result', 'POSTED')
    message.setProperty('ICE_MaterialDocument', matDoc)
    message.setProperty('ICE_MaterialDocumentYear', year)
    message.setBody(JsonOutput.toJson([
        changeId            : p(message, 'ICE_ChangeId'),
        eventId             : p(message, 'ICE_EventId'),
        occurredAt          : p(message, 'ICE_OccurredAt'),
        materialDocument    : matDoc,
        materialDocumentYear: year
    ]))
    message.setHeader('Content-Type', 'application/json')
    println("ICE: changeId ${p(message, 'ICE_ChangeId')} goods movement posted, material document ${matDoc}/${year}")
    return message
}

private String p(Message m, String k) { (m.getProperty(k) ?: '').toString() }
