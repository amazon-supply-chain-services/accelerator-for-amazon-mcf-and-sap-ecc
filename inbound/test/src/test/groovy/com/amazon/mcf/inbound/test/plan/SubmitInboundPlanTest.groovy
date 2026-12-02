package com.amazon.mcf.inbound.test.plan

import com.amazon.mcf.inbound.test.AdapterHttpError
import com.amazon.mcf.inbound.test.FlowResult
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.securestore.SecureStoreService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Flow 4 SubmitInboundPlan: the queue body in; the Amazon request, the SAP writes, the Data Store entry, the email and the DLQ message out.
 * Recorded rows use the tenant capture (actual_ fixtures) for both the input and the expected output.
 */
class SubmitInboundPlanTest {

    @BeforeEach
    void clean() { SecureStoreService.CREDENTIALS.clear() }

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    private static Closure respond(String body) { { String op, Message m -> body } }

    // ------------------------------------------------------------------------------------------------ recorded runs

    @Test
    @DisplayName('plan-01-create-confirmed: POST payload and F02 plan id write equal the recorded ones; Data Store entry written')
    void plan01() {
        def r = PlanFlows.submit(sample('plan/submit/actual_plan-01_incoming_idoc.xml'),
            [amazon: respond(sample('plan/submit/actual_plan-01_create_plan_response.json'))])
        assert r.outcome == 'submitted'
        assert r.branch('POST or PUT?') == 'POST'
        assertJsonEquals(expected('plan/submit/actual_plan-01_create_plan_payload.json'), r.amazonRequests[0].body, 'createAndConfirmInboundPlan payload')
        assert r.sapWrites.size() == 1
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('plan/submit/actual_plan-01_sap_write_plan_id.xml'))
        assertDataStoreEntry(r, '4500022887', '6f2f0f70-ea23-4d21-8431-bc01a9811ee0')
        assert r.email == null && r.dlq == null
    }

    @Test
    @DisplayName('plan-02-constraint-violation (submit part): POST payload and F02 plan id write equal the recorded ones')
    void plan02() {
        def r = PlanFlows.submit(sample('plan/submit/actual_plan-02_incoming_idoc.xml'),
            [amazon: respond(sample('plan/submit/actual_plan-02_create_plan_response.json'))])
        assert r.outcome == 'submitted' && r.branch('POST or PUT?') == 'POST'
        assertJsonEquals(expected('plan/submit/actual_plan-02_create_plan_payload.json'), r.amazonRequests[0].body, 'createAndConfirmInboundPlan payload')
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('plan/submit/actual_plan-02_sap_write_plan_id.xml'))
        assertDataStoreEntry(r, '4500022894', '56461bd5-7402-4bd7-8d1c-77d2c9fd809a')
    }

    @Test
    @DisplayName('plan-03-reprocess-update-confirm (submit part): REPROCESS sends a PUT with the recorded payload; no F02 write')
    void plan03() {
        def r = PlanFlows.submit(sample('plan/submit/actual_plan-03_incoming_idoc.xml'),
            [amazon: respond(sample('plan/submit/actual_plan-03_update_plan_response.json'))])
        assert r.outcome == 'submitted'
        assert r.branch('POST or PUT?') == 'PUT'
        assertJsonEquals(expected('plan/submit/actual_plan-03_update_plan_payload.json'), r.amazonRequests[0].body, 'updateInboundPlan payload')
        assert r.sapWrites.isEmpty() : 'a PUT does not write F02 again'
        assertDataStoreEntry(r, '4500022894', '56461bd5-7402-4bd7-8d1c-77d2c9fd809a')
    }

    @Test
    @DisplayName('plan-05-submit-resource-exists: 409 ResourceExists is class F; FAILURE write, email and DLQ message equal the recorded ones')
    void plan05() {
        def monitorId = 'AGsEifIywH2C_DY7zywnwkpNLgrV'   // the recorded run's Monitor id, so the email and DLQ facts can be compared as recorded
        def error = new AdapterHttpError(sample('plan/submit/actual_plan-05_exception_message.txt').trim(), 409,
            sample('plan/submit/actual_plan-05_error_response_body.json'))
        def r = PlanFlows.submit(sample('plan/submit/actual_plan-05_incoming_idoc.xml'),
            [amazon: { String op, Message m -> throw error }, monitorId: monitorId])
        assertJsonEquals(expected('plan/submit/actual_plan-05_create_plan_payload.json'), r.amazonRequests[0].body, 'createAndConfirmInboundPlan payload')
        assert r.outcome == 'failed'
        assert r.message.getProperty('errorClass') == 'F' && r.message.getProperty('errorCode') == 'ResourceExists'
        assert r.branch('Retry?') == 'No'
        assert r.sapWrites.size() == 1
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('plan/submit/actual_plan-05_sap_write_failure.xml'))
        assertEmail(r, expected('plan/submit/actual_plan-05_email.txt'))
        assert r.branch('Park in DLQ?') == 'Yes'
        assertDlqFacts(r, expected('plan/submit/actual_plan-05_dlq_facts.txt'))
        assert r.dataStoreEntry == null
    }

    // ------------------------------------------------------------------------------------------------ synthesized error rows

    static final String URL = 'https://sandbox.sellingpartnerapi-na.amazon.com/inbound/2026-07-30/inbound-plans/confirm'
    /** Distinct recipients, so a row can tell a functional alert from a technical one (both are one address in the shipped config). */
    static final Map RECIPIENTS = [alertMailToFunctional: 'functional@test.invalid', alertMailToTechnical: 'technical@test.invalid']

    private static Closure fails(int status, String bodyFixture) {
        def body = sample(bodyFixture)
        return { String op, Message m -> throw AdapterHttpError.of(URL, status, body) }
    }

    /** F01 and F16 lines of a BAPI_PO_CHANGE header-text write. */
    static Map<String, String> headerTexts(String xml) {
        def doc = new groovy.xml.XmlSlurper().parseText(xml)
        doc.POTEXTHEADER.item.collectEntries { [(it.TEXT_ID.text()): it.TEXT_LINE.text()] }
    }

    @Test
    @DisplayName('plan-07-submit-retry-throttled: 429 (and 503) before the last attempt end with Error End; nothing written, sent or parked')
    void plan07() {
        ['samples/common/synth_error_429_request_rate_limited.json': 429, 'samples/common/synth_error_503_service_unavailable.json': 503].each { f, st ->
            def r = PlanFlows.submit(sample('plan/submit/actual_plan-01_incoming_idoc.xml'), [amazon: fails(st, f.replace('samples/', '')), parameters: RECIPIENTS])
            assert r.message.getProperty('errorClass') == 'R' && r.message.getProperty('retryError') == 'true' : "HTTP ${st}"
            assert r.outcome == 'retry' && r.branch('Retry?') == 'Yes'
            assert r.sapWrites.isEmpty() && r.email == null && r.dlq == null && r.dataStoreEntry == null
        }
    }

    @Test
    @DisplayName('plan-08-submit-retry-exhausted: 429 on the last attempt is reported as T; FAILURE write, technical email, DLQ')
    void plan08() {
        def r = PlanFlows.submit(sample('plan/submit/synth_plan-08_incoming_idoc_last_attempt.xml'),
            [amazon: fails(429, 'common/synth_error_429_request_rate_limited.json'), parameters: RECIPIENTS])
        assert r.message.getProperty('errorClass') == 'R' && r.message.getProperty('alertType') == 'T'
        assert r.outcome == 'failed' && r.branch('Retry?') == 'No'
        def t = headerTexts(r.sapWrites[0])
        assert t.F01 == 'FAILURE' && t.F16.startsWith('||Submit failed: HTTP operation failed') && t.F16.length() <= 132   // F16 is one 132-character line
        assert r.email.to == 'technical@test.invalid'
        assert r.dlq.headers.PlanErrorType == 'TECHNICAL' && r.dlq.headers.PlanHttpStatus == '429' &&
               r.dlq.headers.PlanErrorCode == 'RequestRateLimited' && r.dlq.headers.PlanRetries.toString() == '3'
    }

    @Test
    @DisplayName('plan-12-reprocess-without-id: REPROCESS with F02 blank is refused before Amazon (class F); FAILURE write, functional email, DLQ')
    void plan12() {
        def r = PlanFlows.submit(sample('plan/submit/synth_plan-12_incoming_idoc_reprocess_without_id.xml'), [parameters: RECIPIENTS])
        assert r.amazonRequests.isEmpty() : 'no Amazon call'
        assert r.message.getProperty('validationError') == 'true' && r.message.getProperty('errorClass') == 'F'
        assert r.outcome == 'failed'
        def t = headerTexts(r.sapWrites[0])
        assert t.F01 == 'FAILURE' && t.F16.contains('REPROCESS needs the plan id in F02')
        assert r.email.to == 'functional@test.invalid'
        assert r.dlq.headers.PlanErrorType == 'FUNCTIONAL'
    }

    @Test
    @DisplayName('plan-15-submit-unmapped-ship-to: a ship-to not in facilityMap is refused before Amazon (class F); FAILURE write, functional email, DLQ')
    void plan15() {
        def r = PlanFlows.submit(sample('plan/submit/synth_plan-15_incoming_idoc_unmapped_ship_to.xml'), [parameters: RECIPIENTS])
        assert r.amazonRequests.isEmpty()
        assert r.message.getProperty('errorClass') == 'F' && r.outcome == 'failed'
        def t = headerTexts(r.sapWrites[0])
        assert t.F01 == 'FAILURE' && t.F16.contains("ship-to customer '0000001199' has no entry in facilityMap")
        assert r.email.to == 'functional@test.invalid'
        assert r.dlq.headers.PlanErrorType == 'FUNCTIONAL'
    }

    @Test
    @DisplayName('plan-16-submit-auth-error: 403 AccessDenied is class T at once (no retry); FAILURE write, technical email, DLQ')
    void plan16() {
        def r = PlanFlows.submit(sample('plan/submit/actual_plan-01_incoming_idoc.xml'),
            [amazon: fails(403, 'common/synth_error_403_access_denied.json'), parameters: RECIPIENTS])
        assert r.message.getProperty('errorClass') == 'T' && r.outcome == 'failed'
        assert headerTexts(r.sapWrites[0]).F01 == 'FAILURE'
        assert r.email.to == 'technical@test.invalid'
        assert r.dlq.headers.PlanErrorType == 'TECHNICAL' && r.dlq.headers.PlanHttpStatus == '403'
    }

    @Test
    @DisplayName('plan-17-submit-resource-locked: 409 ResourceLocked before the last attempt is class R (the code decides, not the 409); retried')
    void plan17() {
        def r = PlanFlows.submit(sample('plan/submit/actual_plan-01_incoming_idoc.xml'),
            [amazon: fails(409, 'common/synth_error_409_resource_locked.json'), parameters: RECIPIENTS])
        assert r.message.getProperty('errorCode') == 'ResourceLocked' && r.message.getProperty('errorClass') == 'R'
        assert r.outcome == 'retry' && r.sapWrites.isEmpty() && r.dlq == null
    }

    // ------------------------------------------------------------------------------------------------ helpers

    static void assertDataStoreEntry(FlowResult r, String ebeln, String planId) {
        def e = new groovy.xml.XmlSlurper().parseText(r.dataStoreEntry)
        assert e.ebeln.text() == ebeln && e.inboundPlanId.text() == planId
        assert e.timestamp.text() ==~ /\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z/
        assert r.message.getHeader('SapDataStoreId') == ebeln
    }

    /** The recorded mail is the subject line (as Gmail showed it), a blank line, then the body. */
    static void assertEmail(FlowResult r, String recorded) {
        assert r.email : 'expected an email'
        def lines = recorded.trim().readLines()
        def subject = lines[0].trim()
        def body = lines.drop(1).join('\n').trim()
        def sent = r.email.subject.toString()
        if (subject.endsWith('...')) assert sent.startsWith(subject[0..-4]) : "subject: ${sent}"
        else assert sent == subject
        assert r.email.body.toString().trim() == body
    }

    /** The recorded ShipmentRejected / PlanRejected facts ("Name: value" lines) equal the DLQ message headers; the time is per run. */
    static void assertDlqFacts(FlowResult r, String recorded) {
        assert r.dlq : 'expected a DLQ message'
        recorded.trim().readLines().each { l ->
            def (k, v) = l.split(':', 2)*.trim()
            if (k.endsWith('FailedAt')) assert r.dlq.headers[k].toString() ==~ /\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z/
            else assert r.dlq.headers[k]?.toString() == v : "DLQ header ${k}: ${r.dlq.headers[k]}, recorded ${v}"
        }
    }
}
