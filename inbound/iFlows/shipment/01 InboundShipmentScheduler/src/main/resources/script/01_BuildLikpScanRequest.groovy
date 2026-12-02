/*
 * Flow 1 — InboundShipmentScheduler
 * Build the LIKP RFC_READ_TABLE request: STO deliveries changed within the lookback window.
 * Source: design Appendix A.1 (query verified on ED3).
 *
 * Externalized params read as exchange properties (set by the prior Content Modifier
 * "Set Initial Parameters" from {{...}} iFlow parameters):
 *   deliveryType         (default NL) -> LFART filter
 *   deliveryLookbackDays (default 7)  -> aedatFrom = today (UTC) minus N days, yyyyMMdd
 *   shippingPoint        (* = all)    -> optional VSTEL filter
 * Optional override: if property 'aedatFrom' (yyyyMMdd) is already set, it is used as is.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

def Message processData(Message message) {
    def lfart = (message.getProperty('deliveryType') ?: 'NL').toString().trim()
    def vstel = (message.getProperty('shippingPoint') ?: '').toString().trim()

    def aedatFrom = (message.getProperty('aedatFrom') ?: '').toString().trim()
    if (!aedatFrom) {
        def days = 7
        def raw  = (message.getProperty('deliveryLookbackDays') ?: '').toString().trim()
        if (raw.isInteger()) days = raw.toInteger()
        aedatFrom = LocalDate.now(ZoneOffset.UTC).minusDays(days)
                             .format(DateTimeFormatter.ofPattern('yyyyMMdd'))
    }
    message.setProperty('aedatFrom', aedatFrom)

    def opts = new StringBuilder()
    opts << "    <item><TEXT>LFART EQ '${lfart}'</TEXT></item>\n"
    opts << "    <item><TEXT>AND AEDAT GE '${aedatFrom}'</TEXT></item>"
    if (vstel && vstel != '*') opts << "\n    <item><TEXT>AND VSTEL EQ '${vstel}'</TEXT></item>"

    def rfc = """<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>LIKP</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>VBELN</FIELDNAME></item>
    <item><FIELDNAME>LFART</FIELDNAME></item>
    <item><FIELDNAME>AEDAT</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
${opts.toString()}
  </OPTIONS>
</rfc:RFC_READ_TABLE>"""

    message.setBody(rfc)
    message.setHeader('Content-Type', 'application/xml')
    return message
}
