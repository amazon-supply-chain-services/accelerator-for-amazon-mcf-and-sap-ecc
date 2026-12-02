/*
 * Flow 4 — SubmitInboundShipment
 * Step 1 (design C.4a): parse the Delivery IDoc into exchange properties. Properties do NOT cross
 * the ProcessDirect boundary, so Submit rebuilds everything from the IDoc body (its only contract).
 * Sets: vbeln, operation (decoded from E1EDL44 ACT: blank = POST, REPROCESS = PUT), shipmentId (E1EDL44 SID, PUT only), planId (E1EDL44 PID),
 * vsbed, shipMode (E1EDL20-SHIPMODE, set by the builder), kodat/wadat/lfdat, origin addr*,
 * kunnr (E1ADRM1 WE PARTN = ship-to customer) and facilityId ({{facilityMap}}[kunnr]), carrier
 * (scacd, exti1, bolnr, signn), husJson (E1EDL25 incl. HUTYP) and huposJson (E1EDL26).
 * The IDoc as queued is kept in the property Shipment_OriginalBody (the body of a DLQ message). An error raised by this step's own
 * validation sets validationError = true first, so classifyAlert.groovy gives it class F.
 * ReadInboundShipmentsFromQueue sends the queue state in front of the IDoc as <!--PLANMETA {json}-->, because a ProcessDirect call forwards the body
 * only (no header, no property). readQueueMeta runs first: it sets the headers idempotencyToken, x-amzn-idempotency-token, finalAttempt,
 * SAPJMSRetries and ShipmentVbeln from it and removes the comment, so everything after it sees the IDoc as it was queued. A call without the
 * comment (not through the queue) gets a new token and no finalAttempt, which counts as the last attempt.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import groovy.json.JsonOutput
import groovy.json.JsonSlurper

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
    if (meta.vbeln) message.setHeader('ShipmentVbeln', meta.vbeln.toString())
}

def Message processData(Message message) {
    readQueueMeta(message)
    message.setProperty('Shipment_OriginalBody', message.getBody(String))
    def idoc = new XmlSlurper().parseText(message.getBody(String)).IDOC
    def t = { node -> (node?.text() ?: '').trim() }
    def q = { String qualf -> t(idoc.E1EDL44.find { t(it.QUALF) == qualf }?.BELNR) }

    def hdr = idoc.E1EDL20
    def vbeln = t(hdr.VBELN)
    message.setHeader('SAP_ApplicationID', vbeln)   // Monitor reference (design 7.2), set before any check that can fail
    // Operation: decoded here from the raw SAP values (design 4.5). ACT = delivery text 0001, SID = text 0003, PID = plan id.
    def act = q('ACT')
    def sid = q('SID')
    def planId = q('PID')
    def operation
    if (act == '')               operation = 'POST'
    else if (act == 'REPROCESS') operation = 'PUT'
    else throw validation(message, "SubmitInboundShipment ${vbeln}: E1EDL44 ACT must be blank or REPROCESS, got '${act}'")
    if (operation == 'PUT' && !sid)
        throw validation(message, "SubmitInboundShipment ${vbeln}: REPROCESS needs the shipment id in 0003 (E1EDL44 SID); clear 0001 to create a new shipment")
    if (operation == 'POST' && sid)
        throw validation(message, "SubmitInboundShipment ${vbeln}: action is blank but a shipment id is present (E1EDL44 SID); set REPROCESS to update it or clear 0003")
    if (!planId)
        throw validation(message, "SubmitInboundShipment ${vbeln}: no inbound plan id (E1EDL44 PID) for the STO")
    def shipmentId = operation == 'PUT' ? sid : ''

    def shipMode = t(hdr.SHIPMODE)
    if (!(shipMode in ['SMALL_PARCEL', 'LESS_THAN_TRUCK_LOAD', 'FULL_TRUCK_LOAD']))
        throw validation(message, "SubmitInboundShipment ${vbeln}: E1EDL20 SHIPMODE must be SMALL_PARCEL, LESS_THAN_TRUCK_LOAD or FULL_TRUCK_LOAD, got '${shipMode}'")

    message.setProperty('vbeln', vbeln)
    message.setProperty('operation', operation)
    message.setProperty('shipmentId', shipmentId)
    message.setProperty('planId', planId)
    message.setProperty('vsbed', t(hdr.VSBED))
    message.setProperty('shipMode', shipMode)
    message.setProperty('kodat', t(hdr.KODAT))
    message.setProperty('wadat', t(hdr.WADAT))
    message.setProperty('lfdat', t(hdr.LFDAT))

    def lf = idoc.E1ADRM1.find { t(it.PARVW) == 'LF' }
    def we = idoc.E1ADRM1.find { t(it.PARVW) == 'WE' }
    message.setProperty('addrName', t(lf?.NAME1));     message.setProperty('addrStreet', t(lf?.STRAS))
    message.setProperty('addrCity', t(lf?.ORT01));     message.setProperty('addrZip', t(lf?.PSTLZ))
    message.setProperty('addrRegion', t(lf?.REGIO));   message.setProperty('addrCountry', t(lf?.LAND1))
    message.setProperty('addrPhone', t(lf?.TELF1))
    // Destination: the ship-to customer number (KUNNR) in the WE partner number, mapped to the Amazon facility (design 4.5)
    def kunnr = pad10(t(we?.PARTN))
    if (!kunnr) throw validation(message, "SubmitInboundShipment ${vbeln}: no ship-to customer (E1ADRM1 WE PARTN)")
    def facilityMap = parseMap((message.getProperty('facilityMap') ?: '').toString()).collectEntries { k, v -> [(pad10(k)): v] }
    def facilityId = facilityMap[kunnr]
    if (!facilityId) throw validation(message, "SubmitInboundShipment ${vbeln}: ship-to customer '${kunnr}' has no entry in facilityMap")
    message.setProperty('kunnr', kunnr)
    message.setProperty('facilityId', facilityId);    message.setProperty('facilityCountry', t(we?.LAND1))
    message.setProperty('marketplaceId', t(we?.KNREF))

    def sh = idoc.E1EDL37
    message.setProperty('scacd', t(sh.SCACD)); message.setProperty('exti1', t(sh.EXTI1))
    message.setProperty('bolnr', t(sh.BOLNR)); message.setProperty('signn', t(sh.SIGNN))

    def hus = idoc.E1EDL25.collect { h -> [ venum: t(h.VENUM), exidv: t(h.EXIDV), brgew: t(h.BRGEW), gewei: t(h.GEWEI),
        laeng: t(h.LAENG), breit: t(h.BREIT), hoehe: t(h.HOEHE), meabm: t(h.MEABM), uevel: t(h.UEVEL), hutyp: t(h.HUTYP) ] }
    def hupos = idoc.E1EDL26.collect { u -> [ venum: t(u.VENUM), matnr: t(u.MATNR), vemng: t(u.VEMNG), vemeh: t(u.VEMEH) ] }
    message.setProperty('husJson', JsonOutput.toJson(hus))
    message.setProperty('huposJson', JsonOutput.toJson(hupos))
    return message
}

def Exception validation(Message message, String text) {
    message.setProperty('validationError', 'true')
    return new Exception(text)
}

def String pad10(String v) { (v ?: '').trim().isNumber() ? v.trim().padLeft(10, '0') : (v ?: '').trim() }

def Map parseMap(String s) {
    (s ?: '').split(',').findAll { it.contains('=') }.collectEntries { e ->
        def kv = e.split('=', 2); [(kv[0].trim()): kv[1].trim()] }
}
