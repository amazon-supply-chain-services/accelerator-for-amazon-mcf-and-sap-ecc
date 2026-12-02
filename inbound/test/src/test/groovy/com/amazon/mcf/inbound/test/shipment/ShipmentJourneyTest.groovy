package com.amazon.mcf.inbound.test.shipment

import com.amazon.mcf.inbound.test.AdapterHttpError
import com.amazon.mcf.inbound.test.plan.PlanMeta
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.securestore.SecureStoreService
import groovy.json.JsonSlurper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*
import static com.amazon.mcf.inbound.test.shipment.SubmitInboundShipmentTest.text

/**
 * The Shipment scenarios end to end: Scheduler -> Create (-> Build) -> shipment queue -> Read From Queue -> Submit -> Data Store -> Get.
 * SAP is modelled as the 0001/0003 delivery texts (every RFC_SAVE_TEXT is applied, and Build reads them back) plus the synth SAP data of
 * BuildInboundShipmentIDocTest. The Amazon responses are the recorded ones.
 */
class ShipmentJourneyTest {

    @BeforeEach
    void clean() { SecureStoreService.CREDENTIALS.clear() }

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static class DeliveryTexts {
        Map<String, String> texts = ['0001': '', '0003': '']
        void applyAll(List<String> writes) { writes.each { text(it).each { id, line -> if (id in texts.keySet()) texts[id] = line } } }
        ShipmentSapTables tables(String fixture) { def t = ShipmentSapTables.of(fixture); t.tables.TEXTS_DELIVERY = new LinkedHashMap(texts); t }
    }

    static Closure respond(String fixture) { def b = sample(fixture); { String op, Message m -> b } }

    static String createAndQueue(String vbeln, DeliveryTexts sap, String fixture, Closure change = {}) {
        def t = sap.tables(fixture)
        change(t.tables)
        def b = ShipmentFlows.build(vbeln, [tables: t])
        def c = ShipmentFlows.create(vbeln, [build: { Message m -> b.message.getBody(String) }])
        sap.applyAll(c.sapWrites)
        assert c.outcome == 'queued' : "Create ${vbeln}: ${b.message.getBody(String)}"
        return ShipmentFlows.queue(c.queueMessage, 0).queueMessage
    }

    @Test
    @DisplayName('shipment-01-create: Scheduler to COMPLETE; the payload, 0003, 0011 and 0001 writes equal the recorded ones; a later scan does not resubmit')
    void shipment01() {
        def sap = new DeliveryTexts()
        def sent = ShipmentFlows.scheduler([likp: InboundShipmentSchedulerTest.likp(['0080018970|NL  |20261117'])]).sent
        assert sent == ['{"vbeln":"0080018970","source":"SCHEDULER"}']

        def body = createAndQueue('0080018970', sap, BuildInboundShipmentIDocTest.S01)
        assert sap.texts['0001'] == 'IN_PROGRESS'
        assert BuildInboundShipmentIDocTest.runTime(PlanMeta.strip(body)) ==
               BuildInboundShipmentIDocTest.runTime(expected('shipment/build/actual_shipment-01_delivery_idoc.xml'))

        def s = ShipmentFlows.submit(body, [amazon: respond('shipment/submit/actual_shipment-01_create_shipment_response.json')])
        sap.applyAll(s.sapWrites)
        assertJsonEquals(expected('shipment/submit/actual_shipment-01_create_shipment_payload.json'), s.amazonRequests[0].body, 'create payload')
        assert normalizeXml(s.sapWrites[0]) == normalizeXml(expected('shipment/submit/actual_shipment-01_sap_write_shipment_id.xml'))

        def g = ShipmentFlows.get("<?xml version='1.0' encoding='UTF-8'?><messages><message id=\"0080018970\">${s.dataStoreEntry}</message></messages>".toString(),
            [amazon: respond('shipment/get/actual_shipment-01_get_inbound_shipment_response.json')])
        sap.applyAll(g.sapWrites)
        assert normalizeXml(g.sapWrites[0]) == normalizeXml(expected('shipment/get/actual_shipment-01_sap_write_status.xml'))
        assert normalizeXml(g.sapWrites[1]) == normalizeXml(expected('shipment/get/actual_shipment-01_sap_write_action.xml'))
        assert g.dataStoreDeleted && sap.texts == ['0001': 'COMPLETE', '0003': 'a60285a7-a09e-44e9-95a6-0b57bc90c84e']

        def again = ShipmentFlows.build('0080018970', [tables: sap.tables(BuildInboundShipmentIDocTest.S01)])
        assert again.outcome == 'not-qualified' && new JsonSlurper().parseText(again.message.getBody(String)).reason == 'ALREADY_COMPLETE'
    }

    @Test
    @DisplayName('shipment-03 journey: Build, Create, Queue and Submit for the new delivery; the POST payload carries the recorded IDoc values, tracking and the plan id')
    void shipment03() {
        def sap = new DeliveryTexts()
        def body = createAndQueue('0080018974', sap, BuildInboundShipmentIDocTest.S03)
        assert sap.texts['0001'] == 'IN_PROGRESS'
        def s = ShipmentFlows.submit(body)
        assert s.outcome == 'submitted' && s.amazonRequests*.operation == ['POST']
        def p = new JsonSlurper().parseText(s.amazonRequests[0].body)
        assert p.externalReferenceId == '0080018974' && p.planId == '0a658a6f-a8d5-47e0-9d55-70391fe99ba9' && p.shipMode == 'SMALL_PARCEL'
        assert p.shipInterval == [startTime: '2026-12-01T00:00:00Z', endTime: '2026-12-03T00:00:00Z']
        assert p.estimatedDeliveryInterval == [startTime: '2026-11-29T00:00:00Z', endTime: '2026-12-05T00:00:00Z'] : 'LFDAT 20261204, a Friday'
        assert p.destinationLocation.amazonFacility.facilityId == 'BNA6' && p.pallets == null && p.freightDetails == [:]
        def c = p.cartons[0]
        assert p.cartons.size() == 1 && c.referenceId == '0000003973' && c.scannableIdentifiers == [[type: 'SSCC', value: '00513005670000006717']]
        assert c.weight.unit == 'KILOGRAM' && c.weight.value == 3.0 && c.dimensions.unit == 'CENTIMETER' && c.dimensions.length == 50.0
        assert c.units.size() == 1 && c.units[0].productIdentifier.amazonSku == 'TG60' && c.units[0].amount.value == 5.0 && c.units[0].amount.unit == 'EACH'
        assert c.trackingDetails == [standardCarrierAlphaCode: 'UPSN', trackingId: '1223344443310001']
        sap.applyAll(s.sapWrites)
        assert sap.texts['0003'] == 'test-shipment-id'
    }

    @Test
    @DisplayName('shipment-03 (new delivery 0080018974): the recorded Flow 3 queue message to COMPLETE, with the recorded shipment-01 Amazon responses carrying the new ids (synth); the writes equal shipment-01 with the new ids')
    void shipment03Real() {
        def sap = new DeliveryTexts(texts: ['0001': 'IN_PROGRESS', '0003': ''])
        def q = ShipmentFlows.queue(sample('shipment/create/actual_shipment-03_queue_message.xml'), 0)
        def s = ShipmentFlows.submit(q.queueMessage, [amazon: respond('shipment/submit/synth_shipment-03_create_shipment_response.json')])
        sap.applyAll(s.sapWrites)
        def id = 'a0000000-0000-4000-8000-000000000074'
        assert s.outcome == 'submitted' && s.amazonRequests*.operation == ['POST'] && sap.texts['0003'] == id
        def idWrite = expected('shipment/submit/actual_shipment-01_sap_write_shipment_id.xml').replace('0080018970', '0080018974').replace('a60285a7-a09e-44e9-95a6-0b57bc90c84e', id)
        assert normalizeXml(s.sapWrites[0]) == normalizeXml(idWrite)

        def g = ShipmentFlows.get("<?xml version='1.0' encoding='UTF-8'?><messages><message id=\"0080018974\">${s.dataStoreEntry}</message></messages>".toString(),
            [amazon: respond('shipment/get/synth_shipment-03_get_inbound_shipment_response.json')])
        sap.applyAll(g.sapWrites)
        assert g.outcome == 'COMPLETE' && g.dataStoreDeleted && g.email == null
        assert normalizeXml(g.sapWrites[0]) == normalizeXml(expected('shipment/get/actual_shipment-01_sap_write_status.xml').replace('0080018970', '0080018974'))
        assert normalizeXml(g.sapWrites[1]) == normalizeXml(expected('shipment/get/actual_shipment-01_sap_write_action.xml').replace('0080018970', '0080018974'))
        assert sap.texts == ['0001': 'COMPLETE', '0003': id]
    }

    @Test
    @DisplayName('shipment-02 then REPROCESS: 400 writes FAILURE (0003 blank); Build refuses until 0001 is cleared; then a new POST')
    void shipment02ThenRetry() {
        def sap = new DeliveryTexts(texts: ['0001': 'IN_PROGRESS', '0003': ''])
        def error = new AdapterHttpError(sample('shipment/submit/actual_shipment-02_exception_message.txt').trim(), 400,
            sample('shipment/submit/actual_shipment-02_error_response_body.json'))
        def s = ShipmentFlows.submit(sample('shipment/submit/actual_shipment-02_incoming_idoc.xml'),
            [amazon: { String op, Message m -> throw error }, parameters: [dimUnitMap: 'M=METER:100']])
        sap.applyAll(s.sapWrites)
        assert sap.texts == ['0001': 'FAILURE', '0003': ''] && s.dlq

        def refused = ShipmentFlows.build('0080018970', [tables: sap.tables(BuildInboundShipmentIDocTest.S01)])
        assert new JsonSlurper().parseText(refused.message.getBody(String)).reason == 'ALREADY_FAILURE'

        sap.texts['0001'] = ''   // the email: "clear 0001 when no shipment was created"
        def body = createAndQueue('0080018970', sap, BuildInboundShipmentIDocTest.S01)
        def again = ShipmentFlows.submit(body, [amazon: respond('shipment/submit/actual_shipment-01_create_shipment_response.json')])
        assert again.amazonRequests*.operation == ['POST'] && again.outcome == 'submitted'
    }

    @Test
    @DisplayName('shipment-reprocess: after COMPLETE, 0001 = REPROCESS sends a PUT with the 0003 id; no new 0003 write')
    void reprocess() {
        def sap = new DeliveryTexts(texts: ['0001': 'REPROCESS', '0003': 'a60285a7-a09e-44e9-95a6-0b57bc90c84e'])
        def body = createAndQueue('0080018970', sap, BuildInboundShipmentIDocTest.S01)
        def s = ShipmentFlows.submit(body, [amazon: respond('shipment/submit/actual_shipment-01_create_shipment_response.json')])
        assert s.amazonRequests*.operation == ['PUT'] && s.sapWrites.isEmpty()
        assert new JsonSlurper().parseText(s.amazonRequests[0].body).externalReferenceId == '0080018970'
    }

    @Test
    @DisplayName('shipment-ltl-pallet: Build to Submit for an LTL delivery; one pallet, the carton names it as parent, freight has SCAC and PRO, no carton tracking')
    void ltlPallet() {
        def sap = new DeliveryTexts()
        def body = createAndQueue('0080018970', sap, BuildInboundShipmentIDocTest.S01) { t ->
            t.GETLIST.header[0].VSBED = '03'
            t.VEKP = ['0000003952|00513005670000006601|          3.000|KG |         50.000|         50.000|         50.000|CM |0000003960',
                      '0000003960|00513005670000006609|         25.000|LB |         48.000|         40.000|         60.000|IN |          ']
        }
        def s = ShipmentFlows.submit(body, [amazon: respond('shipment/submit/actual_shipment-01_create_shipment_response.json')])
        def p = new JsonSlurper().parseText(s.amazonRequests[0].body)
        assert p.shipMode == 'LESS_THAN_TRUCK_LOAD'
        assert p.pallets*.referenceId == ['0000003960']
        assert p.pallets[0].weight == [value: 25.0, unit: 'POUND'] && p.pallets[0].dimensions.unit == 'INCH'
        assert p.cartons*.referenceId == ['0000003952'] && p.cartons[0].parentReferenceId == '0000003960'
        assert p.cartons[0].trackingDetails == null
        assert p.freightDetails == [standardCarrierAlphaCode: 'UPSN', proNumber: '123456887454001']
    }
}
