package com.amazon.mcf.inbound.test.plan

import com.amazon.mcf.inbound.test.AdapterHttpError
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.securestore.SecureStoreService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*
import static com.amazon.mcf.inbound.test.plan.SubmitInboundPlanTest.headerTexts

/**
 * The recorded Plan scenarios end to end, each flow's output fed to the next flow as on the tenant:
 *   Scheduler -> Create (-> Build) -> plan queue -> Read From Queue -> Submit -> Data Store -> GetAndConfirm.
 * SAP is modelled as the F01/F02 header texts of the STO (SapState): every BAPI_PO_CHANGE the flows send is applied to it, and Build
 * reads it back. The Amazon responses are the recorded ones. The other SAP rows are the synth tables (BuildInboundPlanIDocTest).
 */
class PlanJourneyTest {

    @BeforeEach
    void clean() { SecureStoreService.CREDENTIALS.clear() }

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    /** F01/F02 of one STO, changed by every header-text write the flows send (and by a manual Postman change). */
    static class SapState {
        Map<String, String> texts = [F01: '', F02: '']
        void apply(String bapiPoChange) {
            headerTexts(bapiPoChange).each { id, line -> if (id in ['F01', 'F02']) texts[id] = line }
        }
        void applyAll(List<String> writes) { writes.each { apply(it) } }
        SapTables tables(String fixture) { def t = SapTables.of(fixture); t.tables.TEXTS = new LinkedHashMap(texts); t }
    }

    static Closure respond(String fixture) { def b = sample(fixture); { String op, Message m -> b } }

    /** The Data Store entry as GetAndConfirm receives it (the real Trace payload, plan-26): the <messages> wrapper holding the stored body in a <message id> element. */
    static String selected(String ebeln, String stored) { "<?xml version='1.0' encoding='UTF-8'?><messages><message id=\"${ebeln}\">${stored}</message></messages>".toString() }

    /** Create (with Build answering from the current SAP state) then Read From Queue: the body Submit receives. */
    static String createAndQueue(String ebeln, SapState sap, String tablesFixture) {
        def build = PlanFlows.build(ebeln, [tables: sap.tables(tablesFixture)])
        def c = PlanFlows.create(ebeln, [build: { Message m -> build.message.getBody(String) }])
        sap.applyAll(c.sapWrites)
        assert c.outcome == 'queued' : "Create ${ebeln}: ${c.outcome}"
        return PlanFlows.queue(c.queueMessage, 0).queueMessage
    }

    @Test
    @DisplayName('plan-01-create-confirmed: Scheduler to COMPLETE; payload and both SAP writes equal the recorded ones; a later scan does not resubmit')
    void plan01() {
        def sap = new SapState()
        def sent = PlanFlows.scheduler([ekko: InboundPlanSchedulerTest.ekko(['4500022887|UB  |20261117|1000|1300| ']), now: new Date()]).sent
        assert sent == ['{"ebeln":"4500022887","source":"SCHEDULER"}']

        def body = createAndQueue('4500022887', sap, BuildInboundPlanIDocTest.PLAN_01)
        assert sap.texts.F01 == 'IN_PROGRESS'

        def s = PlanFlows.submit(body, [amazon: respond('plan/submit/actual_plan-01_create_plan_response.json')])
        sap.applyAll(s.sapWrites)
        assertJsonEquals(expected('plan/submit/actual_plan-01_create_plan_payload.json'), s.amazonRequests[0].body, 'create payload')
        assert normalizeXml(s.sapWrites[0]) == normalizeXml(expected('plan/submit/actual_plan-01_sap_write_plan_id.xml'))

        def entry = selected('4500022887', s.dataStoreEntry)
        def g1 = PlanFlows.getAndConfirm(entry, [amazon: respond('plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json')])
        assert g1.outcome == 'NOT_READY' && !g1.dataStoreDeleted
        def g2 = PlanFlows.getAndConfirm(entry, [amazon: respond('plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json')])
        sap.applyAll(g2.sapWrites)
        assert normalizeXml(g2.sapWrites[0]) == normalizeXml(expected('plan/getandconfirm/actual_plan-01_sap_write_complete.xml'))
        assert g2.dataStoreDeleted && g2.email == null
        assert sap.texts == [F01: 'COMPLETE', F02: '6f2f0f70-ea23-4d21-8431-bc01a9811ee0']

        def again = PlanFlows.build('4500022887', [tables: sap.tables(BuildInboundPlanIDocTest.PLAN_01)])
        assert again.outcome == 'not-qualified' : 'the next scan sends it again; Build refuses it'
    }

    @Test
    @DisplayName('plan-02 -> plan-04 -> plan-03: CONSTRAINT writes FAILURE; Build then refuses (recorded response); after F01 = REPROCESS the PUT and confirm reach COMPLETE')
    void plan02to03() {
        def sap = new SapState(texts: [F01: 'IN_PROGRESS', F02: ''])   // SAP set the lock when it pushed the IDoc (Flow 6 path)

        // plan-02: the recorded queue body (pushed by SAP), submitted and polled to CONSTRAINT
        def s = PlanFlows.submit(sample('plan/submit/actual_plan-02_incoming_idoc.xml'), [amazon: respond('plan/submit/actual_plan-02_create_plan_response.json')])
        sap.applyAll(s.sapWrites)
        def g = PlanFlows.getAndConfirm(selected('4500022894', s.dataStoreEntry),
            [amazon: respond('plan/getandconfirm/actual_plan-02_get_inbound_plan_response.json'), monitorId: 'AGsEjMxUkA3YO5vgoG1T3UnoAVph'])
        sap.applyAll(g.sapWrites)
        assert g.outcome == 'CONSTRAINT' && g.email && g.dataStoreDeleted
        assert sap.texts == [F01: 'FAILURE', F02: '56461bd5-7402-4bd7-8d1c-77d2c9fd809a']

        // plan-04: the next scan; Build refuses with exactly the recorded response
        def b = PlanFlows.build('4500022894', [tables: sap.tables(BuildInboundPlanIDocTest.PLAN_03)])
        assertJsonEquals(expected('plan/build/actual_plan-04_build_response.json'), b.message.getBody(String), 'plan-04 Build response')

        // the user sets F01 = REPROCESS (the recorded Postman change)
        sap.apply(sample('postman/actual_reset-sto-f01-reprocess.xml'))
        assert sap.texts == [F01: 'REPROCESS', F02: '56461bd5-7402-4bd7-8d1c-77d2c9fd809a']

        // plan-03: Build -> Create -> Queue -> Submit (PUT) -> GET, confirm, GET -> COMPLETE
        def body = createAndQueue('4500022894', sap, BuildInboundPlanIDocTest.PLAN_03)
        assert BuildInboundPlanIDocTest.runTime(PlanMeta.strip(body)) == BuildInboundPlanIDocTest.recordedIdoc('plan/submit/actual_plan-03_incoming_idoc.xml')
        def put = PlanFlows.submit(body, [amazon: respond('plan/submit/actual_plan-03_update_plan_response.json')])
        assert put.branch('POST or PUT?') == 'PUT' && put.sapWrites.isEmpty()
        assertJsonEquals(expected('plan/submit/actual_plan-03_update_plan_payload.json'), put.amazonRequests[0].body, 'update payload')

        def entry = selected('4500022894', put.dataStoreEntry)
        assert PlanFlows.getAndConfirm(entry, [amazon: respond('plan/getandconfirm/actual_plan-03_get_inbound_plan_response_1.json')]).outcome == 'NOT_READY'
        def c = PlanFlows.getAndConfirm(entry, [amazon: { String op, Message m ->
            sample(op == 'GET' ? 'plan/getandconfirm/actual_plan-03_get_inbound_plan_response_2.json' : 'plan/getandconfirm/actual_plan-03_confirm_plan_response.json') }])
        assert c.outcome == 'NEEDS_CONFIRM' && c.amazonRequests*.operation == ['GET', 'CONFIRM']
        def done = PlanFlows.getAndConfirm(entry, [amazon: respond('plan/getandconfirm/actual_plan-03_get_inbound_plan_response_3.json')])
        sap.applyAll(done.sapWrites)
        assert normalizeXml(done.sapWrites[0]) == normalizeXml(expected('plan/getandconfirm/actual_plan-03_sap_write_complete.xml'))
        assert sap.texts == [F01: 'COMPLETE', F02: '56461bd5-7402-4bd7-8d1c-77d2c9fd809a']
    }

    @Test
    @DisplayName('plan-23 (new STO 4500022899): the recorded Flow 3 queue message to COMPLETE, with the recorded plan-01 Amazon responses carrying the new ids (synth); the F02 written is the plan id of the recorded shipment-03 IDoc')
    void plan23() {
        def sap = new SapState(texts: [F01: 'IN_PROGRESS', F02: ''])
        def q = PlanFlows.queue(sample('plan/create/actual_plan-23_queue_message.xml'), 0)
        def s = PlanFlows.submit(q.queueMessage, [amazon: respond('plan/submit/synth_plan-23_create_plan_response.json')])
        sap.applyAll(s.sapWrites)
        def planId = '0a658a6f-a8d5-47e0-9d55-70391fe99ba9'
        assert s.outcome == 'submitted' && s.amazonRequests*.operation == ['POST'] && sap.texts.F02 == planId
        def planIdWrite = expected('plan/submit/actual_plan-01_sap_write_plan_id.xml').replace('4500022887', '4500022899').replace('6f2f0f70-ea23-4d21-8431-bc01a9811ee0', planId)
        assert normalizeXml(s.sapWrites[0]) == normalizeXml(planIdWrite) : 'same write as plan-01, with the new ids'

        def entry = selected('4500022899', s.dataStoreEntry)
        assert PlanFlows.getAndConfirm(entry, [amazon: respond('plan/getandconfirm/synth_plan-23_get_inbound_plan_response_1.json')]).outcome == 'NOT_READY'
        def g = PlanFlows.getAndConfirm(entry, [amazon: respond('plan/getandconfirm/synth_plan-23_get_inbound_plan_response_2.json')])
        sap.applyAll(g.sapWrites)
        assert g.outcome == 'SUCCESS' && g.dataStoreDeleted && g.email == null
        def complete = expected('plan/getandconfirm/actual_plan-01_sap_write_complete.xml').replace('4500022887', '4500022899').replace('6f2f0f70-ea23-4d21-8431-bc01a9811ee0', planId)
        assert normalizeXml(g.sapWrites[0]) == normalizeXml(complete) : 'same COMPLETE write as plan-01, with the new ids'
        assert sap.texts == [F01: 'COMPLETE', F02: planId]

        // the delivery side: the recorded shipment-03 IDoc names this plan
        def shipmentBuild = new groovy.json.JsonSlurper().parseText(expected('shipment/build/actual_shipment-03_build_response.json'))
        def pid = new groovy.xml.XmlSlurper().parseText(shipmentBuild.idocXml).IDOC.E1EDL44.find { it.QUALF.text() == 'PID' }.BELNR.text()
        assert pid == sap.texts.F02 : 'the plan id Plan wrote to F02 is the plan id in the recorded shipment IDoc'
    }

    @Test
    @DisplayName('plan-05-submit-resource-exists: Read From Queue then Submit; 409 ResourceExists writes FAILURE, emails and parks in the DLQ; nothing reaches the Data Store')
    void plan05() {
        def sap = new SapState(texts: [F01: 'IN_PROGRESS', F02: ''])
        def logged = sample('plan/submit/actual_plan-05_incoming_idoc.xml')
        def q = PlanFlows.queue(PlanMeta.asSentToQueue(logged), 0)
        assert q.queueMessage == logged
        def error = new AdapterHttpError(sample('plan/submit/actual_plan-05_exception_message.txt').trim(), 409,
            sample('plan/submit/actual_plan-05_error_response_body.json'))
        def s = PlanFlows.submit(q.queueMessage, [amazon: { String op, Message m -> throw error }, monitorId: 'AGsEifIywH2C_DY7zywnwkpNLgrV'])
        sap.applyAll(s.sapWrites)
        assert s.outcome == 'failed' && s.email && s.dlq && s.dataStoreEntry == null
        assert sap.texts.F01 == 'FAILURE'
        def b = PlanFlows.build('4500022893', [tables: sap.tables(BuildInboundPlanIDocTest.PLAN_01)])
        assert b.outcome == 'not-qualified' : 'a FAILURE is not picked up again until someone sets REPROCESS'
    }
}
