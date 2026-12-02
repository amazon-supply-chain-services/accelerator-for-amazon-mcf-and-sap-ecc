/*
 * Flow 4 — SubmitInboundPlan
 * Step 1 (C.4a): parse the inbound IDoc to rebuild exchange properties — they do NOT cross the
 * ProcessDirect boundary, so SubmitInboundPlan reconstructs them from the IDoc body.
 * Source: design Appendix C.4a. Builds a multi-item itemList; amazonSku from E1EDP19 QUALF=003.
 * Decodes POST or PUT from the F01/F02 texts (design 4.5) and maps the ship-to customer (E1EDKA1 WE PARTN) to the Amazon
 * facility with {{facilityMap}}.
 * The IDoc as received is kept in the property Plan_OriginalBody (the body of a DLQ message). An error raised by this step's own
 * validation sets validationError = true first, so classifyAlert.groovy gives it class F.
 * ReadInboundPlansFromQueue sends the queue state in front of the IDoc as <!--PLANMETA {json}-->, because a ProcessDirect call forwards the body
 * only (no header, no property). readQueueMeta runs first: it sets the headers idempotencyToken, x-amzn-idempotency-token, finalAttempt,
 * SAPJMSRetries and PlanEbeln from it and removes the comment, so everything after it sees the IDoc as SAP sent it. A call without the
 * comment (not through the queue) gets a new token and no finalAttempt, which counts as the last attempt.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import groovy.json.JsonSlurper
import java.text.SimpleDateFormat
import java.util.Calendar

def String pad10(String v) { (v ?: '').trim().isNumber() ? v.trim().padLeft(10, '0') : (v ?: '').trim() }

def void readQueueMeta(Message message) {
    String body = (message.getBody(String) ?: '').toString()
    def m = (body =~ /(?s)<!--PLANMETA\s*(.*?)\s*-->\r?\n?/)
    def meta = [:]
    if (m.find()) {
        try { meta = new JsonSlurper().parseText(m.group(1)) } catch (Exception e) { meta = [:] }
        message.setBody(body.substring(0, m.start()) + body.substring(m.end()))
    }
    String token = (meta.idempotencyToken ?: UUID.randomUUID().toString()).toString()
    message.setHeader('idempotencyToken', token)
    message.setHeader('x-amzn-idempotency-token', token)
    if (meta.finalAttempt != null) message.setHeader('finalAttempt', meta.finalAttempt.toString())
    if (meta.retries != null) message.setHeader('SAPJMSRetries', meta.retries.toString())
    if (meta.ebeln) message.setHeader('PlanEbeln', meta.ebeln.toString())
}

def Message processData(Message message) {
    readQueueMeta(message)
    message.setProperty('Plan_OriginalBody', message.getBody(String))
    def idoc = new XmlSlurper().parseText(message.getBody(String)).IDOC
    def ebeln = idoc.E1EDK02.find { it.QUALF.text().trim()=='001' }?.BELNR?.text()?.trim()
    if (ebeln) message.setHeader('SAP_ApplicationID', ebeln)   // Monitor reference, set before any check that can fail
    def uomMap = ['ST':'EACH','EA':'EACH','CA':'EACH','PR':'EACH','PC':'EACH']   // {{uomMap}} default; fallback EACH

    // Header texts F01/F02 -> operation
    def f01Text = ''; def f02Text = ''
    idoc.E1EDKT1.eachWithIndex { kt1, i ->
        def tdid = kt1.TDID.text().trim()
        def tdline = idoc.E1EDKT2[i]?.TDLINE?.text()?.trim() ?: ''
        if (tdid == 'F01') f01Text = tdline
        if (tdid == 'F02') f02Text = tdline
    }
    def operation
    if (f01Text.isEmpty() && f02Text.isEmpty())              operation = 'POST'
    else if (f01Text == 'REPROCESS' && !f02Text.isEmpty())   operation = 'PUT'
    else if (f01Text.isEmpty() && !f02Text.isEmpty())        operation = 'SKIP'
    else if (f01Text == 'REPROCESS')
        throw validation(message, "Invalid F01/F02 state: F01='REPROCESS' F02='': REPROCESS needs the plan id in F02; set F01 to blank to create a new plan")
    else throw validation(message, "Invalid F01/F02 state: F01='${f01Text}' F02='${f02Text}'")
    message.setProperty('operation', operation)
    message.setProperty('f02Text', f02Text)

    // Header: STO, origin (LF), destination (WE), delivery window
    message.setProperty('ebeln', ebeln)
    def lf = idoc.E1EDKA1.find { it.PARVW.text().trim() == 'LF' }
    def we = idoc.E1EDKA1.find { it.PARVW.text().trim() == 'WE' }
    message.setProperty('lf_name', lf?.NAME1?.text()?.trim());   message.setProperty('lf_street', lf?.STRAS?.text()?.trim())
    message.setProperty('lf_city', lf?.ORT01?.text()?.trim());   message.setProperty('lf_zip', lf?.PSTLZ?.text()?.trim())
    message.setProperty('lf_region', lf?.REGIO?.text()?.trim()); message.setProperty('lf_country', lf?.LAND1?.text()?.trim())
    message.setProperty('lf_phone', lf?.TELF1?.text()?.trim() ?: '')
    // Destination: the ship-to customer number (KUNNR) in the WE partner number, mapped to the Amazon facility (design 4.5)
    def kunnr = pad10(we?.PARTN?.text()?.trim())
    if (!kunnr) throw validation(message, "SubmitInboundPlan ${ebeln}: no ship-to customer (E1EDKA1 WE PARTN)")
    def facilityMap = (message.getProperty('facilityMap') ?: '').toString().split(',').findAll { it.contains('=') }
        .collectEntries { e -> def kv = e.split('=', 2); [(pad10(kv[0])): kv[1].trim()] }
    if (!facilityMap[kunnr]) throw validation(message, "SubmitInboundPlan ${ebeln}: ship-to customer '${kunnr}' has no entry in facilityMap")
    message.setProperty('facilityId', facilityMap[kunnr])
    message.setProperty('facilityCountry', we?.LAND1?.text()?.trim())
    message.setProperty('marketplaceId', message.getProperty('marketplaceId') ?: 'ATVPDKIKX0DER')  // {{marketplaceId}}
    def edatu = idoc.E1EDP20[0]?.EDATU?.text()?.trim()
    message.setProperty('startTime', sundayBefore(edatu))
    message.setProperty('endTime',   saturdayAfter(edatu))

    // Per-line itemList: one per E1EDP01; SKU from E1EDP19 QUALF=003 in item order
    def skus003 = idoc.E1EDP19.findAll { it.QUALF.text().trim()=='003' }
    def items = []
    idoc.E1EDP01.eachWithIndex { p01, i ->
        def meins = p01.MENEE.text().trim()
        items << [ ebelp: p01.POSEX.text().trim(),
                   amazonSku: skus003[i]?.IDTNR?.text()?.trim(),
                   menge: (p01.MENGE.text().trim() as Double), amazonUnit: (uomMap[meins] ?: 'EACH') ]
    }
    message.setProperty('itemList', items)
    return message
}
def Exception validation(Message message, String text) {
    message.setProperty('validationError', 'true')
    return new Exception(text)
}
def String sundayBefore(String d){ def c=Calendar.getInstance(); c.setTime(new SimpleDateFormat("yyyyMMdd").parse(d)); while(c.get(Calendar.DAY_OF_WEEK)!=Calendar.SUNDAY) c.add(Calendar.DATE,-1); return iso(c) }
// Amazon window = Sunday..Saturday (exactly 7 days): end = the Saturday 6 days after the start Sunday.
def String saturdayAfter(String d){ def c=Calendar.getInstance(); c.setTime(new SimpleDateFormat("yyyyMMdd").parse(d)); while(c.get(Calendar.DAY_OF_WEEK)!=Calendar.SUNDAY) c.add(Calendar.DATE,-1); c.add(Calendar.DATE,6); return iso(c) }
def String iso(Calendar c){ String.format("%04d-%02d-%02dT00:00:00Z", c.get(Calendar.YEAR), c.get(Calendar.MONTH)+1, c.get(Calendar.DATE)) }
