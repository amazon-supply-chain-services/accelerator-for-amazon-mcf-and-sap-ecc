package com.amazon.mcf.inbound.test.shipment

import com.amazon.mcf.inbound.test.AdapterHttpError
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.securestore.SecureStoreService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*
import static com.amazon.mcf.inbound.test.shipment.SubmitInboundShipmentTest.texts

/**
 * Flow 9 GetInboundShipment, one Data Store entry per run: getInboundShipment in; the outcome, the 0011 and 0001 writes, the email and the
 * Data Store delete out. There is no confirm step. No outcome goes to the DLQ. The entry is built by ShipmentFlows.entry (synth).
 */
class GetInboundShipmentTest {

    static final Map RECIPIENTS = [alertMailToFunctional: 'functional@test.invalid', alertMailToTechnical: 'technical@test.invalid']
    static final String ID = 'a60285a7-a09e-44e9-95a6-0b57bc90c84e'
    static final String URL = 'https://sandbox.sellingpartnerapi-na.amazon.com/inbound/2026-07-30/inbound-shipments/' + ID

    @BeforeEach
    void clean() { SecureStoreService.CREDENTIALS.clear() }

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static Closure get(String fixture) { def b = sample(fixture); { String op, Message m -> b } }

    static def run(String fixture, long hoursAgo = 0, Map extra = [:]) {
        ShipmentFlows.get(ShipmentFlows.entry('0080018970', ID, hoursAgo), [amazon: get(fixture), parameters: RECIPIENTS] + extra)
    }

    static void assertKept(r) { assert r.sapWrites.isEmpty() && !r.dataStoreDeleted && r.email == null }

    @Test
    @DisplayName('shipment-01-create (poll): COMPLETE; the 0011 and 0001 writes equal the recorded ones; no email; entry deleted')
    void shipment01() {
        def r = ShipmentFlows.get(ShipmentFlows.entry('0080018970', ID), [amazon: get('shipment/get/actual_shipment-01_get_inbound_shipment_response.json')])
        assert r.outcome == 'COMPLETE' && r.amazonRequests[0].shipmentId == ID
        assert r.sapWrites.size() == 2
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('shipment/get/actual_shipment-01_sap_write_status.xml'))
        assert normalizeXml(r.sapWrites[1]) == normalizeXml(expected('shipment/get/actual_shipment-01_sap_write_action.xml'))
        assert r.email == null && r.dataStoreDeleted
        assert r.message.getHeader('SAP_ApplicationID') == '0080018970'
    }

    @Test
    @DisplayName('shipment-not-ready: operation IN_PROGRESS before maxShipmentAgeHours (6); entry kept, nothing written or sent')
    void notReady() {
        def r = run('shipment/get/synth_shipment-in-progress_get_inbound_shipment_response.json', 1)
        assert r.outcome == 'NOT_READY' && r.branch('Terminal Outcome?') == 'NOT_READY'
        assertKept(r)
    }

    @Test
    @DisplayName('shipment-timeout: still IN_PROGRESS after 6 hours; 0001 FAILURE, technical email, entry deleted')
    void timeout() {
        def r = run('shipment/get/synth_shipment-in-progress_get_inbound_shipment_response.json', 7)
        assert r.outcome == 'TIMEOUT'
        def t = texts(r)
        assert t['0001'] == 'FAILURE' && t['0011'].contains('Timed out')
        assert r.email.to == 'technical@test.invalid' && r.dataStoreDeleted
    }

    @Test
    @DisplayName('shipment-op-failed: operation FAILED; 0001 FAILURE, technical email, entry deleted')
    void opFailed() {
        def r = run('shipment/get/synth_shipment-op-failed_get_inbound_shipment_response.json')
        assert r.outcome == 'OP_FAILED' && texts(r)['0001'] == 'FAILURE'
        assert r.email.to == 'technical@test.invalid' && r.dataStoreDeleted
    }

    @Test
    @DisplayName('shipment-constraint: a CRITICAL violation; 0001 FAILURE, 0011 names it, functional email, entry deleted')
    void constraint() {
        def r = run('shipment/get/synth_shipment-constraint_get_inbound_shipment_response.json')
        assert r.outcome == 'CONSTRAINT'
        def t = texts(r)
        assert t['0001'] == 'FAILURE' && t['0011'].contains('2 CONSTRAINTS; 1st CRITICAL TEST_CRITICAL')
        assert r.email.to == 'functional@test.invalid' && r.email.body.toString().contains('TEST_CRITICAL') && r.dataStoreDeleted
    }

    @Test
    @DisplayName('shipment-warnings: COMPLETE with a WARNING; 0001 COMPLETE; information email only when alertInfoEnabled is true')
    void warnings() {
        def off = run('shipment/get/synth_shipment-warnings_get_inbound_shipment_response.json')
        assert off.outcome == 'COMPLETE' && texts(off)['0001'] == 'COMPLETE' && texts(off)['0011'].contains('TEST_WARNING')
        assert off.email == null
        def on = run('shipment/get/synth_shipment-warnings_get_inbound_shipment_response.json', 0, [parameters: RECIPIENTS + [alertInfoEnabled: 'true']])
        assert on.message.getProperty('alertType') == 'I' && on.email.to == 'functional@test.invalid'
    }

    @Test
    @DisplayName('shipment-poll-read-error: 404 is F, notified once; 503 is silent before 6 hours and T after; the entry always stays, nothing written')
    void readError() {
        def nf = ShipmentFlows.get(ShipmentFlows.entry('0080018970', ID),
            [amazon: { String op, Message m -> throw AdapterHttpError.of(URL, 404, '{"errors":[{"code":"ResourceNotFoundError","message":"Not found."}]}') }, parameters: RECIPIENTS])
        assert nf.outcome == 'read-error' && nf.message.getProperty('errorClass') == 'F' && nf.email.to == 'functional@test.invalid'
        assert nf.sapWrites.isEmpty() && !nf.dataStoreDeleted

        def dup = ShipmentFlows.get(ShipmentFlows.entry('0080018970', ID),
            [amazon: { String op, Message m -> throw AdapterHttpError.of(URL, 404, '') }, parameters: RECIPIENTS, noteExists: true])
        assert dup.email == null : 'dedup note found'

        def body = sample('common/synth_error_503_service_unavailable.json')
        def young = ShipmentFlows.get(ShipmentFlows.entry('0080018970', ID), [amazon: { String op, Message m -> throw AdapterHttpError.of(URL, 503, body) }, parameters: RECIPIENTS])
        assert young.message.getProperty('alertType') == 'NONE' && young.email == null
        def old = ShipmentFlows.get(ShipmentFlows.entry('0080018970', ID, 7), [amazon: { String op, Message m -> throw AdapterHttpError.of(URL, 503, body) }, parameters: RECIPIENTS])
        assert old.message.getProperty('alertType') == 'T' && old.email.to == 'technical@test.invalid' && !old.dataStoreDeleted
    }
}
