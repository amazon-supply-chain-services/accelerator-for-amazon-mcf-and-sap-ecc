package com.amazon.mcf.inbound.test.shipment

import com.amazon.mcf.inbound.test.AdapterHttpError
import com.amazon.mcf.inbound.test.FlowResult
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.securestore.SecureStoreService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

import static com.amazon.mcf.inbound.test.TestSupport.*
import static com.amazon.mcf.inbound.test.plan.SubmitInboundPlanTest.assertDlqFacts
import static com.amazon.mcf.inbound.test.plan.SubmitInboundPlanTest.assertEmail

/**
 * Flow 4 SubmitInboundShipment: the queue body in; the Amazon request, the RFC_SAVE_TEXT writes (0003 shipment id; on failure 0011 status
 * then 0001 FAILURE), the Data Store entry, the email and the DLQ message out. shipmentDlqClasses = F,T,R: every final failure is parked.
 */
class SubmitInboundShipmentTest {

    static final String URL = 'https://sandbox.sellingpartnerapi-na.amazon.com/inbound/2026-07-30/inbound-shipments'
    static final Map RECIPIENTS = [alertMailToFunctional: 'functional@test.invalid', alertMailToTechnical: 'technical@test.invalid']
    static final String SHIPMENT_ID = 'a60285a7-a09e-44e9-95a6-0b57bc90c84e'

    @BeforeEach
    void clean() { SecureStoreService.CREDENTIALS.clear() }

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    /** TDID -> TDLINE of an RFC_SAVE_TEXT write. */
    static Map<String, String> text(String xml) {
        def d = new groovy.xml.XmlSlurper().parseText(xml)
        [(d.HEADER.TDID.text()): d.TEXT_LINES.item.TDLINE.text()]
    }

    static Map<String, String> texts(FlowResult r) { r.sapWrites.collectEntries { text(it) } }

    static Closure respond(String fixture) { def b = sample(fixture); { String op, Message m -> b } }

    static Closure fails(int status, String bodyFixture) { def b = sample(bodyFixture); { String op, Message m -> throw AdapterHttpError.of(URL, status, b) } }

    static void assertEntry(FlowResult r, String vbeln, String shipmentId) {
        def e = new groovy.xml.XmlSlurper().parseText(r.dataStoreEntry)
        assert e.name() == 'InboundShipmentEntry' && e.vbeln.text() == vbeln && e.shipmentId.text() == shipmentId
        assert e.timestamp.text() ==~ /\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z/
        assert r.message.getHeader('SapDataStoreId') == vbeln
    }

    // ------------------------------------------------------------------------------------------------ recorded runs

    @Test
    @DisplayName('shipment-01-create: POST payload and the 0003 shipment id write equal the recorded ones; Data Store entry written')
    void shipment01() {
        def r = ShipmentFlows.submit(sample('shipment/submit/actual_shipment-01_incoming_idoc.xml'),
            [amazon: respond('shipment/submit/actual_shipment-01_create_shipment_response.json')])
        assert r.outcome == 'submitted' && r.amazonRequests*.operation == ['POST']
        assertJsonEquals(expected('shipment/submit/actual_shipment-01_create_shipment_payload.json'), r.amazonRequests[0].body, 'createInboundShipment payload')
        assert r.sapWrites.size() == 1
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('shipment/submit/actual_shipment-01_sap_write_shipment_id.xml'))
        assertEntry(r, '0080018970', SHIPMENT_ID)
        assert r.email == null && r.dlq == null
        assert r.message.getHeader('SAP_ApplicationID') == '0080018970'
    }

    @Test
    @DisplayName('shipment-02-bad-unit (dimUnitMap M=METER:100, the temporary tenant value): 400 is class F; 0011 and 0001 writes, email and DLQ equal the recorded ones')
    void shipment02() {
        def error = new AdapterHttpError(sample('shipment/submit/actual_shipment-02_exception_message.txt').trim(), 400,
            sample('shipment/submit/actual_shipment-02_error_response_body.json'))
        def r = ShipmentFlows.submit(sample('shipment/submit/actual_shipment-02_incoming_idoc.xml'),
            [amazon: { String op, Message m -> throw error }, parameters: [dimUnitMap: 'M=METER:100'], monitorId: 'AGsEeaUTJPl-HZp6RtF9sfAwWO8d'])
        assertJsonEquals(expected('shipment/submit/actual_shipment-02_create_shipment_payload.json'), r.amazonRequests[0].body, 'createInboundShipment payload')
        assert r.outcome == 'failed' && r.message.getProperty('errorClass') == 'F'
        assert r.sapWrites.size() == 2
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('shipment/submit/actual_shipment-02_sap_write_status.xml'))
        assert normalizeXml(r.sapWrites[1]) == normalizeXml(expected('shipment/submit/actual_shipment-02_sap_write_action.xml'))
        assertEmail(r, expected('shipment/submit/actual_shipment-02_email.txt'))
        assertDlqFacts(r, expected('shipment/submit/actual_shipment-02_dlq_facts.txt'))
        assert r.dataStoreEntry == null
    }

    @Test
    @DisplayName('shipment-02 with the shipped dimUnitMap (M=CENTIMETER:100): the same HU (50 M) goes out as 5000 CENTIMETER; only the unit differs from the recorded payload')
    void shipment02Shipped() {
        def r = ShipmentFlows.submit(sample('shipment/submit/actual_shipment-02_incoming_idoc.xml'), [amazon: respond('shipment/submit/actual_shipment-01_create_shipment_response.json')])
        def dims = new groovy.json.JsonSlurper().parseText(r.amazonRequests[0].body).cartons*.dimensions
        assert dims*.unit.toSet() == ['CENTIMETER'] as Set
        def recorded = new groovy.json.JsonSlurper().parseText(expected('shipment/submit/actual_shipment-02_create_shipment_payload.json')).cartons*.dimensions
        assert dims*.length == recorded*.length && dims*.length == [5000.00] : 'both maps multiply by 100; the tenant value named the unit METER'
    }

    // ------------------------------------------------------------------------------------------------ synthesized rows

    @Test
    @DisplayName('shipment-05 (real RFC_SAVE_TEXT, delivery 0080018976): the 0003 write Flow 4 builds equals the recorded request; the stand-in answers as SAP did')
    void shipment05SaveText() {
        def m = message('')
        initialParameters('shipment', 'submit', m)
        m.setProperty('vbeln', '0080018976')
        m.setProperty('shipmentId', 'd15e8b8e-9bf8-4563-8cc3-759f07963421')
        run('shipment', 'submit', '04_WritebackBuilder.groovy', 'buildShipmentId', m)
        assert normalizeXml(m.getBody(String)) == normalizeXml(expected('shipment/submit/actual_shipment-05_sap_write_shipment_id.xml'))
        assert normalizeXml(ShipmentFlows.saveTextResponse(m.getBody(String))) == normalizeXml(sample('shipment/submit/actual_shipment-05_rfc_save_text_response.xml'))
        // nothing in Flow 4 or Flow 9 reads this response (MESSAGES stays unread), so the flow cannot see a message SAP might put there
        assert new groovy.xml.XmlSlurper().parseText(sample('shipment/submit/actual_shipment-05_rfc_save_text_response.xml')).MESSAGES.item.size() == 0
    }

    @Test
    @DisplayName('shipment-reprocess: 0001 = REPROCESS with 0003 sends a PUT; no 0003 write; the entry keeps the shipment id')
    void reprocess() {
        def r = ShipmentFlows.submit(sample('shipment/submit/synth_shipment-reprocess_incoming_idoc.xml'),
            [amazon: respond('shipment/submit/actual_shipment-01_create_shipment_response.json')])
        assert r.outcome == 'submitted' && r.amazonRequests*.operation == ['PUT'] && r.sapWrites.isEmpty()
        assertEntry(r, '0080018970', SHIPMENT_ID)
    }

    @ParameterizedTest(name = '{0}: refused before Amazon (class F); 0011 + 0001 FAILURE, functional email, DLQ')
    @CsvSource(value = [
        'synth_shipment-reprocess-without-id_incoming_idoc.xml|REPROCESS needs the shipment id in 0003',
        'synth_shipment-blank-action-with-id_incoming_idoc.xml|action is blank but a shipment id is present',
        'synth_shipment-no-plan-id_incoming_idoc.xml|no inbound plan id',
        'synth_shipment-bad-ship-mode_incoming_idoc.xml|E1EDL20 SHIPMODE must be SMALL_PARCEL',
        "synth_shipment-unmapped-ship-to_incoming_idoc.xml|ship-to customer '0000001199' has no entry in facilityMap",
        "synth_shipment-unmapped-unit_incoming_idoc.xml|unit 'YD' has no entry"], delimiter = '|')
    void refused(String fixture, String reason) {
        def r = ShipmentFlows.submit(sample("shipment/submit/${fixture}"), [parameters: RECIPIENTS])
        assert r.amazonRequests.isEmpty() : 'no Amazon call'
        assert r.outcome == 'failed' && r.message.getProperty('errorClass') == 'F'
        def t = texts(r)
        assert t['0001'] == 'FAILURE' && t['0011'].contains(reason) : t
        assert !t.containsKey('0003') : '0003 is not touched'
        assert r.email.to == 'functional@test.invalid' && r.dlq
    }

    @Test
    @DisplayName('shipment-retry: 429 and 503 before the last attempt end with Error End; nothing written, sent or parked')
    void retry() {
        [429: 'common/synth_error_429_request_rate_limited.json', 503: 'common/synth_error_503_service_unavailable.json'].each { st, f ->
            def r = ShipmentFlows.submit(sample('shipment/submit/actual_shipment-01_incoming_idoc.xml'), [amazon: fails(st, f), parameters: RECIPIENTS])
            assert r.outcome == 'retry' && r.message.getProperty('retryError') == 'true' : "HTTP ${st}"
            assert r.sapWrites.isEmpty() && r.email == null && r.dlq == null
        }
    }

    @Test
    @DisplayName('shipment-retry-exhausted: 429 on the last attempt is reported as T; 0011 + 0001 FAILURE, technical email, DLQ')
    void retryExhausted() {
        def r = ShipmentFlows.submit(sample('shipment/submit/synth_shipment-last-attempt_incoming_idoc.xml'),
            [amazon: fails(429, 'common/synth_error_429_request_rate_limited.json'), parameters: RECIPIENTS])
        assert r.outcome == 'failed' && r.message.getProperty('errorClass') == 'R' && r.message.getProperty('alertType') == 'T'
        assert texts(r)['0001'] == 'FAILURE' && r.email.to == 'technical@test.invalid' && r.dlq
    }

    @Test
    @DisplayName('shipment-auth-error: 403 is class T at once (no retry); technical email, DLQ')
    void authError() {
        def r = ShipmentFlows.submit(sample('shipment/submit/actual_shipment-01_incoming_idoc.xml'),
            [amazon: fails(403, 'common/synth_error_403_access_denied.json'), parameters: RECIPIENTS])
        assert r.outcome == 'failed' && r.message.getProperty('errorClass') == 'T' && r.email.to == 'technical@test.invalid'
    }

    @Test
    @DisplayName('shipment-resource-locked: 409 ResourceLocked before the last attempt is class R by its code (classByErrorCode); retried')
    void resourceLocked() {
        def r = ShipmentFlows.submit(sample('shipment/submit/actual_shipment-01_incoming_idoc.xml'),
            [amazon: fails(409, 'common/synth_error_409_resource_locked.json'), parameters: RECIPIENTS])
        assert r.message.getProperty('errorClass') == 'R' && r.outcome == 'retry'
    }

    @Test
    @DisplayName('A create response without a shipment id: class R (unclassified); on the last attempt FAILURE, technical email, DLQ')
    void noShipmentId() {
        def early = ShipmentFlows.submit(sample('shipment/submit/actual_shipment-01_incoming_idoc.xml'), [amazon: { String op, Message m -> '{}' }])
        assert early.outcome == 'retry' && early.message.getProperty('unclassified') == 'true'
        def last = ShipmentFlows.submit(sample('shipment/submit/synth_shipment-last-attempt_incoming_idoc.xml'),
            [amazon: { String op, Message m -> '{}' }, parameters: RECIPIENTS])
        assert last.outcome == 'failed' && last.email.to == 'technical@test.invalid' && last.dlq
        assert texts(last)['0011'].contains('no shipment id in the POST response')
    }
}
