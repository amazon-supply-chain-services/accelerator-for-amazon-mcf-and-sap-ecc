package com.amazon.mcf.inbound.test.plan

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * CheckBapiReturn (a copy in Flows 3, 4 and 9) after every BAPI_PO_CHANGE write: it throws only for a RETURN row of type E or A.
 * The recorded response for an unknown text type (STO 4500022894, text F99) holds an S row and a W row and no E row, so SAP did not
 * report an error and the flows carry on. The E case is the recorded response for a PO that a user had open in ME22N.
 */
class BapiReturnCheckTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static void check(String flow, String body) {
        run('plan', flow, 'CheckBapiReturn.groovy', 'processData', message(body))
    }

    @Test
    @DisplayName('Real BAPI_PO_CHANGE response to a write with an unknown text type: only S and W rows, so the check passes and the write is silently ignored by SAP')
    void unknownTextTypePasses() {
        def body = sample('common/actual_bapi_po_change_response_unknown_text_type.xml')
        ['create', 'submit', 'getandconfirm'].each { flow -> check(flow, body) }
        def rows = new groovy.xml.XmlSlurper().parseText(body).RETURN.item
        assert rows*.TYPE*.text() == ['S', 'W'] && rows[1].MESSAGE.text() == 'Text type F99 does not exist - entry will be ignored'
    }

    static final String LOCKED_MESSAGE = 'BAPI RETURN error: E ME/006 User TESTUSR already processing Purchase order 4500022895'

    static def lockedBapi() { def b = sample('common/actual_bapi_po_change_response_po_locked.xml'); { String req -> b } }

    @Test
    @DisplayName('Real BAPI_PO_CHANGE response for a PO open in ME22N (E ME/006): the check throws in all three flows; the response echoes the request texts')
    void lockedPoThrows() {
        def body = sample('common/actual_bapi_po_change_response_po_locked.xml')
        ['create', 'submit', 'getandconfirm'].each { flow ->
            def e = null
            try { check(flow, body) } catch (Throwable t) { e = t }
            assert e?.message == LOCKED_MESSAGE : "${flow}: ${e}"
        }
    }

    @Test
    @DisplayName('plan-20-lock-write-rejected (real response): the IN_PROGRESS lock write hits a locked PO; Flow 3 ends in Error End, nothing is queued; the next scheduler run tries again')
    void lockWriteRejected() {
        def e = null
        try { PlanFlows.create('4500022887', [build: { m -> sample('plan/create/synth_plan-01_build_response.json') }, bapi: lockedBapi()]) } catch (Throwable t) { e = t }
        assert e?.message == LOCKED_MESSAGE
    }

    @Test
    @DisplayName('A locked PO when Submit writes F02 after a successful POST: unclassified, so class R; before the last attempt the queue redelivers (nothing written, mailed or parked)')
    void f02WriteLockedBeforeLastAttempt() {
        def r = PlanFlows.submit(sample('plan/submit/actual_plan-01_incoming_idoc.xml'),
            [amazon: { String op, m -> sample('plan/submit/actual_plan-01_create_plan_response.json') }, bapi: lockedBapi()])
        assert r.amazonRequests*.operation == ['POST'] && r.error.message == LOCKED_MESSAGE
        assert r.message.getProperty('errorClass') == 'R' && r.message.getProperty('unclassified') == 'true'
        assert r.outcome == 'retry' && r.email == null && r.dlq == null
    }

    @Test
    @DisplayName('A locked PO on the last attempt: Flow 4 cannot write its FAILURE either, so the error leaves Flow 4; Flow 8 reports it as T by email, with no SAP write and no DLQ message')
    void f02WriteLockedOnLastAttempt() {
        def e = null
        try {
            PlanFlows.submit(sample('plan/submit/synth_plan-08_incoming_idoc_last_attempt.xml'),
                [amazon: { String op, m -> sample('plan/submit/actual_plan-01_create_plan_response.json') }, bapi: lockedBapi(),
                 parameters: [alertMailToTechnical: 'technical@test.invalid']])
        } catch (Throwable t) { e = t }
        assert e?.message == LOCKED_MESSAGE : 'the FAILURE write is refused too, so the exception escapes Flow 4'
        def f8 = PlanFlows.queueFinalFailure(sample('plan/submit/synth_plan-08_incoming_idoc_last_attempt.xml'), e, 3,
            [parameters: [alertMailToTechnical: 'technical@test.invalid']])
        assert f8.outcome == 'notified' && f8.email.to == 'technical@test.invalid' && f8.email.body.toString().contains('User TESTUSR already processing')
        assert f8.sapWrites.isEmpty() && f8.dlq == null
    }

    @Test
    @DisplayName('The empty RETURN the stand-ins send by default passes')
    void emptyReturnPasses() {
        check('create', PlanFlows.BAPI_OK)
    }

    @Test
    @DisplayName('The real response also shows the PO texts SAP holds after a plan-03 style run: F01 COMPLETE, F02 the plan id, F16 "COMPLETE|CONFIRMED|"')
    void textsAfterRun() {
        def d = new groovy.xml.XmlSlurper().parseText(sample('common/actual_bapi_po_change_response_unknown_text_type.xml'))
        assert d.POTEXTHEADER.item.collectEntries { [(it.TEXT_ID.text()): it.TEXT_LINE.text()] } ==
               [F01: 'COMPLETE', F02: '56461bd5-7402-4bd7-8d1c-77d2c9fd809a', F16: 'COMPLETE|CONFIRMED|']
    }
}
