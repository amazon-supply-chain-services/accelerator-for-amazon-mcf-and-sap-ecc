import groovy.json.JsonSlurper
import com.sap.gateway.ip.core.customdev.util.Message
import java.text.SimpleDateFormat
import java.math.RoundingMode

/**
 * ISN R3 step 12 - Build GR BAPI (design §5 posting rules, Appendix B).
 *
 * Inputs (properties): ISN_LinesJson (parseNotification), ISN_ItemsJson + ISN_Plant (parseDelivery), vbeln,
 * ISN_UpdatedTime, and the config set by 'Set ISN Config':
 *   'ISN GM Code', 'ISN Movement Type', 'ISN Reversal Movement Type', 'ISN Movement Indicator',
 *   'ISN Default Storage Location', 'ISN Posting Date Mode' (today | received)
 *
 * Rules:
 *   R-MATCH     each line matches the delivery item whose MATNR = amazonSku; no match -> line logged, skipped
 *   R-AMBIGUOUS a SKU on more than one delivery item -> ISN_Result = 'REJECTED' (premise 7, tech debt T-1)
 *   R-QTY       totalAmount > 0 -> 101; 0 or missing -> line skipped
 *   R-NEGATIVE  totalAmount < 0 -> 102 with the absolute value
 *   R-ONE-DOC   all posting lines in one BAPI_GOODSMVT_CREATE
 *   R-NOTHING   no posting line -> ISN_HasItems = 'false', no BAPI call
 * Output body: BAPI_GOODSMVT_CREATE request when ISN_HasItems = 'true'.
 * Router 'Anything To Post?' (step 13): REJECTED -> Park In DLQ; ISN_HasItems = 'true' -> post; default -> End.
 */
Message buildGoodsReceipt(Message message) {
    def slurp = new JsonSlurper()
    def lines = slurp.parseText((message.getProperty('ISN_LinesJson') ?: '[]').toString())
    def items = slurp.parseText((message.getProperty('ISN_ItemsJson') ?: '[]').toString())
    def vbeln = p(message, 'vbeln')
    def plant = p(message, 'ISN_Plant')
    def gmCode = p(message, 'ISN GM Code')
    def mvt101 = p(message, 'ISN Movement Type')
    def mvt102 = p(message, 'ISN Reversal Movement Type')
    def mvtInd = p(message, 'ISN Movement Indicator')
    def sloc = p(message, 'ISN Default Storage Location')
    def dateMode = p(message, 'ISN Posting Date Mode')

    message.setProperty('ISN_HasItems', 'false')

    def ambiguous = lines.collect { it.sku }.unique().findAll { sku -> items.count { it.matnr == sku } > 1 }
    if (ambiguous) {
        message.setProperty('ISN_Result', 'REJECTED')
        message.setProperty('ISN_ErrorText', "Delivery ${vbeln}: SKU ${ambiguous.join(', ')} is on more than one delivery item".toString())
        println("ISN: " + message.getProperty('ISN_ErrorText'))
        return message
    }

    def out = []
    lines.each { l ->
        def qty = new BigDecimal(l.total.toString())
        def item = items.find { it.matnr == l.sku }
        if (item == null) {
            println("ISN: delivery ${vbeln} has no item for SKU ${l.sku} (planLineItem ${l.planLineItem}) - line skipped")
            return
        }
        if (qty.signum() == 0) {
            println("ISN: SKU ${l.sku} total amount 0 - line skipped")
            return
        }
        out << [item: item, qty: qty.abs(), mvt: qty.signum() > 0 ? mvt101 : mvt102]
    }
    if (!out) {
        println("ISN: delivery ${vbeln} - nothing to post")
        return message
    }

    def docDate = sapDate(p(message, 'ISN_UpdatedTime'))
    if (docDate == null) {
        message.setProperty('ISN_Result', 'REJECTED')
        message.setProperty('ISN_ErrorText', "Delivery ${vbeln}: updatedTime '${p(message, 'ISN_UpdatedTime')}' is not an ISO date-time or a Unix timestamp".toString())
        println("ISN: " + message.getProperty('ISN_ErrorText'))
        return message
    }
    def pstngDate = dateMode == 'received' ? docDate : today()

    StringBuilder x = new StringBuilder()
    x << '<rfc:BAPI_GOODSMVT_CREATE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">\n'
    x << '  <GOODSMVT_HEADER>\n'
    x << tag(4, 'PSTNG_DATE', pstngDate) << tag(4, 'DOC_DATE', docDate) << tag(4, 'REF_DOC_NO', vbeln)
    x << '  </GOODSMVT_HEADER>\n'
    x << '  <GOODSMVT_CODE>\n' << tag(4, 'GM_CODE', gmCode) << '  </GOODSMVT_CODE>\n'
    x << '  <GOODSMVT_ITEM>\n'
    out.each { o ->
        def i = o.item
        def vgpos = i.vgpos.toString()
        x << '    <item>\n'
        x << tag(6, 'MATERIAL', i.matnr) << tag(6, 'PLANT', plant) << tag(6, 'STGE_LOC', sloc)
        x << tag(6, 'MOVE_TYPE', o.mvt) << tag(6, 'MVT_IND', mvtInd)
        x << tag(6, 'ENTRY_QNT', o.qty.setScale(3, RoundingMode.HALF_UP).toPlainString()) << tag(6, 'ENTRY_UOM', i.meins)
        x << tag(6, 'DELIV_NUMB', vbeln) << tag(6, 'DELIV_ITEM', i.posnr)
        x << tag(6, 'PO_NUMBER', i.vgbel) << tag(6, 'PO_ITEM', vgpos.length() > 5 ? vgpos.substring(vgpos.length() - 5) : vgpos)
        x << '    </item>\n'
    }
    x << '  </GOODSMVT_ITEM>\n'
    x << '</rfc:BAPI_GOODSMVT_CREATE>'

    message.setBody(x.toString())
    message.setHeader('Content-Type', 'application/xml')
    message.setProperty('ISN_HasItems', 'true')
    return message
}

private String p(Message m, String k) { (m.getProperty(k) ?: '').toString() }
private String esc(Object v) { (v ?: '').toString().replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;') }
private String tag(int ind, String n, Object v) { (' ' * ind) + "<${n}>${esc(v)}</${n}>\n" }
private String today() { def f = new SimpleDateFormat('yyyyMMdd'); f.setTimeZone(TimeZone.getTimeZone('UTC')); f.format(new Date()) }
// updatedTime as yyyyMMdd (UTC). Accepts an ISO date-time ('2026-11-03T08:01:38Z') or a Unix timestamp. The unit follows the
// digit count: up to 11 digits is seconds, 12-14 milliseconds, 15-17 microseconds (Amazon sends 1793692898000000), 18 or more
// nanoseconds. Blank gives today. Anything else, or a year outside 2000-2100, gives null.
private String sapDate(String v) {
    def s = (v ?: '').trim()
    if (!s) return today()
    try {
        def f = new SimpleDateFormat('yyyyMMdd'); f.setTimeZone(TimeZone.getTimeZone('UTC'))
        Date d
        if (s ==~ /\d+/) {
            long n = Long.parseLong(s)
            long millis = s.length() <= 11 ? n * 1000L : s.length() <= 14 ? n : s.length() <= 17 ? n / 1000L : n / 1000000L
            d = new Date(millis)
        } else if (s ==~ /\d{4}-\d{2}-\d{2}.*/) {
            def day = new SimpleDateFormat('yyyy-MM-dd'); day.setLenient(false); day.setTimeZone(TimeZone.getTimeZone('UTC'))
            d = day.parse(s.substring(0, 10))
        } else {
            return null
        }
        def out = f.format(d)
        def year = out.substring(0, 4) as int
        return (year >= 2000 && year <= 2100) ? out : null
    } catch (Exception e) {
        return null
    }
}
