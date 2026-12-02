package com.amazon.mcf.inbound.test.plan

import com.amazon.mcf.inbound.test.AdapterHttpError
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.securestore.SecureStoreService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*
import static com.amazon.mcf.inbound.test.plan.SubmitInboundPlanTest.assertEmail
import static com.amazon.mcf.inbound.test.plan.SubmitInboundPlanTest.headerTexts

/**
 * Flow 9 GetAndConfirmInboundPlan, one Data Store entry per run: getInboundPlan in; the outcome, the confirm call, the SAP writeback,
 * the email and the Data Store delete out. The entry is built by PlanFlows.entry (synth: its timestamp must be relative to now);
 * the Amazon responses are the recorded ones (actual_) or derived from them (synth_).
 * Expected outcomes follow the design's outcome tables (Flow 5 and Appendix D): no Poll outcome goes to the DLQ.
 */
class GetAndConfirmInboundPlanTest {

    static final Map RECIPIENTS = [alertMailToFunctional: 'functional@test.invalid', alertMailToTechnical: 'technical@test.invalid']

    @BeforeEach
    void clean() { SecureStoreService.CREDENTIALS.clear() }

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    private static Closure get(String fixture, String confirmFixture = null) {
        def body = sample(fixture)
        def confirm = confirmFixture ? sample(confirmFixture) : null
        return { String op, Message m -> op == 'GET' ? body : (confirm ?: '{"id":"' + m.getProperty('planId') + '"}') }
    }

    private static void assertKept(r) {
        assert r.sapWrites.isEmpty() && !r.dataStoreDeleted && r.email == null : 'entry kept, nothing written or sent'
    }

    // ------------------------------------------------------------------------------------------------ recorded polls

    @Test
    @DisplayName('plan-01 / plan-18-poll-not-ready: operation IN_PROGRESS is NOT_READY; entry kept, nothing written')
    void plan01Poll1() {
        def r = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'),
            [amazon: get('plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json')])
        assert r.outcome == 'NOT_READY' && r.branch('Outcome?') == 'NOT READY OR FAILED'
        assert r.message.getHeader('SAP_ApplicationID') == '4500022887' : 'Monitor reference = STO number'
        assertKept(r)
    }

    @Test
    @DisplayName('plan-01-create-confirmed: CONFIRMED is SUCCESS; the COMPLETE writeback equals the recorded one; no email; entry deleted')
    void plan01Poll2() {
        def r = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'),
            [amazon: get('plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json')])
        assert r.outcome == 'SUCCESS'
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('plan/getandconfirm/actual_plan-01_sap_write_complete.xml'))
        assert r.email == null && r.dataStoreDeleted
    }

    @Test
    @DisplayName('plan-02-constraint-violation: CRITICAL violations are CONSTRAINT; FAILURE writeback and functional email equal the recorded ones')
    void plan02() {
        def r = PlanFlows.getAndConfirm(PlanFlows.entry('4500022894', '56461bd5-7402-4bd7-8d1c-77d2c9fd809a'),
            [amazon: get('plan/getandconfirm/actual_plan-02_get_inbound_plan_response.json'), monitorId: 'AGsEjMxUkA3YO5vgoG1T3UnoAVph'])
        assert r.outcome == 'CONSTRAINT' && r.branch('Outcome?') == 'Terminal'
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('plan/getandconfirm/actual_plan-02_sap_write_failure.xml'))
        assertEmail(r, expected('plan/getandconfirm/actual_plan-02_email.txt'))
        assert r.dataStoreDeleted
    }

    @Test
    @DisplayName('plan-03-reprocess-update-confirm: NOT_READY, then NEEDS_CONFIRM sends the confirm, then SUCCESS with the recorded writeback')
    void plan03() {
        def e = PlanFlows.entry('4500022894', '56461bd5-7402-4bd7-8d1c-77d2c9fd809a')
        def r1 = PlanFlows.getAndConfirm(e, [amazon: get('plan/getandconfirm/actual_plan-03_get_inbound_plan_response_1.json')])
        assert r1.outcome == 'NOT_READY'
        assertKept(r1)

        def r2 = PlanFlows.getAndConfirm(e, [amazon: get('plan/getandconfirm/actual_plan-03_get_inbound_plan_response_2.json',
                                                          'plan/getandconfirm/actual_plan-03_confirm_plan_response.json')])
        assert r2.outcome == 'NEEDS_CONFIRM' && r2.branch('Outcome?') == 'Needs Confirm'
        assert r2.amazonRequests*.operation == ['GET', 'CONFIRM'] && r2.amazonRequests[1].planId == '56461bd5-7402-4bd7-8d1c-77d2c9fd809a'
        assertKept(r2)

        def r3 = PlanFlows.getAndConfirm(e, [amazon: get('plan/getandconfirm/actual_plan-03_get_inbound_plan_response_3.json')])
        assert r3.outcome == 'SUCCESS'
        assert normalizeXml(r3.sapWrites[0]) == normalizeXml(expected('plan/getandconfirm/actual_plan-03_sap_write_complete.xml'))
        assert r3.dataStoreDeleted
    }

    // ------------------------------------------------------------------------------------------------ real Data Store entry

    /** A part cut from the real Select response, for the case the Parse Entry step is given only the <message> element. The real Get flow input is the whole <messages> wrapper (plan-26). */
    static String splitPart(String select) { (select =~ /(?s)<message id=.*?<\/message>/)[0] }

    @Test
    @DisplayName('plan-25 (real Data Store Select response, STO 4500022903): Parse Entry reads the entry, whether it gets the split part or the whole <messages> wrapper')
    void realSelectEntry() {
        def select = sample('plan/poll/actual_plan-25_select_response.xml')
        [splitPart(select), select].each { body ->
            def m = message(body)
            initialParameters('plan', 'getandconfirm', m)
            run('plan', 'getandconfirm', '01_ParseEntry.groovy', 'processData', m)
            assert m.getProperty('ebeln') == '4500022903' && m.getProperty('inboundPlanId') == 'fcdb6f47-a553-4cbb-b834-aa598cf2e0e3'
            assert m.getProperty('entryTimestamp') == '2026-11-24T15:57:38Z' && m.getHeader('SAP_ApplicationID') == '4500022903'
        }
    }

    @Test
    @DisplayName('plan-25 (real entry, CONFIRMED plan): the per-entry flow reads the real entry, GETs the plan and ends in SUCCESS with the COMPLETE write; the GET response is the recorded plan-01 one with the plan id and STO swapped in')
    void realSelectEntryToSuccess() {
        def part = splitPart(sample('plan/poll/actual_plan-25_select_response.xml'))
        def confirmed = sample('plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json')
            .replace('6f2f0f70-ea23-4d21-8431-bc01a9811ee0', 'fcdb6f47-a553-4cbb-b834-aa598cf2e0e3').replace('"externalReferenceId":"4500022887"', '"externalReferenceId":"4500022903"')
        def r = PlanFlows.getAndConfirm(part, [amazon: { String op, Message m -> confirmed }])
        assert r.outcome == 'SUCCESS' && r.dataStoreDeleted && r.email == null
        assert r.amazonRequests[0].planId == 'fcdb6f47-a553-4cbb-b834-aa598cf2e0e3'
        def t = headerTexts(r.sapWrites[0])
        assert t.F01 == 'COMPLETE' && t.F02 == 'fcdb6f47-a553-4cbb-b834-aa598cf2e0e3'
        assert new groovy.xml.XmlSlurper().parseText(r.sapWrites[0]).PURCHASEORDER.text() == '4500022903'
    }

    @Test
    @DisplayName('plan-25: the entry Submit writes to the Data Store has the same elements, in the same order, as the real Select response (the timestamp aside)')
    void submitEntryMatchesRealSelect() {
        def real = sample('plan/poll/actual_plan-25_select_response.xml')
        def idoc = sample('plan/submit/actual_plan-01_incoming_idoc.xml')
        def s = PlanFlows.submit(idoc, [amazon: { String op, Message m -> '{"id":"fcdb6f47-a553-4cbb-b834-aa598cf2e0e3"}' }])
        def stored = "<messages><message id=\"${s.message.getHeader('SapDataStoreId')}\">${s.dataStoreEntry}</message></messages>".toString()
        def shape = { String x -> x.trim().replaceAll(/<\?xml[^>]*\?>/, '').replaceAll(/>[^<>]+</, '><').replaceAll(/id="[^"]*"/, 'id=""') }   // element structure only: drop the values
        assert shape(stored) == shape(real)
        assert (s.dataStoreEntry =~ /<timestamp>\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z<\/timestamp>/).find() && (real =~ /<timestamp>\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z<\/timestamp>/).find()
        assert s.message.getHeader('SapDataStoreId') == '4500022887' : 'the entry id is the STO number, as in the real response (message id)'
    }

    @Test
    @DisplayName('plan-26 (real Get flow input and real BAPI_PO_CHANGE response, STO 4500022904): the flow, given the Trace payload, writes what SAP holds afterwards: F01, F02, F16, the line item text and REF_1')
    void plan26RealWriteMatchesSapState() {
        def payloads = (1..4).collect { sample("plan/getandconfirm/actual_plan-26_getandconfirm_payload_${it}.xml") }
        assert payloads.toSet().size() == 1 && payloads[0] == sample('plan/poll/actual_plan-26_select_response.xml') &&
               payloads[0] == sample('plan/poll/actual_plan-26_poller_end_payload.xml') : 'the Poller and the Get flow payloads are the same text'
        def r = PlanFlows.getAndConfirm(payloads[0], [amazon: { String op, Message m -> sample('plan/getandconfirm/synth_plan-26_get_inbound_plan_response_2.json') }])
        assert r.outcome == 'SUCCESS' && r.dataStoreDeleted && r.email == null && r.message.getHeader('SAP_ApplicationID') == '4500022904'
        def sent = new groovy.xml.XmlSlurper().parseText(r.sapWrites[0])
        def sap = new groovy.xml.XmlSlurper().parseText(sample('plan/getandconfirm/actual_plan-26_bapi_po_change_response_complete.xml').replaceFirst(/^\s*<\?xml[^>]*\?>/, ''))
        assert sent.PURCHASEORDER.text() == sap.EXPHEADER.PO_NUMBER.text()
        assert sent.POHEADER.REF_1.text() == sap.EXPHEADER.REF_1.text() : 'Amazon reference id'
        assert sent.POTEXTHEADER.item.collectEntries { [(it.TEXT_ID.text()): it.TEXT_LINE.text()] } == sap.POTEXTHEADER.item.collectEntries { [(it.TEXT_ID.text()): it.TEXT_LINE.text()] }
        assert sent.POTEXTITEM.item.collectEntries { [(it.TEXT_ID.text()): it.TEXT_LINE.text()] } == sap.POTEXTITEM.item.collectEntries { [(it.TEXT_ID.text()): it.TEXT_LINE.text()] }
        assert sap.RETURN.item*.TYPE*.text() == ['S'] : 'SAP reported success'
        def check = message(sample('plan/getandconfirm/actual_plan-26_bapi_po_change_response_complete.xml'))
        run('plan', 'getandconfirm', 'CheckBapiReturn.groovy', 'processData', check)   // does not throw
    }

    // ------------------------------------------------------------------------------------------------ synthesized outcomes

    @Test
    @DisplayName('plan-10-poll-timeout: still IN_PROGRESS after maxPlanAgeHours is TIMEOUT; FAILURE writeback, technical email, entry deleted')
    void plan10() {
        def r = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0', 7),
            [amazon: get('plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json'), parameters: RECIPIENTS])
        assert r.outcome == 'TIMEOUT'
        def t = headerTexts(r.sapWrites[0])
        assert t.F01 == 'FAILURE' && t.F02 == '6f2f0f70-ea23-4d21-8431-bc01a9811ee0' : 'F02 keeps the plan id for a REPROCESS'
        assert r.email.to == 'technical@test.invalid' && r.dataStoreDeleted
    }

    @Test
    @DisplayName('plan-11-plan-closed: plan status CLOSED; F01 = CLOSED, F02 cleared, functional email, entry deleted')
    void plan11() {
        def r = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'),
            [amazon: get('plan/getandconfirm/synth_plan-11_get_inbound_plan_response_closed.json'), parameters: RECIPIENTS])
        assert r.outcome == 'CLOSED'
        def t = headerTexts(r.sapWrites[0])
        assert t.F01 == 'CLOSED' && t.containsKey('F02') && t.F02 == '' : 'F02 is cleared: the plan id is dead'
        assert r.email.to == 'functional@test.invalid' && r.dataStoreDeleted
    }

    @Test
    @DisplayName('OP_FAILED before the age limit: entry kept, nothing written or sent, no confirm')
    void opFailed() {
        def r = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'),
            [amazon: get('plan/getandconfirm/synth_plan-op-failed_get_inbound_plan_response.json'), parameters: RECIPIENTS])
        assert r.outcome == 'OP_FAILED' && r.amazonRequests*.operation == ['GET']
        assertKept(r)
    }

    @Test
    @DisplayName('plan-19-success-with-warnings: SUCCESS writeback; information email only when alertInfoEnabled is true')
    void plan19() {
        def resp = 'plan/getandconfirm/synth_plan-19_get_inbound_plan_response_warnings.json'
        def off = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'), [amazon: get(resp), parameters: RECIPIENTS])
        assert off.outcome == 'SUCCESS' && headerTexts(off.sapWrites[0]).F01 == 'COMPLETE'
        assert off.email == null : 'alertInfoEnabled is false in the shipped configuration'

        def on = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'),
            [amazon: get(resp), parameters: RECIPIENTS + [alertInfoEnabled: 'true']])
        assert on.message.getProperty('alertType') == 'I' && on.email.to == 'functional@test.invalid'
        assert on.email.body.toString().contains('TEST_WARNING')
    }

    @Test
    @DisplayName('plan-09-poll-read-error: getInboundPlan fails; F/T notify once, R is silent until the age limit; the entry always stays')
    void plan09() {
        def url = 'https://sandbox.sellingpartnerapi-na.amazon.com/inbound/2026-07-30/inbound-plans/6f2f0f70-ea23-4d21-8431-bc01a9811ee0'
        def failing = { int st, String f -> def b = sample(f); { String op, Message m -> throw AdapterHttpError.of(url, st, b) } }

        def notFound = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'),
            [amazon: { String op, Message m -> throw AdapterHttpError.of(url, 404, '{"errors":[{"code":"ResourceNotFoundError","message":"The specified resource does not exist."}]}') },
             parameters: RECIPIENTS])
        assert notFound.outcome == 'read-error' && notFound.message.getProperty('errorClass') == 'F'
        assert notFound.email.to == 'functional@test.invalid' && notFound.sapWrites.isEmpty() && !notFound.dataStoreDeleted

        def again = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'),
            [amazon: { String op, Message m -> throw AdapterHttpError.of(url, 404, '') }, parameters: RECIPIENTS, noteExists: true])
        assert again.email == null : 'the same case is notified once (dedup note found)'

        def young = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'),
            [amazon: failing(503, 'common/synth_error_503_service_unavailable.json'), parameters: RECIPIENTS])
        assert young.message.getProperty('errorClass') == 'R' && young.email == null : 'R is silent before maxPlanAgeHours'

        def old = PlanFlows.getAndConfirm(PlanFlows.entry('4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0', 7),
            [amazon: failing(503, 'common/synth_error_503_service_unavailable.json'), parameters: RECIPIENTS])
        assert old.message.getProperty('alertType') == 'T' && old.email.to == 'technical@test.invalid' && !old.dataStoreDeleted
    }
}
