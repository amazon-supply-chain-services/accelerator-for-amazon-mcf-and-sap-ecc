package com.amazon.mcf.ice.test.ice

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.xml.XmlSlurper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

import java.security.MessageDigest

import static com.amazon.mcf.ice.test.TestSupport.*
import static org.junit.jupiter.api.DynamicTest.dynamicTest

/**
 * ICE R3 "Receive Inventory Change Event from Amazon MCF To ECC" (IceFlows.process): the real scripts in the .iflw step order, the Value Mapping read from
 * the shipped artifact (with the one row the tenant changed), the Data Store, the RFC call and the DLQ replaced by stand-ins.
 *
 * Scenarios recorded on the tenant (SOURCES.md):
 *   ice-01 happy path           ChangeId ...ad556, FOUND|FC_PROCESS|FC|DEFECTIVE, SKU TG60, material document 4900000121/2026, dedup key NPB3LMX7MK3H7NYUAXBM
 *   ice-02 duplicate event      the same event again: rejected with an error naming the key and the material document
 *   ice-03 no Value Mapping     TransactionType FOUND123 (no entry): ignored quietly, ChangeId ...ad557, dedup key TINQYNPU2WLF6IJFTFHC
 *   ice-04 SAP rejects          SKU TG602, E M3/351 "Material TG602 not maintained in plant 1200": parked in the DLQ, no email
 * A = recorded; V = a variant built inside the test from a recorded text (not stored as a file); D = derived (synth_ file, SOURCES_SYNTH.md).
 */
class ReceiveIceEventTest {

    static final String E01 = 'ice/process/actual_ice-01_incoming_event.json'
    static final String E02 = 'ice/process/actual_ice-02_incoming_event.json'
    static final String E03 = 'ice/queue/actual_ice-03_r2_incoming_event.json'
    static final String E04 = 'ice/process/actual_ice-04_incoming_event.json'
    static final String RESP01 = 'ice/process/actual_ice-01_goods_movement_response.xml'
    static final String RESP04 = 'ice/process/actual_ice-04_goods_movement_response_rejected.xml'
    static final String KEY01 = 'NPB3LMX7MK3H7NYUAXBM'      // base32(SHA-256('a0c5...ad556|a0c5...ad4'))[0:20], also computed independently in key() below
    static final String KEY03 = 'TINQYNPU2WLF6IJFTFHC'      // ChangeId ...ad557: ice-03 and ice-04 share it
    static final String CHANGE01 = 'a0c5ce82d66e0d32079fbc321db8fde05ad556'
    static final String CHANGE03 = 'a0c5ce82d66e0d32079fbc321db8fde05ad557'
    static final String EVENTID = 'a0c5ce82d66e0d32079fbc321db8fde05ad4'

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    // ------------------------------------------------------------------------------------------------ helpers

    static String today() { new Date().format('yyyyMMdd', TimeZone.getTimeZone('UTC')) }

    /** A recorded BAPI request with the posting date of the recording (the day the tester ran it) replaced by the day the test runs. */
    static String requestOf(String path) { normalizeXml(expected(path).replace('<PSTNG_DATE>20261125</PSTNG_DATE>', "<PSTNG_DATE>${today()}</PSTNG_DATE>")) }

    static List<String> lines(String text) { text.readLines()*.trim().findAll { it } }

    static Set<String> headerNames(String attachment) {
        (attachment =~ /Headers after Data Store Get: \[(.*)\]/)[0][1].split(', ') as Set
    }

    /** A recorded event changed by the closure (on the parsed map), as JSON text. */
    static String variant(String path, Closure change) {
        def e = new JsonSlurper().parseText(sample(path))
        change(e)
        JsonOutput.toJson(e)
    }

    static Map tx(Map event) { event.data.InventoryLevelChangeTransaction }

    /** The dedup key as the design defines it, computed here independently of computeDedupKey.groovy: base32(SHA-256(ChangeId|EventId))[0:20]. */
    static String key(String changeId, String eventId) {
        byte[] d = MessageDigest.getInstance('SHA-256').digest((changeId + '|' + eventId).getBytes('UTF-8'))
        def alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
        def sb = new StringBuilder(); int buf = 0, bits = 0
        d.each { b -> buf = (buf << 8) | (b & 0xFF); bits += 8; while (bits >= 5) { sb.append(alphabet.charAt((buf >> (bits - 5)) & 0x1F)); bits -= 5 } }
        if (bits > 0) sb.append(alphabet.charAt((buf << (5 - bits)) & 0x1F))
        sb.substring(0, 20)
    }

    static def req(def r) { new XmlSlurper().parseText(r.sapWrites[0]) }

    static Closure rejectedRfc = { String request -> sample(RESP04) }

    /** The run of the happy-path event, and its stored entry as the Data Store would hand it back. */
    static Closure dedupOf(String entry) { { String k -> k == KEY01 ? entry : null } }

    // ================================================================================================ ice-01: the happy path

    @Test
    @DisplayName('ice-01: the recorded event gives the recorded GoodsMovementRequest (MOVE_TYPE 322 from the tenant table, PSTNG_DATE = the day the test runs) and posts material document 4900000121/2026')
    void ice01Request() {
        def r = IceFlows.process(sample(E01))
        assert r.outcome == 'posted' && r.error == null && r.dlq == null
        assert r.sapWrites.size() == 1
        assert normalizeXml(r.sapWrites[0]) == requestOf('ice/process/actual_ice-01_goods_movement_request.xml')
        assert r.branches == ['Already Processed? -> New', 'Any Mapped Items? -> Post', 'Posted? -> Posted']
        assert r.message.getProperty('ICE_MaterialDocument') == '4900000121' && r.message.getProperty('ICE_MaterialDocumentYear') == '2026'
    }

    @Test
    @DisplayName('ice-01: the dedup key of the event is NPB3LMX7MK3H7NYUAXBM (SHA-256 of ChangeId|EventId, base32, 20 characters; computed again inside the test) and is REF_DOC_NO and the key of the recorded ICEDuplicateCheck')
    void ice01DedupKey() {
        assert key(CHANGE01, EVENTID) == KEY01 && key(CHANGE03, EVENTID) == KEY03
        def r = IceFlows.process(sample(E01))
        assert r.message.getProperty('ICE_DedupKey') == KEY01 && req(r).GOODSMVT_HEADER.REF_DOC_NO.text() == KEY01
        assert expected('ice/process/actual_ice-01_duplicate_check_attachment.txt').startsWith('Dedup key: ' + KEY01)
    }

    @Test
    @DisplayName('ice-01: the attachments equal the recorded ones: ICEMappingResult, the first four lines of ICEDuplicateCheck and its header names, ICEIncoming (the event), GoodsMovementRequest and GoodsMovementResponse')
    void ice01Attachments() {
        def r = IceFlows.process(sample(E01))
        assert lines(r.log.attachment('ICEMappingResult')) == lines(expected('ice/process/actual_ice-01_mapping_result_attachment.txt'))
        def recorded = expected('ice/process/actual_ice-01_duplicate_check_attachment.txt')
        assert lines(r.log.attachment('ICEDuplicateCheck'))[0..3] == lines(recorded)[0..3]
        assert headerNames(r.log.attachment('ICEDuplicateCheck')) == headerNames(recorded)
        assert r.log.attachment('ICEIncoming') == sample(E01)
        assert normalizeXml(r.log.attachment('GoodsMovementRequest')) == requestOf('ice/process/actual_ice-01_goods_movement_request.xml')
        assert r.log.attachment('GoodsMovementResponse') == sample(RESP01)
        assert r.log.attachment('ICERejected') == null
    }

    @Test
    @DisplayName('ice-01: the entry written after the post holds changeId, eventId, occurredAt and material document 4900000121/2026; the derived file synth_ice-02_dedup_entry.json is that entry')
    void ice01DedupEntry() {
        def r = IceFlows.process(sample(E01))
        assertJsonEquals(sample(IceFlows.ENTRY), r.dataStoreEntry, 'dedup entry')
        assert r.dataStoreEntry == sample(IceFlows.ENTRY).trim()
        assert new JsonSlurper().parseText(r.dataStoreEntry).with { [it.changeId, it.eventId, it.occurredAt] } == [CHANGE01, EVENTID, '2026-11-13T03:24:05Z']
    }

    @Test
    @DisplayName('ice-01: Monitor reference: SAP_ApplicationID is the first SKU of the first item, TG60 (header and property ICE_ApplicationId); the ICEDuplicateCheck run lists the header after the Data Store Get')
    void ice01ApplicationId() {
        def r = IceFlows.process(sample(E01))
        assert r.message.getHeader('SAP_ApplicationID') == 'TG60' && r.message.getProperty('ICE_ApplicationId') == 'TG60'
        assert 'SAP_ApplicationID' in headerNames(r.log.attachment('ICEDuplicateCheck'))
    }

    @Test
    @DisplayName('ice-01: DOC_DATE 20261113 comes from OccurredAt; posting date mode "today" gives the day of the run, mode "occurred" gives PSTNG_DATE = DOC_DATE = 20261113')
    void postingDate() {
        def x = req(IceFlows.process(sample(E01)))
        assert x.GOODSMVT_HEADER.DOC_DATE.text() == '20261113' && x.GOODSMVT_HEADER.PSTNG_DATE.text() == today()
        def y = req(IceFlows.process(sample(E01), [parameters: ['ICE_Posting_Date_Mode': 'occurred']]))
        assert y.GOODSMVT_HEADER.DOC_DATE.text() == '20261113' && y.GOODSMVT_HEADER.PSTNG_DATE.text() == '20261113'
    }

    @Test
    @DisplayName('the shipped Value Mapping gives MOVE_TYPE 908 and MOVE_REAS 0001 for FOUND|FC_PROCESS|FC|DEFECTIVE|+; the tenant runs recorded 322 and no reason (a tenant change to that row)')
    void shippedTableDiffersFromTheTenantOnOneRow() {
        def item = { r -> req(r).GOODSMVT_ITEM.item }
        def shipped = item(IceFlows.process(sample(E01), [vm: 'shipped'])), tenant = item(IceFlows.process(sample(E01)))
        assert shipped.MOVE_TYPE.text() == '908' && shipped.MOVE_REAS.text() == '0001'
        assert tenant.MOVE_TYPE.text() == '322' && tenant.MOVE_REAS.size() == 0
    }

    @Test
    @DisplayName('R3 configuration: plant, storage location, GM code, unit and header text of the request come from the six ICE_ parameters of the Configure tab')
    void configuration() {
        def x = req(IceFlows.process(sample(E01), [parameters: ['ICE_Default_Plant': '1300', 'ICE_Default_Storage_Location': '0005', 'ICE_Default_GM_Code': '06',
                                                                 'ICE_Entry_UOM': 'PC', 'ICE_Default_Header_Text': 'Test header']]))
        assert x.GOODSMVT_ITEM.item.PLANT.text() == '1300' && x.GOODSMVT_ITEM.item.STGE_LOC.text() == '0005' && x.GOODSMVT_CODE.GM_CODE.text() == '06'
        assert x.GOODSMVT_ITEM.item.ENTRY_UOM.text() == 'PC' && x.GOODSMVT_HEADER.HEADER_TXT.text() == 'Test header'
    }

    // ================================================================================================ ice-02: the duplicate event

    @Test
    @DisplayName('ice-02: the same event again, with the entry the first run wrote: rejected with an error naming the key and material document 4900000121/2026; no SAP call, no mapping, no DLQ message')
    void ice02Duplicate() {
        def r = IceFlows.process(sample(E02), [dedup: dedupOf(sample(IceFlows.ENTRY).trim())])
        assert r.outcome == 'duplicate' && r.sapWrites.isEmpty() && r.dlq == null && r.dataStoreEntry == null
        assert r.error instanceof IllegalStateException
        assert r.error.message == "Duplicate event rejected: dedup key ${KEY01}, ChangeId ${CHANGE01}, EventId ${EVENTID}, already posted as material document 4900000121/2026".toString()
        assert r.branches.isEmpty()                                           // the script throws before the router
        assert r.log.attachment('ICEMappingResult') == null && r.log.attachment('GoodsMovementRequest') == null
    }

    @Test
    @DisplayName('ice-02: the error text is inside the recorded R3 Last Error, R3 Exception Cause and R2 Exception Message, so it reaches R2 unchanged; the recorded text ends "@ line 65 in checkDuplicate.groovy"')
    void ice02ErrorEqualsTheRecordedTexts() {
        def r = IceFlows.process(sample(E02), [dedup: dedupOf(sample(IceFlows.ENTRY).trim())])
        def text = r.error.message
        ['ice/process/actual_ice-02_r3_last_error.txt', 'ice/process/actual_ice-02_r3_exception_cause.txt', 'ice/queue/actual_ice-02_r2_exception_message.txt',
         'ice/queue/actual_ice-02_r2_exception_cause.txt'].each { f -> assert expected(f).contains(text) : f }
        assert expected('ice/queue/actual_ice-02_r2_exception_message.txt').trim() == 'java.lang.Exception: java.lang.IllegalStateException: ' + text + '@ line 65 in checkDuplicate.groovy'
        assert expected('ice/process/actual_ice-02_r3_last_error.txt').trim().startsWith('javax.script.ScriptException: java.lang.Exception: java.lang.IllegalStateException: ' + text)
    }

    @Test
    @DisplayName('ice-02: the recorded stack trace runs from the JMS listener (R2) over ProcessDirect into R3 and ends in checkDuplicate.groovy line 65; line 65 of the local script is the throw, so the tenant runs this version')
    void ice02StackTraceMatchesTheLocalScript() {
        def trace = expected('ice/process/actual_ice-02_r3_stacktrace.txt')
        assert trace.contains('EndpointMessageListener.onMessage') && trace.contains('ProcessDirectProducer.process') && trace.contains('checkDuplicate__Script.groovy:65')
        assert expected('ice/queue/actual_ice-02_r2_stacktrace.txt') == trace
        def local = scriptFile('ice', 'process', 'checkDuplicate.groovy').readLines()
        assert local[64].contains('throw new IllegalStateException(duplicateText(message, entry))') : local[64]
    }

    @Test
    @DisplayName('ice-02: the ICEDuplicateCheck lines equal the recorded attachment (Duplicate: true, stored entry returned, no matched header) and the header names are the recorded hit set with SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt')
    void ice02DuplicateCheckLines() {
        def r = IceFlows.process(sample(E02), [dedup: dedupOf(sample(IceFlows.ENTRY).trim())])
        def recorded = expected('ice/process/actual_ice-02_duplicate_check_attachment.txt')
        assert lines(r.log.attachment('ICEDuplicateCheck'))[0..3] == lines(recorded)[0..3]
        assert headerNames(r.log.attachment('ICEDuplicateCheck')) == headerNames(recorded)
        assert headerNames(recorded) - headerNames(expected('ice/process/actual_ice-01_duplicate_check_attachment.txt')) == ['SAP_DataStoreCreatedAt', 'SAP_DataStoreExpiresAt'] as Set
    }

    @Test
    @DisplayName('ice-02: the pasted "Exception Message" of R3 is the ICEDuplicateCheck text (not an exception message); the recorded file and the harness attachment agree on it')
    void ice02ExceptionMessageIsTheAttachment() {
        def pasted = expected('ice/process/actual_ice-02_r3_exception_message.txt')
        def r = IceFlows.process(sample(E02), [dedup: dedupOf(sample(IceFlows.ENTRY).trim())])
        assert lines(pasted) == lines(expected('ice/process/actual_ice-02_duplicate_check_attachment.txt'))
        assert lines(pasted)[0..3] == lines(r.log.attachment('ICEDuplicateCheck'))[0..3]
    }

    @Test
    @DisplayName('ice-02: the entry belongs to the first run: its ChangeId and EventId are those of the event and its material document is the one in the ice-01 response')
    void ice02EntryBelongsToTheFirstRun() {
        def entry = new JsonSlurper().parseText(sample(IceFlows.ENTRY))
        def e = tx(new JsonSlurper().parseText(sample(E01)))
        def response = new XmlSlurper().parseText(sample(RESP01).replaceFirst(/^\s*<\?xml[^>]*\?>/, ''))
        assert entry.changeId == e.ChangeId && entry.eventId == e.Items[0].EventId && entry.occurredAt == e.OccurredAt
        assert entry.materialDocument == response.MATERIALDOCUMENT.text() && entry.materialDocumentYear == response.MATDOCUMENTYEAR.text()
        assert sample(E01) == sample(E02)                                      // the duplicate is the same text
    }

    @Test
    @DisplayName('a duplicate of a run in the harness: the entry the happy-path run wrote makes a second delivery of the same event a duplicate, naming material document 4900000121/2026')
    void duplicateOfAPostedRun() {
        def first = IceFlows.process(sample(E01))
        def second = IceFlows.process(sample(E02), [dedup: dedupOf(first.dataStoreEntry)])
        assert first.outcome == 'posted' && second.outcome == 'duplicate' && second.error.message.endsWith('already posted as material document 4900000121/2026')
        assert second.sapWrites.isEmpty()
    }

    @Test
    @DisplayName('a stored entry of another ChangeId or another EventId (tenant headers, no timestamp header the script knows) is not a duplicate; neither is an entry that is not JSON')
    void entryOfAnotherEventIsNotADuplicate() {
        def entry = { String c, String e -> JsonOutput.toJson([changeId: c, eventId: e, occurredAt: '2026-11-13T03:24:05Z', materialDocument: '4900000999', materialDocumentYear: '2026']) }
        [entry(CHANGE03, EVENTID), entry(CHANGE01, 'other-event'), 'not json', '{"changeId":"' + CHANGE01 + '"}'].each { text ->
            def r = IceFlows.process(sample(E01), [dedup: { String k -> text }])
            assert r.outcome == 'posted' && r.error == null : text
            assert r.log.attachment('ICEDuplicateCheck').contains('Stored entry of this event returned: false')
        }
    }

    @Test
    @DisplayName('one of the five timestamp header names set on the Get result marks a duplicate whatever the body holds; the text has no material document')
    void duplicateByHeaderOnly() {
        def r = IceFlows.process(sample(E01), [dedup: { String k -> 'not json' }, headers: [SAP_DataStoreEntryCreatedAt: '1793300000000']])
        assert r.outcome == 'duplicate' && r.error.message == "Duplicate event rejected: dedup key ${KEY01}, ChangeId ${CHANGE01}, EventId ${EVENTID}".toString()
        assert r.log.attachment('ICEDuplicateCheck').contains('Matched header: SAP_DataStoreEntryCreatedAt')
    }

    @Test
    @DisplayName('the tenant\'s real Get header names (SAP_DataStoreCreatedAt, SAP_DataStoreEntryFound, SAP_DataStoreExpiresAt, SapDataStoreId) alone do not mark a duplicate: only the stored entry does (the five guessed names never appear on the tenant)')
    void tenantHeadersAloneDoNotMatch() {
        def r = IceFlows.process(sample(E01), [dedup: { String k -> 'not json' }])
        assert r.outcome == 'posted'
        assert r.log.attachment('ICEDuplicateCheck').contains('Matched header: (none)')
        assert 'SAP_DataStoreCreatedAt' in r.message.getHeaders().keySet() && 'SAP_DataStoreExpiresAt' in r.message.getHeaders().keySet()
    }

    @Test
    @DisplayName('the dedup key is made from ChangeId and the first EventId only: a second event with the same two ids and another SKU or amount is a duplicate of the first')
    void keyIgnoresSkuAndAmount() {
        def first = IceFlows.process(sample(E01))
        def other = variant(E01) { e -> tx(e).Items[0].Product.Skus = ['TG99']; tx(e).Items[0].Amount.Value = 7 }
        def second = IceFlows.process(other, [dedup: dedupOf(first.dataStoreEntry)])
        assert second.outcome == 'duplicate' && second.message.getProperty('ICE_DedupKey') == KEY01
    }

    @Test
    @DisplayName('with ICE Enable Logging = false the scripts write no ICEDuplicateCheck and no ICEMappingResult attachment, and the collection log steps attach nothing')
    void loggingOff() {
        def r = IceFlows.process(sample(E01), [parameters: ['ICE Enable Logging': 'false']])
        assert r.outcome == 'posted' && r.log.attachments.isEmpty()
    }

    // ================================================================================================ ice-03: no Value Mapping entry

    @Test
    @DisplayName('ice-03: TransactionType FOUND123 has no Value Mapping entry: the item is ignored quietly: no error, no retry, no DLQ message, no email, no SAP call and no dedup entry; the run ends at "Any Mapped Items? -> Skip"')
    void ice03IgnoredQuietly() {
        def r = IceFlows.process(sample(E03))
        assert r.outcome == 'nothing-to-post' && r.error == null && r.dlq == null && r.email == null && r.mailError == null
        assert r.sapWrites.isEmpty() && r.dataStoreEntry == null
        assert r.branches == ['Already Processed? -> New', 'Any Mapped Items? -> Skip']
        assert r.message.getProperty('ICE_NoMappedItems') == 'true' && r.message.getProperty('ICE_SkippedItemCount') == '1' && r.message.getProperty('ICE_MappedItemCount') == '0'
        assert r.log.attachment('GoodsMovementRequest') == null
    }

    @Test
    @DisplayName('ice-03: the ICEMappingResult equals the recorded one (key FOUND123|FC_PROCESS|FC|DEFECTIVE|+ NOT FOUND, no mapped items) and the ICEDuplicateCheck lines equal the recorded ones (key TINQYNPU2WLF6IJFTFHC)')
    void ice03Attachments() {
        def r = IceFlows.process(sample(E03))
        assert lines(r.log.attachment('ICEMappingResult')) == lines(expected('ice/process/actual_ice-03_mapping_result_attachment.txt'))
        def recorded = expected('ice/process/actual_ice-03_duplicate_check_attachment.txt')
        assert lines(r.log.attachment('ICEDuplicateCheck'))[0..3] == lines(recorded)[0..3]
        assert headerNames(r.log.attachment('ICEDuplicateCheck')) == headerNames(recorded)
        assert r.message.getProperty('ICE_DedupKey') == KEY03 && r.message.getProperty('ICE_ChangeId') == CHANGE03
    }

    @Test
    @DisplayName('ice-03: an ignored event writes no dedup entry, so each redelivery evaluates it again and reaches the same quiet end (also after the Value Mapping gains the row, the next delivery posts)')
    void ice03RedeliveryIsEvaluatedAgain() {
        def a = IceFlows.process(sample(E03)), b = IceFlows.process(sample(E03))
        assert a.outcome == 'nothing-to-post' && b.outcome == 'nothing-to-post' && a.dataStoreEntry == null
        def table = IceFlows.tenantTable(); table['FOUND123|FC_PROCESS|FC|DEFECTIVE|+'] = [MOVE_TYPE: '322']
        def c = IceFlows.process(sample(E03), [vm: IceFlows.api(table)])
        assert c.outcome == 'posted' && req(c).GOODSMVT_ITEM.item.MOVE_TYPE.text() == '322'
    }

    @Test
    @DisplayName('ice-03: through R3 alone every unmapped event ends quietly whatever its shape: other Reason, a Disposition not in the table, another FacilityType, a sign with no row (all V)')
    void unmappedKeysAreIgnored() {
        [{ it.Reason = 'OTHER' }, { it.Disposition = 'EXPIRED' }, { it.Location.AmazonFacility.FacilityType = 'IXD' }, { it.Amount.Value = -1 }].each { change ->
            def r = IceFlows.process(variant(E01) { e -> change(tx(e).Items[0]) })
            assert r.outcome == 'nothing-to-post' && r.error == null && r.dlq == null : r.log.attachment('ICEMappingResult')
        }
    }

    @Test
    @DisplayName('a lookup that throws (the Value Mapping artifact is not deployed) is treated as "not found": the run ends quietly, the ICEMappingResult says LOOKUP ERROR; the same when the ValueMappingApi is not available')
    void valueMappingMissingEndsQuietly() {
        def err = IceFlows.process(sample(E01), [vm: 'error'])
        assert err.outcome == 'nothing-to-post' && err.error == null && err.dlq == null
        assert err.log.attachment('ICEMappingResult').contains('LOOKUP ERROR, item skipped: MOVE_TYPE: RuntimeException: Value Mapping not deployed')
        def none = IceFlows.process(sample(E01), [vm: 'none'])
        assert none.outcome == 'nothing-to-post' && none.error == null
        assert none.log.attachment('ICEMappingResult').contains('Value Mapping API not available')
    }

    @Test
    @DisplayName('D ice-06: the first item has no Value Mapping entry and the second has: the unmapped item is ignored, the mapped one posts; the dedup key and the application id come from the FIRST item')
    void firstItemUnmappedSecondMapped() {
        def event = sample('ice/process/synth_ice-06_incoming_event_first_item_unmapped.json')
        def r = IceFlows.process(event)
        assert r.outcome == 'posted' && req(r).GOODSMVT_ITEM.item.size() == 1 && req(r).GOODSMVT_ITEM.item.MATERIAL.text() == 'TG60'
        assert r.message.getProperty('ICE_SkippedItemCount') == '1' && r.message.getProperty('ICE_MappedItemCount') == '1'
        assert r.message.getProperty('ICE_EventId') == 'a0c5ce82d66e0d32079fbc321db8fde05ad9' && r.message.getProperty('ICE_DedupKey') == key(CHANGE01, 'a0c5ce82d66e0d32079fbc321db8fde05ad9')
        assert r.message.getHeader('SAP_ApplicationID') == 'TG80'
        assert req(r).GOODSMVT_HEADER.REF_DOC_NO.text() == r.message.getProperty('ICE_DedupKey')
        assert lines(r.log.attachment('ICEMappingResult')).any { it.startsWith('result: NOT FOUND') } && lines(r.log.attachment('ICEMappingResult')).any { it.startsWith('result: MAPPED') }
    }

    // ================================================================================================ ice-04: SAP rejects the goods movement

    @Test
    @DisplayName('ice-04: SAP answers E M3/351 (material TG602 not maintained in plant 1200): the event is parked in the DLQ at once, with no dedup entry, no email and no retry; the request equals the recorded one')
    void ice04Rejected() {
        def r = IceFlows.process(sample(E04), [rfc: rejectedRfc])
        assert r.outcome == 'parked' && r.error == null && r.dataStoreEntry == null && r.email == null && r.mailError == null
        assert r.branches == ['Already Processed? -> New', 'Any Mapped Items? -> Post', 'Posted? -> Rejected']
        assert r.sapWrites.size() == 1 && normalizeXml(r.sapWrites[0]) == requestOf('ice/process/actual_ice-04_goods_movement_request.xml')
        assert r.message.getProperty('ICE_Result') == 'REJECTED'
        assert r.message.getProperty('ICE_ErrorText') == "Goods movement not posted for changeId ${CHANGE03}: E M3/351 Material TG602 not maintained in plant 1200".toString()
    }

    @Test
    @DisplayName('ice-04: the DLQ message holds the original event as received (equal to the recorded ICERejected attachment) and the headers ICE_ErrorText, ICE_ChangeId and ICE_DedupKey')
    void ice04DlqMessage() {
        def r = IceFlows.process(sample(E04), [rfc: rejectedRfc])
        assert r.dlq.body == sample(E04) && r.log.attachment('ICERejected') == sample(E04)
        assertJsonEquals(expected('ice/process/actual_ice-04_rejected_attachment.json'), r.log.attachment('ICERejected'), 'ICERejected')
        assert r.dlq.headers.ICE_ErrorText == r.message.getProperty('ICE_ErrorText') && r.dlq.headers.ICE_ChangeId == CHANGE03 && r.dlq.headers.ICE_DedupKey == KEY03
    }

    @Test
    @DisplayName('ice-04: the attachments equal the recorded ones: ICEMappingResult (MAPPED, MOVE_TYPE=322, MATERIAL=TG602), the first four lines of ICEDuplicateCheck and its header names, GoodsMovementResponse with the E row')
    void ice04Attachments() {
        def r = IceFlows.process(sample(E04), [rfc: rejectedRfc])
        assert lines(r.log.attachment('ICEMappingResult')) == lines(expected('ice/process/actual_ice-04_mapping_result_attachment.txt'))
        def recorded = expected('ice/process/actual_ice-04_duplicate_check_attachment.txt')
        assert lines(r.log.attachment('ICEDuplicateCheck'))[0..3] == lines(recorded)[0..3]
        assert headerNames(r.log.attachment('ICEDuplicateCheck')) == headerNames(recorded)
        assert r.log.attachment('GoodsMovementResponse') == sample(RESP04)
        assert r.message.getHeader('SAP_ApplicationID') == 'TG602'
    }

    @Test
    @DisplayName('ice-03 and ice-04 carry the same ChangeId and EventId, so they have the same dedup key TINQYNPU2WLF6IJFTFHC; the ice-03 run wrote no entry, so ice-04 is not a duplicate')
    void ice03AndIce04ShareTheKey() {
        def a = IceFlows.process(sample(E03)), b = IceFlows.process(sample(E04), [rfc: rejectedRfc, dedup: { String k -> a.dataStoreEntry }])
        assert a.message.getProperty('ICE_DedupKey') == KEY03 && b.message.getProperty('ICE_DedupKey') == KEY03
        assert a.dataStoreEntry == null && b.outcome == 'parked'
    }

    @Test
    @DisplayName('replay from the DLQ after SAP is fixed: the same event posts (a parked event has no entry); the entry it writes then makes the next delivery of the original event a duplicate (the key has no SKU)')
    void replayAfterTheFix() {
        def replay = IceFlows.process(sample(E04))                                // SAP now knows TG602: the default RFC answer is a material document
        assert replay.outcome == 'posted' && replay.message.getProperty('ICE_DedupKey') == KEY03
        def again = IceFlows.process(sample(E04), [dedup: { String k -> k == KEY03 ? replay.dataStoreEntry : null }])
        assert again.outcome == 'duplicate' && again.sapWrites.isEmpty()
    }

    @Test
    @DisplayName('R3 has no mail step: a functional rejection parks the event and nothing else (no email, no alert parameters); a mail problem cannot exist')
    void noEmailOnRejection() {
        def text = new File(flow('ice', 'process'), 'src/main/resources/scenarioflows/integrationflow').listFiles()[0].getText('UTF-8')
        assert !text.contains('cname::Mail') && !text.contains('Notify Alert') && !text.toLowerCase().contains('smtp')
        assert !parameters('ice', 'process').stringPropertyNames().any { it ==~ /(?i).*(smtp|mail|credential|alerts enabled|alert subject).*/ }   // 'Retention Alert Days' of the queue is a JMS monitor setting, not an email alert
    }

    // ================================================================================================ other SAP answers

    @Test
    @DisplayName('V/D the SAP answers that reject: no material document and no RETURN row (ice-08), a row of type A (ice-10), the E row (ice-04); one row of type W alone posts (ice-09)')
    void bapiReturnRules() {
        def run = { String f -> IceFlows.process(sample(E01), [rfc: { String q -> sample(f) }]) }
        def silent = run('ice/process/synth_ice-08_goods_movement_response_no_material_document.xml')
        assert silent.outcome == 'parked' && silent.message.getProperty('ICE_ErrorText').endsWith('no material document returned')
        def abort = run('ice/process/synth_ice-10_goods_movement_response_abort_row.xml')
        assert abort.outcome == 'parked' && abort.message.getProperty('ICE_ErrorText').contains('A M7/022 made-up abort row')
        def warn = run('ice/process/synth_ice-09_goods_movement_response_warning_only.xml')
        assert warn.outcome == 'posted' && warn.dataStoreEntry != null
        [silent, abort].each { assert it.dataStoreEntry == null && it.dlq != null && it.dlq.body == sample(E01) }
    }

    @Test
    @DisplayName('V a technical error (the RFC destination is not reachable) is an error of the run: Error End, no DLQ message and no dedup entry; R2 retries it and parks it after the retry count')
    void rfcConnectionError() {
        def r = IceFlows.process(sample(E01), [rfc: { String q -> throw new IOException('made-up: RFC destination ECC_RFC_ED3 not reachable') }])
        assert r.outcome == 'error' && r.error.message.contains('not reachable') && r.dlq == null && r.dataStoreEntry == null
        assert r.sapWrites.size() == 1                                                  // the request was built and sent
    }

    // ================================================================================================ shapes, items, amounts

    @Test
    @DisplayName('V the Amazon event, the SQS notification envelope (transaction under Payload) and the bare transaction give the same key, the same application id and the same request')
    void threeShapesGiveTheSameResult() {
        def e = new JsonSlurper().parseText(sample(E01))
        def bare = JsonOutput.toJson(tx(e)), envelope = JsonOutput.toJson([NotificationType: 'INVENTORY_LEVEL_CHANGE', Payload: tx(e)])
        def strip = { String x -> x.replaceAll(/<PSTNG_DATE>\d+<\/PSTNG_DATE>/, '') }
        def amazon = IceFlows.process(sample(E01))
        [bare, envelope].each { body ->
            def r = IceFlows.process(body)
            assert r.outcome == 'posted' && r.message.getProperty('ICE_DedupKey') == KEY01 && r.message.getHeader('SAP_ApplicationID') == 'TG60'
            assert strip(normalizeXml(r.sapWrites[0])) == strip(normalizeXml(amazon.sapWrites[0]))
        }
    }

    @Test
    @DisplayName('V camelCase field names are read like the PascalCase ones of the master schema')
    void camelCase() {
        def body = JsonOutput.toJson([changeId: CHANGE01, occurredAt: '2026-11-13T03:24:05Z', items: [[eventId: EVENTID, transactionType: 'FOUND', reason: 'FC_PROCESS',
            product: [skus: ['TG60']], location: [amazonFacility: [facilityType: 'FC']], amount: [value: 1], disposition: 'DEFECTIVE']]])
        def r = IceFlows.process(body)
        assert r.outcome == 'posted' && r.message.getProperty('ICE_DedupKey') == KEY01 && req(r).GOODSMVT_ITEM.item.MOVE_TYPE.text() == '322'
        assert r.message.getHeader('SAP_ApplicationID') == 'TG60'
    }

    @Test
    @DisplayName('D ice-05: two items, both mapped: one BAPI call with two items (MOVE_TYPE 322 and 905), quantity of the second is abs(-3), the key and the application id come from the first item')
    void twoMappedItems() {
        def r = IceFlows.process(sample('ice/process/synth_ice-05_incoming_event_two_items.json'))
        def items = req(r).GOODSMVT_ITEM.item
        assert r.outcome == 'posted' && r.sapWrites.size() == 1 && items.size() == 2
        assert items[0].MATERIAL.text() == 'TG60' && items[0].MOVE_TYPE.text() == '322' && items[0].ENTRY_QNT.text() == '1'
        assert items[1].MATERIAL.text() == 'TG70' && items[1].MOVE_TYPE.text() == '905' && items[1].MOVE_REAS.text() == '0001' && items[1].ENTRY_QNT.text() == '3'
        assert r.message.getProperty('ICE_DedupKey') == KEY01 && r.message.getHeader('SAP_ApplicationID') == 'TG60'
        assert r.message.getProperty('ICE_MappedItemCount') == '2'
    }

    @Test
    @DisplayName('V quantities: whole numbers lose ".0", decimals are kept, a negative amount posts as its absolute value under the "-" key')
    void quantities() {
        def qty = { v, extra = null ->
            def r = IceFlows.process(variant(E01) { e -> tx(e).Items[0].Amount.Value = v; if (extra) extra(tx(e).Items[0]) }, [vm: 'shipped'])
            r.outcome == 'posted' ? req(r).GOODSMVT_ITEM.item.ENTRY_QNT.text() : r.outcome
        }
        assert qty(2.0) == '2' && qty(2.5) == '2.5' && qty(7) == '7'
        assert qty(-4, { it.TransactionType = 'LOST'; it.Disposition = 'SELLABLE' }) == '4'
    }

    @TestFactory
    @DisplayName('every row of the shipped Value Mapping: an event built from the key posts MOVE_TYPE and MOVE_REAS (zero-padded to 4, absent when the table has none) exactly as the table says')
    List<DynamicTest> everyShippedRow() {
        IceFlows.shippedTable().collect { String key, Map row ->
            dynamicTest(key) {
                def (tt, rs, ft, dp, sign) = key.split(/\|/, -1) as List
                def e = new JsonSlurper().parseText(sample(E01))
                def item = tx(e).Items[0]
                item.TransactionType = tt; item.Reason = rs; item.Disposition = dp
                item.Amount.Value = sign == '-' ? -2 : 2
                item.Location = ft ? [Address: null, AmazonFacility: [FacilityId: 'A2BM', FacilityType: ft, CountryCode: 'US']] : [Address: [CountryCode: 'US']]
                def r = IceFlows.process(JsonOutput.toJson(e), [vm: 'shipped'])
                assert r.outcome == 'posted' : key
                def i = req(r).GOODSMVT_ITEM.item
                assert i.MOVE_TYPE.text() == row.MOVE_TYPE : key
                if (row.MOVE_REAS) assert i.MOVE_REAS.text() == row.MOVE_REAS.padLeft(4, '0') : key
                else assert i.MOVE_REAS.size() == 0 : key
                assert i.ENTRY_QNT.text() == '2' : key
                assert lines(r.log.attachment('ICEMappingResult')).contains("key: ${key}".toString())
            }
        }
    }

    // ================================================================================================ bad bodies

    @Test
    @DisplayName('V no ChangeId anywhere in the body is a technical error (retry, then the DLQ), never a quiet end; the application id is set before the check that fails')
    void noChangeId() {
        def r = IceFlows.process(JsonOutput.toJson([Items: [[Product: [Skus: ['TG60']]]]]))
        assert r.outcome == 'error' && r.error.message.contains('no ChangeId') && r.sapWrites.isEmpty()
        assert r.message.getHeader('SAP_ApplicationID') == 'TG60'
        ['{"version":"2026-06-01","eventId":"x","data":{}}', '{"foo":"bar"}', '{"Payload":{"Items":[]}}'].each { b ->
            assert IceFlows.process(b).outcome == 'error' : b
        }
    }

    @Test
    @DisplayName('V an empty body ends without a BAPI call (empty key, nothing to post); a body that is not JSON is a technical error of the transform (retry, then the DLQ)')
    void emptyAndUnparseableBodies() {
        def empty = IceFlows.process('')
        assert empty.outcome == 'nothing-to-post' && empty.error == null && empty.message.getProperty('ICE_DedupKey') == ''
        def junk = IceFlows.process('not json')
        assert junk.outcome == 'error' && junk.sapWrites.isEmpty() && junk.dlq == null
        assert junk.message.getProperty('ICE_DedupKey') == ''
    }

    // ================================================================================================ Monitor reference (SAP_ApplicationID)

    @Test
    @DisplayName('application id: the first SKU of the first item: TG60 when the item lists one SKU, FIRST when it lists several, the first item\'s SKU when there are several items (ice-05)')
    void applicationIdIsTheFirstSku() {
        assert IceFlows.process(sample(E01)).message.getHeader('SAP_ApplicationID') == 'TG60'
        def several = variant(E01) { e -> tx(e).Items[0].Product.Skus = ['FIRST', 'SECOND'] }
        assert IceFlows.process(several).message.getHeader('SAP_ApplicationID') == 'FIRST'
        assert IceFlows.process(sample('ice/process/synth_ice-05_incoming_event_two_items.json')).message.getHeader('SAP_ApplicationID') == 'TG60'
    }

    @Test
    @DisplayName('D ice-07: an event without a SKU gets no SAP_ApplicationID and no error from the Monitor reference; the transform posts an item without MATERIAL (SAP decides)')
    void noSkuNoHeader() {
        def r = IceFlows.process(sample('ice/process/synth_ice-07_incoming_event_no_sku.json'))
        assert r.message.getHeader('SAP_ApplicationID') == null && r.message.getProperty('ICE_ApplicationId') == ''
        assert r.outcome == 'posted' && req(r).GOODSMVT_ITEM.item.MATERIAL.size() == 0
    }

    @Test
    @DisplayName('application id: checkDuplicate sets the header again when the Data Store step did not keep it (the tenant keeps it: all four recorded ICEDuplicateCheck attachments list SAP_ApplicationID)')
    void applicationIdAfterTheGet() {
        ['actual_ice-01', 'actual_ice-02', 'actual_ice-03', 'actual_ice-04'].each { f ->
            assert 'SAP_ApplicationID' in headerNames(expected("ice/process/${f}_duplicate_check_attachment.txt")) : f
        }
        def m = message('x'); m.setProperty('ICE_ApplicationId', 'TG60')
        run('ice', 'process', 'checkDuplicate.groovy', 'checkDuplicate', m)
        assert m.getHeader('SAP_ApplicationID') == 'TG60'
    }

    @Test
    @DisplayName('the Data Store Get leaves SAP_DataStoreEntryFound on a miss and a hit; SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt appear on a hit only (the four recorded ICEDuplicateCheck attachments)')
    void entryFoundIsOnBoth() {
        def names = ['actual_ice-01', 'actual_ice-02', 'actual_ice-03', 'actual_ice-04'].collectEntries { f -> [(f): headerNames(expected("ice/process/${f}_duplicate_check_attachment.txt"))] }
        names.each { f, n -> assert 'SAP_DataStoreEntryFound' in n : f }
        assert names.findAll { 'SAP_DataStoreCreatedAt' in it.value }.keySet() == ['actual_ice-02'] as Set
        assert names.findAll { 'SAP_DataStoreExpiresAt' in it.value }.keySet() == ['actual_ice-02'] as Set
    }
}
