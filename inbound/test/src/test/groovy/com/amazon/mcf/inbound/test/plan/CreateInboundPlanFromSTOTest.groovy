package com.amazon.mcf.inbound.test.plan

import com.sap.gateway.ip.core.customdev.util.Message
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*
import static com.amazon.mcf.inbound.test.plan.SubmitInboundPlanTest.headerTexts

/**
 * Flow 3 CreateInboundPlanFromSTO, one STO per run: the BuildInboundPlanIDoc response in (stand-in for the ProcessDirect call to Flow 2);
 * the IN_PROGRESS lock, the queue message and the Monitor reference out. No Create outcome goes to the DLQ: a failure ends in Error End
 * and the scheduler picks the STO up again on the next run.
 */
class CreateInboundPlanFromSTOTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    private static Closure build(String fixture) {
        def body = sample(fixture)
        return { Message m -> body }
    }

    @Test
    @DisplayName('plan-01-create-confirmed (Create step): qualifies; F01 = IN_PROGRESS lock, then the IDoc goes to the queue with a new token')
    void plan01() {
        def r = PlanFlows.create('4500022887', [build: build('plan/create/synth_plan-01_build_response.json')])
        assert r.outcome == 'queued' && r.branch('Qualifies?') == 'Qualified'
        assert r.message.getHeader('SAP_ApplicationID') == '4500022887'
        assert r.sapWrites.size() == 1
        assert headerTexts(r.sapWrites[0]) == [F01: 'IN_PROGRESS'] : 'the lock writes F01 only'
        assert new groovy.xml.XmlSlurper().parseText(r.sapWrites[0]).PURCHASEORDER.text() == '4500022887'

        def meta = PlanMeta.read(r.queueMessage)
        assert meta.keySet() == ['idempotencyToken', 'ebeln'] as Set && meta.ebeln == '4500022887'
        assert PlanMeta.isUuid(meta.idempotencyToken)

        def recorded = sample('plan/queue/actual_plan-01_queue_message.xml')
        // trim: the extractor cannot see line breaks at the ends of a logged attachment; it writes each file with one final line break
        assert PlanMeta.strip(r.queueMessage).trim() == PlanMeta.strip(recorded).trim() : 'the IDoc after the comment equals the recorded one'
    }

    @Test
    @DisplayName('plan-22 (TestInboundPlan, pasted run, STO 4500022898): the recorded Build response gives the lock and the queue message Flow 3 really sent')
    void plan22() {
        def r = PlanFlows.create('4500022898', [build: { Message m -> expected('plan/build/actual_plan-22_build_response.json') }])
        assert r.outcome == 'queued' && r.message.getHeader('SAP_ApplicationID') == '4500022898'
        assert headerTexts(r.sapWrites[0]) == [F01: 'IN_PROGRESS']
        def recorded = sample('plan/create/actual_plan-22_queue_message.xml')
        def meta = PlanMeta.read(r.queueMessage)
        assert meta.keySet() == PlanMeta.read(recorded).keySet() && meta.keySet() == ['idempotencyToken', 'ebeln'] as Set
        assert meta.ebeln == '4500022898' && PlanMeta.isUuid(meta.idempotencyToken) && meta.idempotencyToken != PlanMeta.read(recorded).idempotencyToken
        // the Monitor view is indented and the two runs have their own run time, so compare the IDoc as XML without CREDAT and CRETIM
        assert r.queueMessage.startsWith('<?xml version="1.0" encoding="UTF-8"?>\n<!--PLANMETA ') : 'the comment follows the declaration'
        assert normalizeXml(runTime(PlanMeta.strip(r.queueMessage))) == normalizeXml(runTime(PlanMeta.strip(recorded)))
    }

    @Test
    @DisplayName('plan-24 (real SAP reads and real Flow 3 output, STO 4500022901): Flow 2 then Flow 3 give the queue message the tenant sent; Flow 8 and Submit read it')
    void plan24() {
        def b = PlanFlows.build('4500022901', [tables: SapTables.recorded24()])
        def r = PlanFlows.create('4500022901', [build: { Message m -> b.message.getBody(String) }])
        assert r.outcome == 'queued' && r.message.getHeader('SAP_ApplicationID') == '4500022901'
        assert headerTexts(r.sapWrites[0]) == [F01: 'IN_PROGRESS']
        def recorded = sample('plan/create/actual_plan-24_queue_message.xml')
        def meta = PlanMeta.read(r.queueMessage)
        assert meta.keySet() == PlanMeta.read(recorded).keySet() && meta.ebeln == '4500022901' && meta.idempotencyToken != PlanMeta.read(recorded).idempotencyToken
        assert normalizeXml(runTime(PlanMeta.strip(r.queueMessage))) == normalizeXml(runTime(PlanMeta.strip(recorded))) : 'the IDoc equals the one the tenant queued'

        def q = PlanFlows.queue(recorded, 0)
        assert PlanMeta.read(q.queueMessage).idempotencyToken == 'd7ee4a97-d7d9-4ebe-9fe7-c795d290f3bc'
        def s = PlanFlows.submit(q.queueMessage)
        assert s.outcome == 'submitted' && s.amazonRequests*.operation == ['POST'] && s.message.getProperty('facilityId') == 'BNA6'
    }

    @Test
    @DisplayName('plan-23 (TestInboundPlan, new STO 4500022899): Flow 2 then Flow 3 reproduce the recorded queue message; the lock, the token and the Monitor reference are right')
    void plan23() {
        def b = PlanFlows.build('4500022899', [tables: SapTables.of('plan/build/synth_plan-23_sap_tables.json')])
        assert b.outcome == 'qualifies'
        def r = PlanFlows.create('4500022899', [build: { Message m -> b.message.getBody(String) }])
        assert r.outcome == 'queued' && r.message.getHeader('SAP_ApplicationID') == '4500022899'
        assert headerTexts(r.sapWrites[0]) == [F01: 'IN_PROGRESS']
        def recorded = sample('plan/create/actual_plan-23_queue_message.xml')
        def meta = PlanMeta.read(r.queueMessage)
        assert meta.keySet() == PlanMeta.read(recorded).keySet() && meta.ebeln == '4500022899'
        assert PlanMeta.isUuid(meta.idempotencyToken) && meta.idempotencyToken != PlanMeta.read(recorded).idempotencyToken
        assert normalizeXml(runTime(PlanMeta.strip(r.queueMessage))) == normalizeXml(runTime(PlanMeta.strip(recorded)))
    }

    @Test
    @DisplayName('plan-23 (recorded Flow 3 output): Flow 8 and Submit read it; POST for STO 4500022899 to BNA6 with the recorded token')
    void plan23Queue() {
        def fromCreate = sample('plan/create/actual_plan-23_queue_message.xml')
        def q = PlanFlows.queue(fromCreate, 0)
        assert PlanMeta.read(q.queueMessage).ebeln == '4500022899' && PlanMeta.read(q.queueMessage).idempotencyToken == 'ab4e6902-b82c-456a-a02e-f8e16d5b9de3'
        def s = PlanFlows.submit(q.queueMessage)
        assert s.outcome == 'submitted' && s.amazonRequests*.operation == ['POST'] && s.message.getProperty('facilityId') == 'BNA6'
    }

    static String runTime(String idoc) {
        idoc.replaceAll(/<CREDAT>\d{8}<\/CREDAT>/, '<CREDAT>#</CREDAT>').replaceAll(/<CRETIM>\d{6}<\/CRETIM>/, '<CRETIM>#</CRETIM>')
    }

    @Test
    @DisplayName('plan-01 Create then Queue: Flow 8 turns the Create queue message into the recorded Flow 4 input, the token aside')
    void plan01CreateThenQueue() {
        def c = PlanFlows.create('4500022887', [build: build('plan/create/synth_plan-01_build_response.json')])
        def q = PlanFlows.queue(c.queueMessage, 0)
        def token = PlanMeta.read(c.queueMessage).idempotencyToken
        assert PlanMeta.read(q.queueMessage).idempotencyToken == token : 'the token survives the queue'
        def recorded = sample('plan/submit/actual_plan-01_incoming_idoc.xml')
        assert q.queueMessage.trim() == PlanMeta.replace(recorded, PlanMeta.read(recorded) + [idempotencyToken: token]).trim()
    }

    @Test
    @DisplayName('plan-04-not-qualified (Create step): the recorded Build response says no; no lock, no queue message')
    void plan04() {
        def r = PlanFlows.create('4500022894', [build: { Message m -> expected('plan/build/actual_plan-04_build_response.json') }])
        assert r.outcome == 'not-qualified' && r.branch('Qualifies?') == 'Not Qualified'
        assert r.message.getHeader('SAP_ApplicationID') == '4500022894'
        assert r.sapWrites.isEmpty() && r.queueMessage == null
    }

    @Test
    @DisplayName('Monitor reference: the STO number is padded to 10 digits; an unreadable body leaves it unset')
    void monitorReference() {
        def m = message('{"ebeln":"22887","source":"TEST"}')
        run('plan', 'create', '00_SetMonitorReference.groovy', 'setMonitorReference', m)
        assert m.getHeader('SAP_ApplicationID') == '0000022887'
        def bad = message('not json')
        run('plan', 'create', '00_SetMonitorReference.groovy', 'setMonitorReference', bad)
        assert bad.getHeader('SAP_ApplicationID') == null
    }
}
