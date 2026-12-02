package com.amazon.mcf.inbound.test.isn

import com.amazon.mcf.inbound.test.IflowModel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * ISN R2 "Read Inbound Shipment Notifications from Message Queue" (IsnFlows.queue) and R4 "TEST - ISN HTTP Test Harness".
 *
 * R2 has no script of its own: it sets the log title, calls R3 over ProcessDirect and, when R3 raises an error, decides between a retry
 * (Error End, the JMS sender redelivers) and the DLQ from the header SAPJMSRetries. These tests run the router and Content Modifiers of
 * the .iflw. What the tenant's JMS adapter does (the value of SAPJMSRetries on each delivery, the redelivery timing) is not covered:
 * the tests set the header themselves.
 */
class ReadIsnFromQueueTest {

    static final String NOTIFICATION = 'isn/receive/actual_isn-01_incoming_notification.json'                 // happy path, delivery 0080018967
    static final String REJECTED = 'isn/receive/actual_isn-02_incoming_notification_rejected.json'            // delivery 0080018971, SAP rejects the goods receipt
    static final String DUPLICATE = 'isn/receive/actual_isn-03_incoming_notification_duplicate.json'          // notification ...014, already posted
    static final String ENTRY = 'isn/process/actual_isn-03_dedup_entry.json'

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static Closure down = { String bapi, String req -> throw new IOException('made-up: RFC destination ECC_RFC_ED3 not reachable') }

    /** R2 with the real R3 behind it; the SAP call fails with a technical error. */
    static def failing(int retries, Map parameters = [:]) {
        def body = sample(NOTIFICATION)
        IsnFlows.queue(body, [retries: retries, parameters: parameters, r3: { m ->
            def res = IsnFlows.process(m.getBody(String), [rfc: down])
            if (res.outcome == 'error') throw res.error
        }])
    }

    @Test
    @DisplayName('R2 sets the log title ISNIncoming and enableLogging true, then calls R3: the recorded notification is posted and the message is consumed')
    void delivered() {
        def r = IsnFlows.queue(sample(NOTIFICATION))
        assert r.outcome == 'delivered' && r.r3.outcome == 'posted'
        assert r.message.getProperty('title') == 'ISNIncoming' && r.message.getProperty('enableLogging') == 'true'
        assert r.dlq == null && r.message.getProperty('SAP_MessageProcessingLogCustomStatus') == null
    }

    @Test
    @DisplayName('a rejection R3 parks itself (recorded E M7/022) is not an error to R2: delivered, no R2 retry, nothing in the R2 DLQ call; R3 holds the DLQ message')
    void rejectionIsNotRetried() {
        def r = IsnFlows.queue(sample(REJECTED), [r3: { m ->
            def res = IsnFlows.process(m.getBody(String), [rfc: rejectedRfc, mail: { }])
            assert res.outcome == 'parked' && res.dlq != null
        }])
        assert r.outcome == 'delivered' && r.dlq == null
    }

    static Closure rejectedRfc = { String b, String req ->
        b == 'BAPI_DELIVERY_GETLIST' ? sample(IsnFlows.REJECTED_DELIVERY_RESPONSE) : sample(IsnFlows.REJECTED_GR_RESPONSE)
    }

    static Closure r3Duplicate = { m ->
        def entry = expected(ENTRY)
        def res = IsnFlows.process(m.getBody(String), [dedup: { String k -> entry }, hitHeader: null])
        assert res.outcome == 'duplicate'
        throw res.error                                                       // R3 rejects the duplicate with an exception
    }

    @Test
    @DisplayName('R3\'s rejection of a duplicate is neither retried nor parked by R2, at any SAPJMSRetries: first route "Duplicate", status "Duplicate Rejected", the message is consumed')
    void duplicateIsRejectedNotRetried() {
        (0..5).each { n ->
            def r = IsnFlows.queue(sample(DUPLICATE), [retries: n, r3: r3Duplicate])
            assert r.outcome == 'duplicate-rejected' && r.branches == ['Max # of retries reached? -> Duplicate'] : "SAPJMSRetries ${n}"
            assert r.message.getProperty('SAP_MessageProcessingLogCustomStatus') == 'Duplicate Rejected'
            assert r.dlq == null && r.error.message.startsWith('Duplicate notification rejected')
        }
    }

    @Test
    @DisplayName('the Duplicate route is the first outgoing flow of the router and comes first in the file; its condition is ${property.ISN_Duplicate} = \'true\' (the form the designer accepts), the other condition is as before')
    void duplicateRouteIsFirst() {
        def m = new IflowModel('isn', 'queue')
        def conds = m.conditions().findAll { it.router == 'Max # of retries reached?' }
        assert conds*.flow == ['Duplicate', 'Yes']
        assert conds[0].condition == '$' + '{property.ISN_Duplicate} = \'true\''
        assert conds[1].condition == '$' + '{header.SAPJMSRetries} > \'{{ISN JMS Retry Count}}\''
        assert !m.text.contains('contains')                                    // the designer rejects ${exception.message} contains '...' (Invalid format of condition expression value)
        def gw = m.doc.'**'.find { it.name() == 'bpmn2:exclusiveGateway' && it.@name.text() == 'Max # of retries reached?' }
        assert gw.'bpmn2:outgoing'*.text() == ['SequenceFlow_Dup', 'SequenceFlow_23', 'SequenceFlow_32']
    }

    @Test
    @DisplayName('Classify Error (classifyError.groovy) sets ISN_Duplicate true for the duplicate rejection, also when it is wrapped as the cause of another exception, and false for any other error or none')
    void classifyError() {
        def run = { Object caught ->
            def m = message('x'); if (caught != null) m.setProperty('CamelExceptionCaught', caught)
            com.amazon.mcf.inbound.test.TestSupport.run('isn', 'queue', 'classifyError.groovy', 'classifyError', m)
            m.getProperty('ISN_Duplicate')
        }
        assert run(new IllegalStateException('Duplicate notification rejected: dedup key K')) == 'true'
        assert run(new RuntimeException('ProcessDirect call failed', new IllegalStateException('Duplicate notification rejected: dedup key K'))) == 'true'
        assert run(new RuntimeException('wrapped: Duplicate notification rejected: dedup key K')) == 'true'
        def recorded = expected('isn/process/actual_isn-03_r2_exception_message.txt').trim()      // text R2 logged on the tenant (R3 message arrives unchanged)
        assert run(new Exception(recorded)) == 'true'
        assert run(new RuntimeException('script failed', new Exception(recorded))) == 'true'
        assert run(new IOException('made-up: RFC destination ECC_RFC_ED3 not reachable')) == 'false'
        assert run(new RuntimeException('outer', new IOException('inner'))) == 'false'
        assert run(null) == 'false' && run('not an exception') == 'false'
    }

    @Test
    @DisplayName('a technical error in R3 (SAP not reachable) on deliveries 0 to 3 (SAPJMSRetries <= 3): status "Automatic Retry", Error End, nothing sent to the DLQ')
    void retries() {
        (0..3).each { n ->
            def r = failing(n)
            assert r.outcome == 'retry' : "SAPJMSRetries ${n}"
            assert r.branches == ['Max # of retries reached? -> No (Default)']
            assert r.message.getProperty('SAP_MessageProcessingLogCustomStatus') == 'Automatic Retry'
            assert r.dlq == null && r.error.message.contains('not reachable')
        }
    }

    @Test
    @DisplayName('SAPJMSRetries 4 (above the retry count 3): status "Max Retries Exceeded", the notification goes to the DLQ ISN_JMS_DLQ')
    void maxRetries() {
        def r = failing(4)
        assert r.outcome == 'dlq' && r.branches == ['Max # of retries reached? -> Yes']
        assert r.message.getProperty('SAP_MessageProcessingLogCustomStatus') == 'Max Retries Exceeded'
        assert r.dlq.body == sample(NOTIFICATION) && r.dlq.headers.SAPJMSRetries == '4'
    }

    @Test
    @DisplayName('the retry count parameter drives the router: with ISN JMS Retry Count 1, SAPJMSRetries 2 goes to the DLQ and 1 is retried')
    void retryCountParameter() {
        assert failing(1, ['ISN JMS Retry Count': '1']).outcome == 'retry'
        assert failing(2, ['ISN JMS Retry Count': '1']).outcome == 'dlq'
    }

    @Test
    @DisplayName('with retry count 3, a message that keeps failing is delivered 5 times (SAPJMSRetries 0 to 4) before it reaches the DLQ; assumes the adapter starts SAPJMSRetries at 0')
    void deliveriesBeforeDlq() {
        def attempts = (0..10).find { failing(it).outcome == 'dlq' } + 1
        assert attempts == 5
    }

    @Test
    @DisplayName('R2 parameters of parameters.prop reach the adapters: main queue ISN_JMS01, DLQ ISN_JMS_DLQ, retry interval 2, exponential backoff, max interval 60, sender DLQ on, one process, ProcessDirect address of R3')
    void adapterSettings() {
        def r2 = new IflowModel('isn', 'queue'), r3 = new IflowModel('isn', 'process')
        assert r2.values('QueueName_inbound') == ['ISN_JMS01'] as Set && r2.values('QueueName_outbound') == ['ISN_JMS_DLQ'] as Set
        assert r2.values('RetryInterval') == ['2'] as Set && r2.values('ExponentialBackoff') == ['1'] as Set && r2.values('MaxRetryInterval') == ['60'] as Set
        assert r2.values('useDeadLetterQueue') == ['1'] as Set && r2.values('NumberConcurrentProcesses') == ['1'] as Set
        assert r2.values('address') == r3.values('address') && r2.values('address') == ['/MCF/Inbound/ShipmentNotification'] as Set
    }

    // ------------------------------------------------------------------------------------------------ R1

    @Test
    @DisplayName('R1: the SQS sender reads queue Test-Merchant0-ISN of AWS account 123456789012 (region us-east-2) with the aliases sqsalias_isenguard and sqssecret_isenguard, and sends to the JMS queue R2 reads; queue and account are parameters')
    void r1SqsSettings() {
        def r1 = new IflowModel('isn', 'receive'), r2 = new IflowModel('isn', 'queue')
        assert r1.values('queueName') == ['Test-Merchant0-ISN'] as Set
        assert r1.values('accountNumber') == ['123456789012'] as Set && r1.values('regionName') == ['us-east-2'] as Set
        assert r1.values('accessKey') == ['sqsalias_isenguard'] as Set && r1.values('secretKey') == ['sqssecret_isenguard'] as Set
        assert r1.placeholders().containsAll(['ISN Queue Name', 'ISN SQS Account Number'])
        assert r1.values('QueueName_outbound') == r2.values('QueueName_inbound') && r1.values('QueueName_outbound') == ['ISN_JMS01'] as Set
    }

    // ------------------------------------------------------------------------------------------------ Monitor reference in R1 and R2

    @Test
    @DisplayName('R1 and R2 set SAP_ApplicationID to the delivery number (0080018967) from externalReferenceId and leave the body unchanged; R1 passes the notification on to the JMS queue as received')
    void applicationIdInR1AndR2() {
        def r1 = IsnFlows.receive(sample(NOTIFICATION))
        assert r1.message.getHeader('SAP_ApplicationID') == '0080018967' && r1.queueMessage == sample(NOTIFICATION)
        def r2 = IsnFlows.queue(sample(NOTIFICATION))
        assert r2.message.getHeader('SAP_ApplicationID') == '0080018967' && r2.outcome == 'delivered'
    }

    @Test
    @DisplayName('R2 runs that end in a retry, the DLQ or a rejected duplicate carry SAP_ApplicationID too (the step runs before anything that can fail)')
    void applicationIdOnFailedR2Runs() {
        assert IsnFlows.queue(sample(DUPLICATE), [retries: 1, r3: r3Duplicate]).message.getHeader('SAP_ApplicationID') == '0080018971'
        def retry = failing(1), dlq = failing(4)
        assert retry.outcome == 'retry' && dlq.outcome == 'dlq'
        assert [retry, dlq].every { it.message.getHeader('SAP_ApplicationID') == '0080018967' }
    }

    @Test
    @DisplayName('setMonitorReference: padded to 10 digits, trimmed, a non-numeric reference kept; no header and no error for a blank reference, a body that is not JSON, an empty body or a JSON array')
    void setMonitorReferenceFormats() {
        def id = { String body ->
            def m = message(body)
            com.amazon.mcf.inbound.test.TestSupport.run('isn', 'queue', 'setMonitorReference.groovy', 'setMonitorReference', m)
            assert m.getBody(String) == body                                                         // the body is never changed
            m.getHeader('SAP_ApplicationID')
        }
        def with = { String ref -> '{"Payload":{"inboundShipmentReceiptNotification":{"externalReferenceId":"' + ref + '"}}}' }
        assert id(with('80018971')) == '0080018971' && id(with(' 0080018971 ')) == '0080018971' && id(with('ABC-1')) == 'ABC-1'
        assert id(with('')) == null && id('not json') == null && id('') == null && id('[{"Payload":{}}]') == null && id('{"NotificationType":"X"}') == null
    }

    @Test
    @DisplayName('the Set Monitor Reference step sits right after Set Initial Parameters and before the Log step in R1 and R2; the script is the same file in both')
    void monitorReferenceStructure() {
        ['receive', 'queue'].each { key ->
            def m = new IflowModel('isn', key)
            def flows = m.doc.'**'.findAll { it.name() == 'bpmn2:sequenceFlow' }.collect { [it.@sourceRef.text(), it.@targetRef.text()] }
            def cm = m.doc.'**'.find { it.name() == 'bpmn2:callActivity' && it.@name.text() == 'Set Initial Parameters' }.@id.text()
            def log = m.doc.'**'.find { it.name() == 'bpmn2:callActivity' && it.@name.text() in ['Log Notification', 'Log Incoming Message'] }.@id.text()
            assert [cm, 'SC_AppId'] in flows && ['SC_AppId', log] in flows && !([cm, log] in flows) : key
            assert m.scriptSteps().find { it.step == 'Set Monitor Reference' }.with { it.script == 'setMonitorReference.groovy' && it.function == 'setMonitorReference' && !it.bundle }
        }
        assert new IflowModel('isn', 'receive').scriptFile('setMonitorReference.groovy').text == new IflowModel('isn', 'queue').scriptFile('setMonitorReference.groovy').text
    }

    // ------------------------------------------------------------------------------------------------ R4

    @Test
    @DisplayName('R4: the HTTPS sender at /isn-test (role ESBMessaging.send, no XSRF check) relays the body to the ProcessDirect address of R3 with no step in between')
    void r4Relay() {
        def r4 = new IflowModel('isn', 'test'), r3 = new IflowModel('isn', 'process')
        assert r4.values('urlPath') == ['/isn-test'] as Set && r4.values('userRole') == ['ESBMessaging.send'] as Set && r4.values('xsrfProtection') == ['0'] as Set
        assert r4.values('address') == r3.values('address')
        assert r4.scriptSteps().isEmpty()
    }

    @Test
    @DisplayName('R4 relays directly to R3: a duplicate comes back to the caller as an error naming the key and the material document (no retry, no DLQ)')
    void r4Duplicate() {
        def entry = expected(ENTRY)
        def r = IsnFlows.process(sample(DUPLICATE), [dedup: { String k -> entry }, hitHeader: null])
        assert r.outcome == 'duplicate' && r.dlq == null && r.sapWrites.isEmpty()
        assert r.error.message.contains('material document 5000001840/2026')
    }

    @Test
    @DisplayName('R4 relays directly to R3: a technical error comes back to the caller (no retry and no R2 DLQ), a rejection is parked in the R3 DLQ')
    void r4Outcomes() {
        assert IsnFlows.process(sample(NOTIFICATION), [rfc: down]).outcome == 'error'
        def r = IsnFlows.process(sample(REJECTED), [rfc: rejectedRfc, mail: { }])
        assert r.outcome == 'parked' && r.dlq != null
    }
}
