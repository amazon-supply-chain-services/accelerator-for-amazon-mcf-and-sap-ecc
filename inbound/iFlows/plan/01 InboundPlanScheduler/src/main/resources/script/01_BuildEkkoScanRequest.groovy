/*
 * Flow 1 — InboundPlanScheduler
 * Build the EKKO RFC_READ_TABLE request: open UB STOs modified within the polling window.
 * Source: design Appendix A.1. Uses AEDAT (last change date) range.
 *
 * Externalized params read as exchange properties (set by a prior Content Modifier
 * "Set Initial Parameters" from {{...}} iFlow parameters):
 *   amazonDocType   (default UB)    -> BSART filter
 *   pollWindowMinutes (default 15)  -> used to compute aedatFrom (yyyyMMdd)
 * The lower-bound date aedatFrom must be computed in the Content Modifier or here; this
 * script expects property 'aedatFrom' (yyyyMMdd) to already be set.
 */
import com.sap.gateway.ip.core.customdev.util.Message

def Message processData(Message message) {
    def bsart     = (message.getProperty('amazonDocType') ?: 'UB').toString()
    // AEDAT (last change date) range. aedatFrom/aedatTo are yyyyMMdd; default aedatTo = today.
    def aedatFrom = (message.getProperty('aedatFrom') ?: '').toString()
    def aedatTo   = (message.getProperty('aedatTo') ?: '').toString()

    def opts = new StringBuilder()
    opts << "    <item><TEXT>BSART EQ '${bsart}'</TEXT></item>\n"
    if (aedatFrom) opts << "    <item><TEXT>AND AEDAT GE '${aedatFrom}'</TEXT></item>\n"
    if (aedatTo)   opts << "    <item><TEXT>AND AEDAT LE '${aedatTo}'</TEXT></item>\n"
    opts << "    <item><TEXT>AND LOEKZ EQ ' '</TEXT></item>"

    def rfc = """<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>EKKO</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>EBELN</FIELDNAME></item>
    <item><FIELDNAME>BSART</FIELDNAME></item>
    <item><FIELDNAME>AEDAT</FIELDNAME></item>
    <item><FIELDNAME>EKORG</FIELDNAME></item>
    <item><FIELDNAME>RESWK</FIELDNAME></item>
    <item><FIELDNAME>LOEKZ</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
${opts.toString()}
  </OPTIONS>
</rfc:RFC_READ_TABLE>"""

    message.setBody(rfc)
    message.setHeader('Content-Type', 'application/xml')
    return message
}
