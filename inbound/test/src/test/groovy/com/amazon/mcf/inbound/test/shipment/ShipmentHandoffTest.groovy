package com.amazon.mcf.inbound.test.shipment

import com.amazon.mcf.inbound.test.plan.PlanMeta
import com.sap.gateway.ip.core.customdev.util.Message
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import static com.amazon.mcf.inbound.test.TestSupport.*
import static com.amazon.mcf.inbound.test.shipment.SubmitInboundShipmentTest.text

/**
 * The Shipment hand-off flows: Flow 3 CreateInboundShipmentFromDelivery (lock, queue message), Flow 8 ReadInboundShipmentsFromQueue
 * (Monitor reference, finalAttempt) and Flow 6 ReceiveInboundShipmentIDoc (SAP push). The queue message carries the same
 * <!--PLANMETA {json}--> comment as the Plan flows, with vbeln instead of ebeln. None of these flows parks in the DLQ.
 */
class ShipmentHandoffTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    // ------------------------------------------------------------------------------------------------ Flow 3

    @Test
    @DisplayName('shipment-01b (Create step): the recorded Build response qualifies; 0001 = IN_PROGRESS lock, then the IDoc goes to the queue with a new token')
    void create01b() {
        def resp = expected('shipment/build/actual_shipment-01b_build_response.json')
        def r = ShipmentFlows.create('0080018971', [build: { Message m -> resp }])
        assert r.outcome == 'queued' && r.message.getHeader('SAP_ApplicationID') == '0080018971'
        assert r.sapWrites.size() == 1 && text(r.sapWrites[0]) == ['0001': 'IN_PROGRESS']
        assert new groovy.xml.XmlSlurper().parseText(r.sapWrites[0]).HEADER.TDNAME.text() == '0080018971'
        def meta = PlanMeta.read(r.queueMessage)
        assert meta.keySet() == ['idempotencyToken', 'vbeln'] as Set && meta.vbeln == '0080018971' && PlanMeta.isUuid(meta.idempotencyToken)
        assert PlanMeta.strip(r.queueMessage).trim() == new groovy.json.JsonSlurper().parseText(resp).idocXml.trim()
    }

    @Test
    @DisplayName('Create, not qualified (synth Build response with a reason): no lock, nothing queued')
    void createNotQualified() {
        def r = ShipmentFlows.create('0080018971', [build: { Message m -> '{"vbeln":"0080018971","qualifies":false,"reason":"SHIPMENT_EXISTS","idocXml":""}' }])
        assert r.outcome == 'not-qualified' && r.sapWrites.isEmpty() && r.queueMessage == null
        assert r.message.getProperty('reason') == 'SHIPMENT_EXISTS'
    }

    @Test
    @DisplayName('shipment-04 (real SAP reads and real Flow 3 output, delivery 0080018975): Flow 2 then Flow 3 give the queue message the tenant sent; Flow 8 and Submit read it')
    void create04() {
        def b = ShipmentFlows.build('0080018975', [tables: ShipmentSapTables.recorded04()])
        def r = ShipmentFlows.create('0080018975', [build: { Message m -> b.message.getBody(String) }])
        assert r.outcome == 'queued' && r.message.getHeader('SAP_ApplicationID') == '0080018975'
        assert r.sapWrites.size() == 1 && text(r.sapWrites[0]) == ['0001': 'IN_PROGRESS']
        def recorded = sample('shipment/create/actual_shipment-04_queue_message.xml')
        def meta = PlanMeta.read(r.queueMessage)
        assert meta.keySet() == PlanMeta.read(recorded).keySet() && meta.vbeln == '0080018975' && meta.idempotencyToken != PlanMeta.read(recorded).idempotencyToken
        assert normalizeXml(BuildInboundShipmentIDocTest.runTime(PlanMeta.strip(r.queueMessage))) ==
               normalizeXml(BuildInboundShipmentIDocTest.runTime(PlanMeta.strip(recorded))) : 'the IDoc equals the one the tenant queued'

        def q = ShipmentFlows.queue(recorded, 0)
        assert PlanMeta.read(q.queueMessage).idempotencyToken == '16dcedbc-5c7b-4221-adec-6e6f4334b623'
        def s = ShipmentFlows.submit(q.queueMessage)
        assert s.outcome == 'submitted' && s.amazonRequests*.operation == ['POST'] && s.message.getProperty('facilityId') == 'BNA6'
    }

    @Test
    @DisplayName('shipment-03 (TestInboundShipment, delivery 0080018974): the recorded Build response gives the lock and the queue message Flow 3 really sent')
    void create03() {
        def resp = expected('shipment/build/actual_shipment-03_build_response.json')
        def r = ShipmentFlows.create('0080018974', [build: { Message m -> resp }])
        assert r.outcome == 'queued' && r.message.getHeader('SAP_ApplicationID') == '0080018974'
        assert r.sapWrites.size() == 1 && text(r.sapWrites[0]) == ['0001': 'IN_PROGRESS']
        def recorded = sample('shipment/create/actual_shipment-03_queue_message.xml')
        def meta = PlanMeta.read(r.queueMessage)
        assert meta.keySet() == PlanMeta.read(recorded).keySet() && meta.keySet() == ['idempotencyToken', 'vbeln'] as Set
        assert meta.vbeln == '0080018974' && PlanMeta.isUuid(meta.idempotencyToken) && meta.idempotencyToken != PlanMeta.read(recorded).idempotencyToken
        assert r.queueMessage.startsWith('<?xml version="1.0" encoding="UTF-8"?>\n<!--PLANMETA ')
        assert normalizeXml(BuildInboundShipmentIDocTest.runTime(PlanMeta.strip(r.queueMessage))) ==
               normalizeXml(BuildInboundShipmentIDocTest.runTime(PlanMeta.strip(recorded)))
    }

    @Test
    @DisplayName('shipment-03 (recorded Flow 3 output): Flow 8 keeps the token and adds finalAttempt and retries; Submit reads a POST to BNA6 with the recorded token')
    void queue03() {
        def fromCreate = sample('shipment/create/actual_shipment-03_queue_message.xml')
        def q = ShipmentFlows.queue(fromCreate, 0)
        assert PlanMeta.read(q.queueMessage) == [idempotencyToken: 'e081c962-4dd9-4ac2-938b-cde46198bf51', finalAttempt: 'false', retries: '0', vbeln: '0080018974']
        assert q.message.getHeader('SAP_ApplicationID') == '0080018974'
        assert PlanMeta.strip(q.queueMessage) == PlanMeta.strip(fromCreate)
        def s = ShipmentFlows.submit(q.queueMessage)
        assert s.outcome == 'submitted' && s.amazonRequests*.operation == ['POST'] && s.message.getProperty('facilityId') == 'BNA6'
    }

    // ------------------------------------------------------------------------------------------------ Flow 8

    @ParameterizedTest(name = 'shipment-0{0}: Flow 8 output equals the recorded Flow 4 input')
    @ValueSource(ints = [1, 2])
    void queueRecorded(int n) {
        def logged = sample("shipment/queue/actual_shipment-0${n}_queue_message.xml")
        def v = PlanMeta.read(logged)
        def r = ShipmentFlows.queue(PlanMeta.replace(logged, [idempotencyToken: v.idempotencyToken, vbeln: v.vbeln]), 0)
        assert r.queueMessage == sample("shipment/submit/actual_shipment-0${n}_incoming_idoc.xml")
        assert r.message.getHeader('SAP_ApplicationID') == v.vbeln
    }

    @Test
    @DisplayName('Last delivery: SAPJMSRetries 3 sets finalAttempt = true; the token is kept')
    void queueLastAttempt() {
        def logged = sample('shipment/queue/actual_shipment-01_queue_message.xml')
        def meta = PlanMeta.read(ShipmentFlows.queue(logged, 3).queueMessage)
        assert meta.finalAttempt == 'true' && meta.retries == '3' && meta.idempotencyToken == PlanMeta.read(logged).idempotencyToken
    }

    @Test
    @DisplayName('shipment-submit-unfinished (synth): Submit raised; retry before the last attempt, technical email on it; no SAP write, no DLQ')
    void queueFinalFailure() {
        def body = sample('shipment/queue/actual_shipment-01_queue_message.xml')
        def error = new Exception('RFC_SAVE_TEXT failed: connection reset')
        def early = ShipmentFlows.queueFinalFailure(body, error, 0, [parameters: [alertMailToTechnical: 'technical@test.invalid']])
        assert early.outcome == 'retry' && early.email == null
        def last = ShipmentFlows.queueFinalFailure(body, error, 3, [parameters: [alertMailToTechnical: 'technical@test.invalid']])
        assert last.outcome == 'notified' && last.email.to == 'technical@test.invalid' && last.email.body.toString().contains('0080018970')
        assert last.sapWrites.isEmpty() && last.dlq == null
    }

    // ------------------------------------------------------------------------------------------------ Flow 6

    @Test
    @DisplayName('shipment-06-sap-push (bare DELVRY07, as the IDoc SOAP adapter delivers it): queued with vbeln 0080018973; Submit reads it')
    void receive() {
        def input = sample('shipment/receive/synth_shipment-06_bare_delvry07.xml')
        def r = ShipmentFlows.receive(input)
        def meta = PlanMeta.read(r.queueMessage)
        assert meta.vbeln == '0080018973' && PlanMeta.isUuid(meta.idempotencyToken) && r.sapWrites.isEmpty()
        assert PlanMeta.strip(r.queueMessage) == input
        def m = message(ShipmentFlows.queue(r.queueMessage, 0).queueMessage)
        initialParameters('shipment', 'submit', m)
        run('shipment', 'submit', '01_ParseIdoc.groovy', 'processData', m)
        assert m.getProperty('vbeln') == '0080018973' && m.getProperty('operation') == 'POST'
        assert m.getProperty('facilityId') == 'BNA6'
    }

    @Test
    @DisplayName('A body without a Delivery IDoc: Error End, nothing queued')
    void receiveNotAnIdoc() {
        def e = null
        try { ShipmentFlows.receive(sample('plan/receive/synth_plan-06_bare_orders05.xml')) } catch (Throwable t) { e = t }
        assert e?.message == 'ReceiveInboundShipmentIDoc: no Delivery IDoc (IDOC with E1EDL20) found in inbound payload'
    }
}
