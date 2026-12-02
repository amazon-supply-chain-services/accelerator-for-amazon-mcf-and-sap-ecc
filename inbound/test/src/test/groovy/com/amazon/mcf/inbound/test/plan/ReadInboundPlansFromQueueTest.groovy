package com.amazon.mcf.inbound.test.plan

import com.amazon.mcf.inbound.test.AdapterHttpError
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Flow 8 ReadInboundPlansFromQueue: one queue message in; the body it hands to SubmitInboundPlan out, with the Monitor reference and
 * finalAttempt. The recorded queue messages were logged by Flow 8 after Set Final Attempt (PlanQueueIncoming), so they are Flow 8's
 * output; the input is the same message with the comment cut back to what Flows 3 and 6 write (PlanMeta.asSentToQueue, synth).
 * Flow 8 never writes to SAP and never parks in the DLQ (the DLQ is SubmitInboundPlan's).
 */
class ReadInboundPlansFromQueueTest {

    static final Map RECIPIENTS = [alertMailToTechnical: 'technical@test.invalid']

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    @ParameterizedTest(name = 'plan-0{0}: Flow 8 output equals the recorded Flow 4 input')
    @ValueSource(ints = [1, 2, 3])
    void recorded(int n) {
        def logged = sample("plan/queue/actual_plan-0${n}_queue_message.xml")
        def r = PlanFlows.queue(PlanMeta.asSentToQueue(logged), 0)
        assert r.outcome == 'forwarded'
        assert r.queueMessage == sample("plan/submit/actual_plan-0${n}_incoming_idoc.xml")
        assert r.message.getHeader('SAP_ApplicationID') == PlanMeta.read(logged).ebeln
        assert r.message.getProperty('finalAttempt') == 'false'
    }

    @Test
    @DisplayName('plan-22 (recorded Flow 3 output): Flow 8 keeps the token, adds finalAttempt and retries, and Submit reads it as a POST for STO 4500022898')
    void plan22RealCreateOutput() {
        def fromCreate = sample('plan/create/actual_plan-22_queue_message.xml')
        def token = PlanMeta.read(fromCreate).idempotencyToken
        def q = PlanFlows.queue(fromCreate, 0)
        assert PlanMeta.read(q.queueMessage) == [idempotencyToken: token, finalAttempt: 'false', retries: '0', ebeln: '4500022898']
        assert q.message.getHeader('SAP_ApplicationID') == '4500022898'
        assert PlanMeta.strip(q.queueMessage) == PlanMeta.strip(fromCreate) : 'the IDoc passes through unchanged'
        def s = PlanFlows.submit(q.queueMessage)
        assert s.outcome == 'submitted' && s.amazonRequests*.operation == ['POST']
        assert s.message.getHeader('x-amzn-idempotency-token') == token
        assert s.message.getProperty('facilityId') == 'BNA6' && s.message.getProperty('ebeln') == '4500022898'
    }

    @Test
    @DisplayName('plan-08-submit-last-attempt (Queue step): SAPJMSRetries = planJmsRetryCount (3) sets finalAttempt = true; the token is kept')
    void lastAttempt() {
        def input = PlanMeta.asSentToQueue(sample('plan/queue/actual_plan-01_queue_message.xml'))
        def two = PlanFlows.queue(input, 2)
        assert PlanMeta.read(two.queueMessage).finalAttempt == 'false'
        def three = PlanFlows.queue(input, 3)
        def meta = PlanMeta.read(three.queueMessage)
        assert three.message.getProperty('finalAttempt') == 'true' && meta.finalAttempt == 'true' && meta.retries == '3'
        assert meta.idempotencyToken == PlanMeta.read(input).idempotencyToken : 'Amazon sees the same token on every attempt'
    }

    @Test
    @DisplayName('A queue message without the comment: a new token, no STO number, no Monitor reference; the IDoc is unchanged')
    void noComment() {
        def bare = PlanMeta.strip(sample('plan/queue/actual_plan-02_queue_message.xml'))
        def r = PlanFlows.queue(bare, 0)
        def meta = PlanMeta.read(r.queueMessage)
        assert PlanMeta.isUuid(meta.idempotencyToken) && meta.ebeln == ''
        assert r.message.getHeader('SAP_ApplicationID') == null
        assert PlanMeta.strip(r.queueMessage) == bare
    }

    @Test
    @DisplayName('plan-21-submit-unfinished (synth): SubmitInboundPlan raised (its FAILURE write failed); retry before the last attempt, technical email on it; no SAP write, no DLQ')
    void finalFailure() {
        def input = PlanMeta.asSentToQueue(sample('plan/queue/actual_plan-01_queue_message.xml'))
        def error = new Exception('BAPI RETURN error: E 06/016 Purchase order 4500022887 is being processed by another user')

        def early = PlanFlows.queueFinalFailure(input, error, 1, [parameters: RECIPIENTS])
        assert early.outcome == 'retry' && early.branch('Final attempt?') == 'No' && early.email == null

        def last = PlanFlows.queueFinalFailure(input, error, 3, [parameters: RECIPIENTS])
        assert last.outcome == 'notified' && last.message.getProperty('alertType') == 'T'
        assert last.message.getProperty('wbReason').toString().startsWith('Not written to SAP: BAPI RETURN error')
        assert last.email.to == 'technical@test.invalid'
        assert last.email.body.toString().contains('4500022887')
        assert last.sapWrites.isEmpty() && last.dlq == null
    }

    @Test
    @DisplayName('Final failure with alertsEnabled = false: no email')
    void alertsOff() {
        def input = PlanMeta.asSentToQueue(sample('plan/queue/actual_plan-01_queue_message.xml'))
        def r = PlanFlows.queueFinalFailure(input, AdapterHttpError.of('https://x.invalid', 500, ''), 3,
            [parameters: RECIPIENTS + [alertsEnabled: 'false']])
        assert r.outcome == 'notified' && r.email == null
    }
}
