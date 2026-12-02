package com.amazon.mcf.inbound.test.isn

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import java.text.SimpleDateFormat

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * ISN R3 "Receive Inbound Shipment Notification from Amazon To ECC", one notification per run (IsnFlows.process).
 *
 * Three recorded scenarios (the revised ISN logs of 2026-11-24), each with its own fixtures:
 *   isn-01  happy path:  delivery 0080018967 on STO 4500022882, NotificationId ...ad45015, dedup key T32H6Z4SJTTGIARNNEBK, material document 5000001841
 *   isn-02  rejected:    delivery 0080018971 on STO 4500022890, NotificationId ...ad45015 (the same id and updatedTime as isn-01, so the same dedup key),
 *                        SAP refused the goods receipt (E M7/022), the message was parked in the DLQ, the rejection email was received
 *   isn-03  duplicate:   delivery 0080018971, NotificationId ...ad45014, dedup key 3VRI64BOTNYDLM5PWMON; the second run was rejected by checkDuplicate;
 *                        the exception texts of R3 and R2 are recorded
 * Variants made inside a test (a field changed, a row added) are not stored as files; each test says what it changed, and a SAP answer other than
 * a recorded one is made up by the test, not by SAP.
 */
class ReceiveIsnNotificationTest {

    static final String NOTIFICATION = 'isn/receive/actual_isn-01_incoming_notification.json'
    static final String REJECTED = 'isn/receive/actual_isn-02_incoming_notification_rejected.json'
    static final String DUPLICATE = 'isn/receive/actual_isn-03_incoming_notification_duplicate.json'
    static final String ENTRY = 'isn/process/actual_isn-03_dedup_entry.json'
    static final String DELIVERY_REQUEST = 'isn/process/actual_isn-01_delivery_request.xml'
    static final String GR_REQUEST = 'isn/process/actual_isn-01_goods_receipt_request.xml'
    static final String REJECTED_DELIVERY_REQUEST = 'isn/process/actual_isn-02_delivery_request.xml'
    static final String REJECTED_GR_REQUEST = 'isn/process/actual_isn-02_goods_receipt_request_rejected.xml'
    static final String HAPPY_KEY = 'T32H6Z4SJTTGIARNNEBK'
    static final String DUP_KEY = '3VRI64BOTNYDLM5PWMON'

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    /** The last router decision before the Send? decision of the mail step. */
    static String lastDecision(r) { r.branches.findAll { !it.startsWith('Send?') }.last() }

    static String today() { def f = new SimpleDateFormat('yyyyMMdd'); f.setTimeZone(TimeZone.getTimeZone('UTC')); f.format(new Date()) }

    /** A recorded goods receipt request with PSTNG_DATE of the day the test runs (the recorded runs posted on 20261124 in mode "today"). */
    static String recordedGrRequest(String path = GR_REQUEST, String pstngDate = today()) {
        expected(path).replace('<PSTNG_DATE>20261124</PSTNG_DATE>', "<PSTNG_DATE>${pstngDate}</PSTNG_DATE>")
    }

    /** The happy-path notification (or another recorded one) with a change applied to its parsed JSON. */
    static String notification(Closure change = {}, String path = NOTIFICATION) {
        def j = new JsonSlurper().parseText(sample(path))
        change(j)
        JsonOutput.toJson(j)
    }

    static def unit(j) { j.Payload.inboundShipmentReceiptNotification.unitSummaries[0] }

    static void amounts(j, total, accepted, damaged) {
        unit(j).updateAmounts.totalAmount.value = total
        unit(j).updateAmounts.acceptedAmount.value = accepted
        unit(j).updateAmounts.damagedAmount.value = damaged
    }

    /** SAP answers of the rejected run: the GETLIST of delivery 0080018971 and the recorded refusal of the goods receipt. */
    static Closure rejectedRfc = { String b, String req ->
        b == 'BAPI_DELIVERY_GETLIST' ? sample(IsnFlows.REJECTED_DELIVERY_RESPONSE) : sample(IsnFlows.REJECTED_GR_RESPONSE)
    }

    static Closure down = { String bapi, String req -> throw new IOException('made-up: RFC destination ECC_RFC_ED3 not reachable') }

    // ================================================================================================ isn-01: the happy path

    @Test
    @DisplayName('isn-01: the recorded notification gives the recorded GETLIST request and the recorded goods receipt request (PSTNG_DATE = today)')
    void isn01() {
        def r = IsnFlows.process(sample(NOTIFICATION))
        assert r.outcome == 'posted' : r.error
        assert r.branches == ['Already Processed? -> New', 'Relevant? -> Relevant', 'Delivery Found? -> Found', 'Anything To Post? -> Post', 'Posted? -> Posted']
        assert r.sapReads.size() == 1 && r.sapWrites.size() == 1
        assert normalizeXml(r.sapReads[0].request) == normalizeXml(expected(DELIVERY_REQUEST))
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(recordedGrRequest())
        assert r.dlq == null && r.email == null
    }

    @Test
    @DisplayName('isn-01: DOC_DATE 20261103 comes from updatedTime 1793692898000000 (microseconds), the day of EventTime 2026-11-03')
    void docDate() {
        def r = IsnFlows.process(sample(NOTIFICATION))
        assert r.message.getProperty('ISN_UpdatedTime') == '1793692898000000'
        assert r.sapWrites[0].contains('<DOC_DATE>20261103</DOC_DATE>')
        assert new JsonSlurper().parseText(sample(NOTIFICATION)).EventTime.startsWith('2026-11-03')
    }

    @Test
    @DisplayName('isn-01: posting date mode "received" gives PSTNG_DATE = DOC_DATE = 20261103')
    void postingDateReceived() {
        def r = IsnFlows.process(sample(NOTIFICATION), [parameters: ['ISN Posting Date Mode': 'received']])
        assert r.outcome == 'posted'
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(recordedGrRequest(GR_REQUEST, '20261103'))
    }

    @Test
    @DisplayName('isn-01: the dedup key of the notification is T32H6Z4SJTTGIARNNEBK (SHA-256 of NotificationId|updatedTime, base32, 20 characters, confirmed by an independent calculation) and is the key of the recorded ISNDuplicateCheck attachment')
    void isn01DedupKey() {
        def r = IsnFlows.process(sample(NOTIFICATION))
        assert r.message.getProperty('ISN_DedupKey') == HAPPY_KEY
        assert expected('isn/process/actual_isn-01_duplicate_check_attachment.txt').readLines()[0] == 'Dedup key: ' + HAPPY_KEY
    }

    @Test
    @DisplayName('isn-01: the dedup entry R3 writes after the post holds the notification id, updatedTime, shipment id, delivery 0080018967 and the material document 5000001841/2026 of the recorded response (the entry itself was not pasted)')
    void dedupEntryDerivedFromTheRun() {
        def r = IsnFlows.process(sample(NOTIFICATION))
        def e = new JsonSlurper().parseText(r.dataStoreEntry)
        assert e.notificationId == '00482a49-3a6f-537b-85a2-8bb1d184ad45015'
        assert e.updatedTime == '1793692898000000'
        assert e.shipmentId == '87a844cc-f2d7-4b8f-9003-d8a4cc359f20006'
        assert e.vbeln == '0080018967'
        assert e.materialDocument == '5000001841' && e.materialDocumentYear == '2026'
        assert e.keySet() == ['notificationId', 'updatedTime', 'shipmentId', 'vbeln', 'materialDocument', 'materialDocumentYear'] as Set
    }

    @Test
    @DisplayName('isn-01: the recorded payloads agree with each other (delivery, STO, plant, material, quantity, unit, material document)')
    void recordedLinks() {
        def n = new JsonSlurper().parseText(sample(NOTIFICATION)).Payload.inboundShipmentReceiptNotification
        def dlvReq = new XmlSlurper().parseText(expected(DELIVERY_REQUEST))
        def dlvResp = new XmlSlurper().parseText(sample(IsnFlows.DELIVERY_RESPONSE))
        def gr = new XmlSlurper().parseText(expected(GR_REQUEST))
        def grResp = new XmlSlurper().parseText(sample(IsnFlows.GR_RESPONSE))
        def item = dlvResp.ET_DELIVERY_ITEM.item[0]
        def grItem = gr.GOODSMVT_ITEM.item[0]
        assert [dlvReq.IT_VBELN.item.DELIV_NUMB_LOW.text(), dlvResp.ET_DELIVERY_HEADER.item.VBELN.text(), gr.GOODSMVT_HEADER.REF_DOC_NO.text(),
                grItem.DELIV_NUMB.text()].every { it == n.externalReferenceId }
        assert grItem.PO_NUMBER.text() == item.VGBEL.text() && item.VGBEL.text() == '4500022882' && '00010' == item.VGPOS.text()[-5..-1]
        assert grItem.PLANT.text() == dlvResp.ET_DELIVERY_HEADER.item.WERKS.text() && grItem.PLANT.text() == '1200'
        assert item.WERKS.text() == '1300'                                  // the delivery item carries the supplying plant; the receiving plant is the header's
        assert grItem.MATERIAL.text() == unit(new JsonSlurper().parseText(sample(NOTIFICATION))).productIdentifier.amazonSku
        assert new BigDecimal(grItem.ENTRY_QNT.text()) == new BigDecimal(unit(new JsonSlurper().parseText(sample(NOTIFICATION))).updateAmounts.totalAmount.value)
        assert grItem.ENTRY_UOM.text() == item.MEINS.text()
        assert grResp.GOODSMVT_ITEM.item.PO_NUMBER.text() == grItem.PO_NUMBER.text() && grResp.GOODSMVT_ITEM.item.DELIV_NUMB.text() == n.externalReferenceId
        assert grResp.RETURN.children().size() == 0 && grResp.MATERIALDOCUMENT.text() == grResp.GOODSMVT_HEADRET.MAT_DOC.text()
    }

    @Test
    @DisplayName('isn-01: a new notification with the tenant\'s real miss headers (SAP_ApplicationID kept through the Get, SAP_DataStoreEntryFound present, no SAP_DataStoreCreatedAt or SAP_DataStoreExpiresAt): not a duplicate; the ISNDuplicateCheck lines equal the recorded ones, key included')
    void isn01TenantMiss() {
        def r = IsnFlows.process(sample(NOTIFICATION), [headers: IsnFlows.TENANT_MISS_HEADERS])
        assert r.outcome == 'posted' && r.message.getProperty('ISN_IsDuplicate') == 'false'
        def recorded = expected('isn/process/actual_isn-01_duplicate_check_attachment.txt').readLines()
        def made = r.log.attachment('ISNDuplicateCheck').readLines()
        assert made[0..3] == recorded[0..3]                                   // key, result, stored entry returned, matched header
        IsnFlows.TENANT_MISS_HEADERS.keySet().each { assert made[4].contains(it) && recorded[4].contains(it) }   // the order of the header list differs between the tenant and the harness
    }

    // ================================================================================================ isn-02: rejected by SAP, parked, email

    @Test
    @DisplayName('isn-02: the recorded rejection (E M7/022): parked with the SAP row, no dedup entry, the original notification in the DLQ; the GETLIST and goods receipt requests equal the recorded ones')
    void isn02Rejected() {
        def r = IsnFlows.process(sample(REJECTED), [rfc: rejectedRfc])
        assertParked(r, 'Goods receipt not posted for delivery 0080018971: E M7/022 PU Withdrawn qty exceeded by 5 PC : TG60 1200 0002', sample(REJECTED), '0080018971')
        assert lastDecision(r) == 'Posted? -> Rejected' && r.sapReads.size() == 1 && r.sapWrites.size() == 1
        assert r.message.getProperty('ISN_MaterialDocument') == null
        assert normalizeXml(r.sapReads[0].request) == normalizeXml(expected(REJECTED_DELIVERY_REQUEST))
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(recordedGrRequest(REJECTED_GR_REQUEST))
    }

    @Test
    @DisplayName('isn-02: the email R3 builds equals the email received on the tenant (subject and body), sent to and from the UIB default address')
    void isn02EmailEqualsReceived() {
        def r = IsnFlows.process(sample(REJECTED), [rfc: rejectedRfc])
        def received = expected('isn/process/actual_isn-02_rejection_email.txt')
        assert r.email.subject == received.readLines()[0]
        assert r.email.body.trim() == received.substring(received.indexOf('An Inbound Shipment Notification')).trim()
        assert r.email.to == 'alerts@example.com' && r.email.from == 'alerts@example.com' && received.contains('alerts@example.com')
        assert r.branches.last() == 'Send? -> Yes' && r.dlq != null              // the message is in the DLQ before the mail is sent
    }

    @Test
    @DisplayName('isn-02: the recorded payloads agree with each other (notification, GETLIST, goods receipt request and response: delivery 0080018971, STO 4500022890)')
    void isn02Links() {
        def n = new JsonSlurper().parseText(sample(REJECTED)).Payload.inboundShipmentReceiptNotification
        def dlvReq = new XmlSlurper().parseText(expected(REJECTED_DELIVERY_REQUEST))
        def dlvResp = new XmlSlurper().parseText(sample(IsnFlows.REJECTED_DELIVERY_RESPONSE))
        def gr = new XmlSlurper().parseText(expected(REJECTED_GR_REQUEST))
        def grResp = new XmlSlurper().parseText(sample(IsnFlows.REJECTED_GR_RESPONSE))
        assert [dlvReq.IT_VBELN.item.DELIV_NUMB_LOW.text(), dlvResp.ET_DELIVERY_HEADER.item.VBELN.text(), gr.GOODSMVT_HEADER.REF_DOC_NO.text(),
                gr.GOODSMVT_ITEM.item.DELIV_NUMB.text(), grResp.GOODSMVT_ITEM.item.DELIV_NUMB.text()].every { it == n.externalReferenceId && it == '0080018971' }
        assert dlvResp.ET_DELIVERY_ITEM.item.VGBEL.text() == '4500022890' && gr.GOODSMVT_ITEM.item.PO_NUMBER.text() == '4500022890' && grResp.GOODSMVT_ITEM.item.PO_NUMBER.text() == '4500022890'
        assert grResp.MATERIALDOCUMENT.text() == '' && grResp.RETURN.item.size() == 1 && grResp.RETURN.item.TYPE.text() == 'E'
    }

    @Test
    @DisplayName('isn-02: the ISNDuplicateCheck lines of the rejected run equal the recorded attachment (key T32H6Z4SJTTGIARNNEBK, not a duplicate)')
    void isn02DuplicateCheckLines() {
        def r = IsnFlows.process(sample(REJECTED), [rfc: rejectedRfc, headers: IsnFlows.TENANT_MISS_HEADERS])
        def recorded = expected('isn/process/actual_isn-02_duplicate_check_attachment.txt').readLines()
        assert r.log.attachment('ISNDuplicateCheck').readLines()[0..3] == recorded[0..3]
    }

    @Test
    @DisplayName('isn-02 and isn-01 share NotificationId and updatedTime, so they share the dedup key; the dedup entry of the happy-path run (delivery 0080018967) makes the rejected notification (delivery 0080018971) a duplicate: the key does not include the delivery')
    void sameKeyDifferentDelivery() {
        def happy = IsnFlows.process(sample(NOTIFICATION))
        def second = IsnFlows.process(sample(REJECTED), [rfc: rejectedRfc, dedup: { String k -> k == HAPPY_KEY ? happy.dataStoreEntry : null }])
        assert happy.message.getProperty('ISN_DedupKey') == HAPPY_KEY && second.message.getProperty('ISN_DedupKey') == HAPPY_KEY
        assert second.outcome == 'duplicate' && second.error.message.contains('already posted for delivery 0080018967')
        assert second.sapReads.isEmpty() && second.dlq == null
    }

    // ================================================================================================ isn-03: the duplicate

    @Test
    @DisplayName('isn-03: a notification whose dedup key is in the Data Store (the recorded entry) is rejected with an exception from checkDuplicate: the error names the key and the material document; no SAP call, no write, no DLQ message')
    void duplicate() {
        def r = IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> k == DUP_KEY ? expected(ENTRY) : null }])
        assert r.outcome == 'duplicate' && r.branches.isEmpty()
        assert r.error instanceof IllegalStateException
        assert r.error.message == 'Duplicate notification rejected: dedup key 3VRI64BOTNYDLM5PWMON, NotificationId 00482a49-3a6f-537b-85a2-8bb1d184ad45014, ' +
                                  'updatedTime 1793692898000000, already posted for delivery 0080018971 as material document 5000001840/2026'
        assert r.sapReads.isEmpty() && r.sapWrites.isEmpty() && r.dataStoreEntry == null && r.dlq == null && r.email == null
        assert r.message.getProperty('ISN_IsDuplicate') == 'true'
        assert r.message.getBody(String) == sample(DUPLICATE)            // the original notification is restored as the body
    }

    @Test
    @DisplayName('isn-03: the error text equals the text the tenant recorded: it is inside R3\'s Last Error, Exception Message and Exception Cause and R2\'s Exception Message, so it reaches R2 unchanged')
    void duplicateErrorEqualsTheRecordedTexts() {
        def msg = IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> expected(ENTRY) }]).error.message
        ['actual_isn-03_r3_last_error.txt', 'actual_isn-03_r3_exception_message.txt', 'actual_isn-03_r3_exception_cause.txt', 'actual_isn-03_r2_exception_message.txt',
         'actual_isn-03_r3_stacktrace.txt'].each { f -> assert expected('isn/process/' + f).contains(msg) : f }
        assert expected('isn/process/actual_isn-03_r2_exception_message.txt').trim().startsWith('java.lang.Exception: java.lang.IllegalStateException: Duplicate notification rejected')
    }

    @Test
    @DisplayName('isn-03: the recorded stack trace shows the path JMS listener (R2) > ProcessDirect > R3 > checkDuplicate.groovy line 63, and line 63 of the local checkDuplicate.groovy is the throw: the tenant runs this version of the script')
    void stackTraceMatchesTheLocalScript() {
        def trace = expected('isn/process/actual_isn-03_r3_stacktrace.txt')
        assert trace.contains('EndpointMessageListener.onMessage') && trace.contains('ProcessDirectProducer.process') && trace.contains('checkDuplicate__Script.groovy:63')
        def lines = scriptFile('isn', 'process', 'checkDuplicate.groovy').readLines()
        assert lines[62].contains('throw new IllegalStateException') : lines[62]
    }

    @Test
    @DisplayName('isn-03: the recorded dedup entry belongs to the first run: its notification id, updatedTime, shipment id and delivery are those of the notification, and its material document 5000001840/2026 is the one in the first run\'s goods receipt response')
    void recordedEntryMatchesTheFirstRun() {
        def e = new JsonSlurper().parseText(expected(ENTRY))
        def n = new JsonSlurper().parseText(sample(DUPLICATE))
        def gr = new XmlSlurper().parseText(sample(IsnFlows.FIRST_RUN_GR_RESPONSE))
        assert e.notificationId == n.NotificationMetadata.NotificationId && e.updatedTime == n.Payload.inboundShipmentReceiptNotification.updatedTime
        assert e.shipmentId == n.Payload.inboundShipmentReceiptNotification.id && e.vbeln == n.Payload.inboundShipmentReceiptNotification.externalReferenceId
        assert e.materialDocument == gr.MATERIALDOCUMENT.text() && e.materialDocumentYear == gr.MATDOCUMENTYEAR.text()
        assert IsnFlows.process(sample(DUPLICATE)).message.getProperty('ISN_DedupKey') == DUP_KEY                    // 3VRI64..., confirmed by an independent calculation
    }

    @Test
    @DisplayName('a duplicate of a posted run: the entry the happy-path run wrote makes a second post of that notification a duplicate, naming delivery 0080018967 and material document 5000001841/2026')
    void duplicateOfAPostedRun() {
        def first = IsnFlows.process(sample(NOTIFICATION))
        def r = IsnFlows.process(sample(NOTIFICATION), [dedup: { String k -> k == first.message.getProperty('ISN_DedupKey') ? first.dataStoreEntry : null }])
        assert r.outcome == 'duplicate'
        assert r.error.message == 'Duplicate notification rejected: dedup key T32H6Z4SJTTGIARNNEBK, NotificationId 00482a49-3a6f-537b-85a2-8bb1d184ad45015, ' +
                                  'updatedTime 1793692898000000, already posted for delivery 0080018967 as material document 5000001841/2026'
    }

    @Test
    @DisplayName('a duplicate found only through a timestamp header (no stored entry in the body) is rejected too; the text has no material document')
    void duplicateByHeaderText() {
        def r = IsnFlows.process(sample(NOTIFICATION), [dedup: { String k -> 'not json' }])
        assert r.outcome == 'duplicate' && r.error.message.startsWith('Duplicate notification rejected: dedup key T32H6Z4SJTTGIARNNEBK')
        assert !r.error.message.contains('material document')
    }

    @Test
    @DisplayName('isn-03: the recorded ISN_DEDUP entry as the Get result, with no timestamp header: duplicate; no SAP call, no second posting')
    void duplicateFromRecordedEntryWithoutHeader() {
        def r = IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> k == DUP_KEY ? expected(ENTRY) : null }, hitHeader: null])
        assert r.outcome == 'duplicate' && r.message.getProperty('ISN_IsDuplicate') == 'true'
        assert r.sapReads.isEmpty() && r.sapWrites.isEmpty() && r.dataStoreEntry == null
        assert r.message.getBody(String) == sample(DUPLICATE)
    }

    @Test
    @DisplayName('the same entry id holding another notification (other updatedTime) is not a duplicate')
    void entryOfAnotherNotification() {
        def other = expected(ENTRY).replace('1793692898000000', '1793692958000000')
        def r = IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> other }, hitHeader: null, rfc: rejectedRfc])
        assert r.message.getProperty('ISN_IsDuplicate') == 'false' && r.outcome == 'parked'
    }

    @Test
    @DisplayName('a Get result that is not JSON, with no header, is not a duplicate')
    void entryNotJson() {
        def r = IsnFlows.process(sample(NOTIFICATION), [dedup: { String k -> 'not json' }, hitHeader: null])
        assert r.message.getProperty('ISN_IsDuplicate') == 'false' && r.outcome == 'posted'
    }

    @Test
    @DisplayName('isn-03: the recorded second run (the recorded entry, the tenant\'s real Get headers incl. SAP_ApplicationID, SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt): duplicate; the ISNDuplicateCheck lines equal the recorded attachment')
    void isn03TenantDuplicate() {
        def r = IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> expected(ENTRY) }, hitHeader: null, headers: IsnFlows.TENANT_HIT_HEADERS])
        assert r.outcome == 'duplicate' && r.sapReads.isEmpty() && r.sapWrites.isEmpty()
        def recorded = expected('isn/process/actual_isn-03_duplicate_check_attachment.txt').readLines()
        def made = r.log.attachment('ISNDuplicateCheck').readLines()
        assert made[0..3] == recorded[0..3]                                   // key, result, stored entry returned, matched header
        IsnFlows.TENANT_HIT_HEADERS.keySet().each { assert made[4].contains(it) && recorded[4].contains(it) }
    }

    @Test
    @DisplayName('the tenant keeps SAP_ApplicationID through the Data Store Get, on a hit and on a miss (all three recorded ISNDuplicateCheck attachments list it); SAP_DataStoreEntryFound is on both, SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt on a hit only')
    void entryFoundIsOnBoth() {
        ['isn-01', 'isn-02', 'isn-03'].each { assert expected("isn/process/actual_${it}_duplicate_check_attachment.txt").contains('SAP_ApplicationID') }
        assert IsnFlows.TENANT_HIT_HEADERS.containsKey('SAP_DataStoreEntryFound') && IsnFlows.TENANT_MISS_HEADERS.containsKey('SAP_DataStoreEntryFound')
        assert (IsnFlows.TENANT_HIT_HEADERS.keySet() - IsnFlows.TENANT_MISS_HEADERS.keySet()) == ['SAP_DataStoreCreatedAt', 'SAP_DataStoreExpiresAt'] as Set
        assert !expected('isn/process/actual_isn-01_duplicate_check_attachment.txt').contains('SAP_DataStoreCreatedAt')
    }

    @Test
    @DisplayName('the tenant\'s real Get header names alone (body not the entry) do not mark a duplicate: none of them is in the header list checkDuplicate looks for')
    void tenantHeadersAloneDoNotMatch() {
        def r = IsnFlows.process(sample(NOTIFICATION), [dedup: { String k -> 'not json' }, hitHeader: null, headers: IsnFlows.TENANT_HIT_HEADERS])
        assert r.message.getProperty('ISN_IsDuplicate') == 'false' && r.outcome == 'posted'
    }

    @Test
    @DisplayName('the duplicate check writes an ISNDuplicateCheck attachment to the run: key, result, which signal matched, the headers seen')
    void duplicateCheckAttachment() {
        def dup = IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> expected(ENTRY) }, hitHeader: null])
        def a = dup.log.attachment('ISNDuplicateCheck')
        assert a.contains('Dedup key: 3VRI64BOTNYDLM5PWMON') && a.contains('Duplicate: true')
        assert a.contains('Stored entry of this notification returned: true') && a.contains('Matched header: (none)')
        def fresh = IsnFlows.process(sample(NOTIFICATION))
        assert fresh.log.attachment('ISNDuplicateCheck').contains('Duplicate: false, new notification, continue')
        assert fresh.log.attachment('ISNDuplicateCheck').contains('Stored entry of this notification returned: false')
    }

    @Test
    @DisplayName('with ISN Enable Logging = false the duplicate check writes no attachment')
    void duplicateCheckAttachmentOff() {
        def r = IsnFlows.process(sample(NOTIFICATION), [parameters: ['ISN Enable Logging': 'false']])
        assert r.log.attachment('ISNDuplicateCheck') == null
    }

    @Test
    @DisplayName('a timestamp header on the Get result still marks a duplicate, whatever the body holds')
    void duplicateFromHeaderOnly() {
        def r = IsnFlows.process(sample(NOTIFICATION), [dedup: { String k -> 'not json' }])
        assert r.outcome == 'duplicate'
    }

    @Test
    @DisplayName('a miss leaves the incoming body in place (as a Data Store Get with ignore-not-found does); the flow still treats it as new')
    void missLeavesBody() {
        def r = IsnFlows.process(sample(NOTIFICATION), [dedup: { String k -> null }])
        assert r.message.getProperty('ISN_IsDuplicate') == 'false' && r.outcome == 'posted'
    }

    @Test
    @DisplayName('a different NotificationId or a different updatedTime gives a different dedup key; the same pair gives the same key')
    void dedupKeys() {
        def key = { String body -> IsnFlows.process(body, [rfc: { b, req -> throw new IllegalStateException('stop') }]).message.getProperty('ISN_DedupKey') }
        def a = key(sample(NOTIFICATION))
        assert a == key(sample(NOTIFICATION)) && a == key(sample(REJECTED))
        assert a != key(notification { it.NotificationMetadata.NotificationId = 'other-id' })
        assert a != key(notification { it.Payload.inboundShipmentReceiptNotification.updatedTime = '1793692899000000' })
    }

    @Test
    @DisplayName('when R3 ends in a technical error at the GETLIST call, its body is the GETLIST request, not the notification (the notification is in ISN_OriginalBody)')
    void bodyAtErrorIsTheRequest() {
        def r = IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> throw new IOException('made-up: not reachable') }])
        assert r.outcome == 'error' && r.message.getBody(String).contains('<rfc:BAPI_DELIVERY_GETLIST')
        assert r.message.getProperty('ISN_OriginalBody') == sample(NOTIFICATION)
    }

    // ================================================================================================ not relevant

    @Test
    @DisplayName('another NotificationType is ignored at "Relevant?"; no SAP call')
    void otherType() {
        def r = IsnFlows.process(notification { it.NotificationType = 'INBOUND_SHIPMENT_STATUS_CHANGE' })
        assert r.outcome == 'ignored' && lastDecision(r) == 'Relevant? -> Ignored'
        assert r.sapReads.isEmpty() && r.sapWrites.isEmpty() && r.dlq == null
    }

    @Test
    @DisplayName('a blank externalReferenceId (a shipment this accelerator did not create) is ignored')
    void noExternalReference() {
        def r = IsnFlows.process(notification { it.Payload.inboundShipmentReceiptNotification.externalReferenceId = '' })
        assert r.outcome == 'ignored' && r.sapReads.isEmpty()
    }

    @Test
    @DisplayName('a numeric externalReferenceId shorter than 10 digits is padded with zeros for the GETLIST request')
    void padsDelivery() {
        def r = IsnFlows.process(notification { it.Payload.inboundShipmentReceiptNotification.externalReferenceId = '80018967' })
        assert r.sapReads[0].request.contains('<DELIV_NUMB_LOW>0080018967</DELIV_NUMB_LOW>')
    }

    // ================================================================================================ quantities (variants of the happy path)

    @Test
    @DisplayName('quantity: totalAmount is posted (accepted 3 + damaged 2 = total 5 gives 5.000); a delta posted as 101 each time')
    void totalIsPosted() {
        def r = IsnFlows.process(notification { amounts(it, '5.0', '3.0', '2.0') })
        assert r.outcome == 'posted' && r.sapWrites[0].contains('<ENTRY_QNT>5.000</ENTRY_QNT>') && r.sapWrites[0].contains('<MOVE_TYPE>101</MOVE_TYPE>')
    }

    @Test
    @DisplayName('quantity: a second notification with a later updatedTime and 2 more units posts only 2.000 (the notification is a delta)')
    void secondNotificationIsDelta() {
        def r = IsnFlows.process(notification {
            it.Payload.inboundShipmentReceiptNotification.updatedTime = '1793692958000000'; it.NotificationMetadata.NotificationId = 'second'
            amounts(it, '2.0', '2.0', '0.0') })
        assert r.outcome == 'posted' && r.sapWrites[0].contains('<ENTRY_QNT>2.000</ENTRY_QNT>')
    }

    @Test
    @DisplayName('quantity: a negative total posts the absolute value as movement type 102')
    void negative() {
        def r = IsnFlows.process(notification { amounts(it, '-5.0', '-5.0', '0.0') })
        assert r.outcome == 'posted'
        assert r.sapWrites[0].contains('<MOVE_TYPE>102</MOVE_TYPE>') && r.sapWrites[0].contains('<ENTRY_QNT>5.000</ENTRY_QNT>')
    }

    @Test
    @DisplayName('quantity: total 0 posts nothing; no BAPI_GOODSMVT_CREATE call and no dedup entry')
    void zero() {
        def r = IsnFlows.process(notification { amounts(it, '0.0', '0.0', '0.0') })
        assert r.outcome == 'nothing-to-post' && r.sapWrites.isEmpty() && r.dataStoreEntry == null && r.dlq == null
    }

    @Test
    @DisplayName('a SKU that is not on the delivery is skipped; nothing is posted and nothing is parked')
    void unknownSku() {
        def r = IsnFlows.process(notification { unit(it).productIdentifier.amazonSku = 'XX99' })
        assert r.outcome == 'nothing-to-post' && r.sapWrites.isEmpty() && r.dlq == null
    }

    @Test
    @DisplayName('two notification lines for two delivery items post both in one BAPI_GOODSMVT_CREATE')
    void twoLines() {
        def dlv = sample(IsnFlows.DELIVERY_RESPONSE)
        def item = (dlv =~ /(?s)<ET_DELIVERY_ITEM><item>.*?<\/item><\/ET_DELIVERY_ITEM>/)[0]
        def second = item.replace('<POSNR>000001</POSNR>', '<POSNR>000002</POSNR>').replace('<MATNR>TG60</MATNR>', '<MATNR>TG61</MATNR>').replace('<VGPOS>000010</VGPOS>', '<VGPOS>000020</VGPOS>')
        def twoItems = dlv.replace(item, item.replace('</item></ET_DELIVERY_ITEM>', '</item>' + second.replace('<ET_DELIVERY_ITEM>', '')))
        def r = IsnFlows.process(notification {
            def u2 = new JsonSlurper().parseText(JsonOutput.toJson(unit(it))); u2.productIdentifier.amazonSku = 'TG61'
            it.Payload.inboundShipmentReceiptNotification.unitSummaries << u2 },
            [rfc: { b, req -> b == 'BAPI_DELIVERY_GETLIST' ? twoItems : sample(IsnFlows.GR_RESPONSE) }])
        assert r.outcome == 'posted' && r.sapWrites.size() == 1
        def items = new XmlSlurper().parseText(r.sapWrites[0]).GOODSMVT_ITEM.item
        assert items.size() == 2 && items*.MATERIAL*.text() == ['TG60', 'TG61'] && items*.PO_ITEM*.text() == ['00010', '00020'] && items*.DELIV_ITEM*.text() == ['000001', '000002']
    }

    // ================================================================================================ parked (variants of the happy path; the recorded rejection is isn-02 above)

    static void assertParked(r, String errorPart, String body = sample(NOTIFICATION), String delivery = '0080018967') {
        assert r.outcome == 'parked' && r.dataStoreEntry == null
        assert r.dlq.headers.ISN_ErrorText.toString().contains(errorPart) : r.dlq.headers.ISN_ErrorText
        assert r.dlq.headers.ISN_Delivery == delivery && r.dlq.headers.ISN_DedupKey ==~ /[A-Z2-7]{20}/
        assert r.dlq.body == body                                            // the original notification is parked, for a replay
        assertMail(r, errorPart, delivery)
    }

    /** A functional rejection sends one email to the default UIB address, with the reason, the delivery and the identifiers; no payload. */
    static void assertMail(r, String reason, String delivery = '0080018967') {
        assert r.mailError == null && r.email != null
        assert r.email.to == 'alerts@example.com' && r.email.from == 'alerts@example.com'
        assert r.email.subject == '[UIB ISN] Notification rejected: delivery ' + delivery
        assert r.email.body.contains(reason) && r.email.body.contains('Delivery:        ' + delivery)
        assert r.email.body.contains('NotificationId:  00482a49-3a6f-537b-85a2-8bb1d184ad45015') && r.email.body.contains('Dedup key:       ' + r.message.getProperty('ISN_DedupKey'))
        assert !r.email.body.contains('unitSummaries') && !r.email.body.contains('amazonSku')
    }

    @Test
    @DisplayName('delivery not found (no ET_DELIVERY_HEADER row): parked with the delivery number in the text')
    void deliveryNotFound() {
        def empty = sample(IsnFlows.DELIVERY_RESPONSE).replaceAll(/(?s)<ET_DELIVERY_HEADER>.*?<\/ET_DELIVERY_HEADER>/, '<ET_DELIVERY_HEADER/>')
        def r = IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> empty }])
        assertParked(r, 'Delivery 0080018967 not found in SAP')
        assert lastDecision(r) == 'Delivery Found? -> Rejected' && r.sapWrites.isEmpty()
    }

    @Test
    @DisplayName('GETLIST RETURN with an E row: parked with the SAP message')
    void deliveryReturnError() {
        def err = sample(IsnFlows.DELIVERY_RESPONSE).replace('<RETURN/>', '<RETURN><item><TYPE>E</TYPE><ID>VL</ID><NUMBER>001</NUMBER><MESSAGE>made-up test message</MESSAGE></item></RETURN>')
        assertParked(IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> err }]), 'E VL/001 made-up test message')
    }

    @Test
    @DisplayName('a delivery with packaging items only (PSTYV HUPM) is parked as having no items')
    void packagingOnly() {
        def hupm = sample(IsnFlows.DELIVERY_RESPONSE).replace('<PSTYV>NLN</PSTYV>', '<PSTYV>HUPM</PSTYV>')
        assertParked(IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> hupm }]), 'has no items')
    }

    @Test
    @DisplayName('a SKU on two delivery items is parked (ambiguous), before any BAPI_GOODSMVT_CREATE call')
    void ambiguousSku() {
        def dlv = sample(IsnFlows.DELIVERY_RESPONSE)
        def item = (dlv =~ /(?s)<ET_DELIVERY_ITEM><item>.*?<\/item><\/ET_DELIVERY_ITEM>/)[0]
        def twice = dlv.replace(item, item.replace('</item></ET_DELIVERY_ITEM>', '</item>' + item.replace('<ET_DELIVERY_ITEM>', '').replace('<POSNR>000001</POSNR>', '<POSNR>000002</POSNR>')))
        def r = IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> twice }])
        assertParked(r, 'SKU TG60 is on more than one delivery item')
        assert lastDecision(r) == 'Anything To Post? -> Rejected' && r.sapWrites.isEmpty()
    }

    @Test
    @DisplayName('an updatedTime that is not a date is parked before the BAPI call')
    void badUpdatedTime() {
        def bad = notification { it.Payload.inboundShipmentReceiptNotification.updatedTime = 'yesterday' }
        def r = IsnFlows.process(bad)
        assertParked(r, "updatedTime 'yesterday' is not an ISO date-time or a Unix timestamp", bad)
        assert r.sapWrites.isEmpty()
    }

    @Test
    @DisplayName('BAPI_GOODSMVT_CREATE with an E row and no material document: parked with the SAP rows; no dedup entry, so a replay is accepted')
    void grError() {
        def err = sample(IsnFlows.GR_RESPONSE).replace('<MAT_DOC>5000001841</MAT_DOC>', '<MAT_DOC/>').replace('<MATERIALDOCUMENT>5000001841</MATERIALDOCUMENT>', '<MATERIALDOCUMENT/>')
            .replace('<RETURN/>', '<RETURN><item><TYPE>E</TYPE><ID>M7</ID><NUMBER>001</NUMBER><MESSAGE>made-up test message</MESSAGE></item></RETURN>')
        def r = IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> b == 'BAPI_DELIVERY_GETLIST' ? sample(IsnFlows.DELIVERY_RESPONSE) : err }])
        assertParked(r, 'Goods receipt not posted for delivery 0080018967: E M7/001 made-up test message')
        assert lastDecision(r) == 'Posted? -> Rejected' && r.sapWrites.size() == 1
    }

    @Test
    @DisplayName('BAPI_GOODSMVT_CREATE without a material document and without an E row: parked as "no material document returned"')
    void grNoDocument() {
        def none = sample(IsnFlows.GR_RESPONSE).replace('<MATERIALDOCUMENT>5000001841</MATERIALDOCUMENT>', '<MATERIALDOCUMENT/>')
        assertParked(IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> b == 'BAPI_DELIVERY_GETLIST' ? sample(IsnFlows.DELIVERY_RESPONSE) : none }]),
                     'no material document returned')
    }

    @Test
    @DisplayName('a connection error on the SAP call ends the run at Error End (R2 retries, then parks); nothing is written, no dedup entry')
    void rfcConnectionError() {
        def r = IsnFlows.process(sample(NOTIFICATION), [rfc: down])
        assert r.outcome == 'error' && r.error.message.contains('not reachable')
        assert r.dataStoreEntry == null && r.dlq == null
    }

    @Test
    @DisplayName('a body that is not JSON ends at Error End')
    void notJson() {
        def r = IsnFlows.process('not json')
        assert r.outcome == 'error' && r.dataStoreEntry == null
    }

    // ================================================================================================ configuration

    @Test
    @DisplayName('Set ISN Config gives the posting parameters of parameters.prop: GM code 01, movement 101 and 102, indicator B, storage location 0002, mode today')
    void config() {
        def r = IsnFlows.process(sample(NOTIFICATION))
        def p = { String k -> r.message.getProperty(k) }
        assert p('ISN GM Code') == '01' && p('ISN Movement Type') == '101' && p('ISN Reversal Movement Type') == '102'
        assert p('ISN Movement Indicator') == 'B' && p('ISN Default Storage Location') == '0002' && p('ISN Posting Date Mode') == 'today'
    }

    @Test
    @DisplayName('a changed storage location parameter reaches STGE_LOC')
    void storageLocation() {
        def r = IsnFlows.process(sample(NOTIFICATION), [parameters: ['ISN Default Storage Location': '0001']])
        assert r.sapWrites[0].contains('<STGE_LOC>0001</STGE_LOC>')
    }

    // ================================================================================================ the Monitor reference

    @Test
    @DisplayName('SAP_ApplicationID is the delivery number from externalReferenceId on every kind of run: posted and ignored and nothing to post and technical error (0080018967), parked and duplicate (0080018971)')
    void applicationIdOnEveryRun() {
        def runs = [
            [IsnFlows.process(sample(NOTIFICATION)), '0080018967'],
            [IsnFlows.process(sample(REJECTED), [rfc: rejectedRfc]), '0080018971'],
            [IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> expected(ENTRY) }, hitHeader: null]), '0080018971'],
            [IsnFlows.process(notification { it.NotificationType = 'OTHER' }), '0080018967'],
            [IsnFlows.process(notification { unit(it).productIdentifier.amazonSku = 'XX99' }), '0080018967'],
            [IsnFlows.process(sample(NOTIFICATION), [rfc: down]), '0080018967']]
        assert runs*.get(0)*.outcome == ['posted', 'parked', 'duplicate', 'ignored', 'nothing-to-post', 'error']
        runs.each { run, id ->
            assert run.message.getHeader('SAP_ApplicationID') == id : run.outcome
            assert run.message.getProperty('ISN_ApplicationId') == id
        }
    }

    @Test
    @DisplayName('a numeric externalReferenceId shorter than 10 digits is padded the same way as the delivery number; a non-numeric one is kept; none or an unreadable body sets no header and raises no error')
    void applicationIdFormats() {
        assert IsnFlows.process(notification { it.Payload.inboundShipmentReceiptNotification.externalReferenceId = '80018967' }).message.getHeader('SAP_ApplicationID') == '0080018967'
        assert IsnFlows.process(notification { it.Payload.inboundShipmentReceiptNotification.externalReferenceId = ' 0080018967 ' }).message.getHeader('SAP_ApplicationID') == '0080018967'
        assert IsnFlows.process(notification { it.Payload.inboundShipmentReceiptNotification.externalReferenceId = 'ABC-1' }).message.getHeader('SAP_ApplicationID') == 'ABC-1'
        assert IsnFlows.process(notification { it.Payload.inboundShipmentReceiptNotification.externalReferenceId = '' }).message.getHeader('SAP_ApplicationID') == null
        def bad = IsnFlows.process('not json')
        assert bad.message.getHeader('SAP_ApplicationID') == null && bad.outcome == 'error'
    }

    @Test
    @DisplayName('the header is set again before checkDuplicate can reject a duplicate, so it survives a Data Store step that drops it (the tenant keeps it, see entryFoundIsOnBoth)')
    void applicationIdAfterDataStoreGet() {
        def r = IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> expected(ENTRY) }, hitHeader: null])
        assert r.outcome == 'duplicate' && r.message.getHeader('SAP_ApplicationID') == '0080018971'
        def m = message(sample(DUPLICATE))
        run('isn', 'process', 'computeDedupKey.groovy', 'computeDedupKey', m)
        m.getHeaders().remove('SAP_ApplicationID')                                                     // what a step that drops headers would do
        try { run('isn', 'process', 'checkDuplicate.groovy', 'checkDuplicate', m) } catch (IllegalStateException ignored) { }
        assert m.getHeader('SAP_ApplicationID') == '0080018971'
    }

    // ================================================================================================ the rejection email (variants; the recorded email is isn02EmailEqualsReceived)

    @Test
    @DisplayName('a reason with several SAP rows is shown one row per line in the email')
    void rejectionMailRows() {
        def err = sample(IsnFlows.GR_RESPONSE).replace('<MATERIALDOCUMENT>5000001841</MATERIALDOCUMENT>', '<MATERIALDOCUMENT/>')
            .replace('<RETURN/>', '<RETURN><item><TYPE>E</TYPE><ID>M7</ID><NUMBER>001</NUMBER><MESSAGE>made-up first</MESSAGE></item><item><TYPE>E</TYPE><ID>M7</ID><NUMBER>002</NUMBER><MESSAGE>made-up second</MESSAGE></item></RETURN>')
        def r = IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> b == 'BAPI_DELIVERY_GETLIST' ? sample(IsnFlows.DELIVERY_RESPONSE) : err }])
        assert r.email.body.contains('Reason:\n  Goods receipt not posted for delivery 0080018967: E M7/001 made-up first\n  E M7/002 made-up second\n')
    }

    @Test
    @DisplayName('the email is sent for each functional rejection (delivery not found, ambiguous SKU, bad updatedTime), not for a post, an ignored notification, a duplicate or a technical error')
    void mailOnlyForRejections() {
        def empty = sample(IsnFlows.DELIVERY_RESPONSE).replaceAll(/(?s)<ET_DELIVERY_HEADER>.*?<\/ET_DELIVERY_HEADER>/, '<ET_DELIVERY_HEADER/>')
        assert IsnFlows.process(sample(NOTIFICATION), [rfc: { b, req -> empty }]).email != null
        assert IsnFlows.process(notification { it.Payload.inboundShipmentReceiptNotification.updatedTime = 'yesterday' }).email != null
        assert IsnFlows.process(sample(NOTIFICATION)).email == null                                                                  // posted
        assert IsnFlows.process(notification { it.NotificationType = 'OTHER' }).email == null                                        // ignored
        assert IsnFlows.process(notification { unit(it).productIdentifier.amazonSku = 'XX99' }).email == null                        // nothing to post
        assert IsnFlows.process(sample(NOTIFICATION), [dedup: { String k -> 'not json' }]).email == null                              // duplicate
        assert IsnFlows.process(sample(NOTIFICATION), [rfc: down]).email == null                                                      // technical error: R2 retries
    }

    @Test
    @DisplayName('ISN Alerts Enabled = false, or a blank ISN Alert Mail To, sends no email; the message is still parked')
    void alertsOff() {
        [['ISN Alerts Enabled': 'false'], ['ISN Alert Mail To': '']].each { params ->
            def r = IsnFlows.process(sample(REJECTED), [rfc: rejectedRfc, parameters: params])
            assert r.outcome == 'parked' && r.dlq != null && r.email == null && r.branches.last() == 'Send? -> No' : params
        }
    }

    @Test
    @DisplayName('a failure of the Send Mail step never stops the caller: the message stays parked in the DLQ and the run ends as parked')
    void mailFailureIsSwallowed() {
        def r = IsnFlows.process(sample(REJECTED), [rfc: rejectedRfc, mail: { Map x -> throw new IOException('made-up: SMTP not reachable') }])
        assert r.outcome == 'parked' && r.dlq != null && r.email == null && r.mailError.message.contains('SMTP')
    }

    @Test
    @DisplayName('the alert parameters have the values the UIB Plan and Shipment flows have today: sender, recipient, SMTP address, credential alias')
    void sameDefaultsAsUib() {
        def isn = parameters('isn', 'process')
        [parameters('plan', 'submit'), parameters('shipment', 'submit')].each { uib ->
            assert isn.getProperty('ISN Alert Mail From') == uib.getProperty('alertMailFrom')
            assert isn.getProperty('ISN Alert Mail To') == uib.getProperty('alertMailToFunctional')
            assert isn.getProperty('ISN SMTP Address') == uib.getProperty('smtpAddress')
            assert isn.getProperty('ISN Alert Credential Name') == uib.getProperty('alertCredentialName')
        }
        assert isn.getProperty('ISN Alert Mail To') == 'alerts@example.com' && isn.getProperty('ISN Alerts Enabled') == 'true'
    }

    @Test
    @DisplayName('R3 structure: Park In DLQ sends to the DLQ, then calls Notify Alert, then ends; the Mail receiver reads the subject, sender and recipient from the headers the script sets')
    void parkThenNotifyStructure() {
        def m = new com.amazon.mcf.inbound.test.IflowModel('isn', 'process')
        def flows = m.doc.'**'.findAll { it.name() == 'bpmn2:sequenceFlow' }.collect { [it.@sourceRef.text(), it.@targetRef.text()] }
        assert ['ST_SendDLQ', 'PC_Notify'] in flows && ['PC_Notify', 'LS_End'] in flows && !(['ST_SendDLQ', 'LS_End'] in flows)
        assert m.values('subject') == ['${header.CamelEmailSubject}'] as Set && m.values('from') == ['${header.CamelMailFrom}'] as Set
        assert m.values('to') == ['${header.CamelMailTo}'] as Set && m.values('body').contains('${in.body}')
        assert m.values('server') == ['smtp.gmail.com:587'] as Set && m.values('user') == ['EmailAlert'] as Set
    }
}
