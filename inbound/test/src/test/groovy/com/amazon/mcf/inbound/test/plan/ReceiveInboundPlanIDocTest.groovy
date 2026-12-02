package com.amazon.mcf.inbound.test.plan

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Flow 6 ReceiveInboundPlanIDoc (SAP push): what the IDoc sender adapter delivers in; the queue message out. No SAP write (SAP set the
 * lock itself), no DLQ, no email: a body without an IDoc ends in Error End.
 *
 * The sender is the IDoc SOAP adapter (sap:IDOC, IDoc SOAP), which removes the SOAP envelope, so the flow input is the bare ORDERS05:
 * the recorded Postman push without its envelope (synth). Assumption: the adapter hands over the document unchanged otherwise; the
 * tenant run of that push (email actual_plan-02_email_sto-4500022895.txt) supports it, and it stays on the tenant checklist.
 */
class ReceiveInboundPlanIDocTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    private static void assertQueued(String input, String queued) {
        def meta = PlanMeta.read(queued)
        assert meta.keySet() == ['idempotencyToken', 'ebeln'] as Set
        assert PlanMeta.isUuid(meta.idempotencyToken) && meta.ebeln == '4500022895'
        assert PlanMeta.strip(queued) == input : 'the IDoc is passed on unchanged'
    }

    /** Flow 8 then the first step of Flow 4 on the queued message: SubmitInboundPlan finds the STO number and maps the ship-to. */
    private static void assertSubmitReads(String queued) {
        def q = PlanFlows.queue(queued, 0)
        def m = message(q.queueMessage)
        initialParameters('plan', 'submit', m)
        run('plan', 'submit', '01_ParseIdoc.groovy', 'processData', m)
        assert m.getProperty('ebeln') == '4500022895' && m.getHeader('SAP_ApplicationID') == '4500022895'
        assert m.getProperty('facilityId') == 'BNA7' : 'ship-to 0000001188 maps to BNA7 in the shipped facilityMap'
        assert m.getHeader('idempotencyToken') == PlanMeta.read(queued).idempotencyToken
    }

    @Test
    @DisplayName('plan-06-sap-push: the IDoc SOAP sender adapter removes the envelope; the synth bare ORDERS05 is the recorded Postman push without it')
    void bareIsThePushWithoutEnvelope() {
        def push = sample('postman/actual_push-plan-idoc_request.xml')
        def inner = push.replaceFirst(/(?s)^.*?<soap:Body>\s*/, '').replaceFirst(/(?s)\s*<\/soap:Body>.*$/, '')
        def bare = PlanMeta.strip(sample('plan/receive/synth_plan-06_bare_orders05.xml')).replaceFirst(/(?s)^\s*<!--.*?-->/, '')
        assert normalizeXml(inner) == normalizeXml(bare) : 'only the envelope (and the synth note) differ'
    }

    @Test
    @DisplayName('plan-06-sap-push (bare ORDERS05, as the IDoc SOAP adapter delivers it): queued with PLANMETA ebeln 4500022895; Submit reads it')
    void bareIdoc() {
        def input = sample('plan/receive/synth_plan-06_bare_orders05.xml')
        def r = PlanFlows.receive(input)
        assert r.outcome == 'queued' && r.sapWrites.isEmpty() && r.email == null
        assertQueued(input, r.queueMessage)
        assertSubmitReads(r.queueMessage)
    }

    @Test
    @DisplayName('Envelope left on (not what the adapter delivers): Flow 6 still finds the STO number; Flow 4 would refuse the body')
    void envelopeLeftOn() {
        def input = sample('postman/actual_push-plan-idoc_request.xml')
        def r = PlanFlows.receive(input)
        assertQueued(input, r.queueMessage)
    }

    @Test
    @DisplayName('A body without an IDoc: Error End, nothing queued')
    void notAnIdoc() {
        def e = null
        try { PlanFlows.receive('<hello/>') } catch (Throwable t) { e = t }
        assert e?.message == 'ReceiveInboundPlanIDoc: no IDoc document found in inbound payload'
    }
}
