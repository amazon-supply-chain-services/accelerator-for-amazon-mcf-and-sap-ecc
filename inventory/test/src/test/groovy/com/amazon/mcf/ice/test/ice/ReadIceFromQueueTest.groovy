package com.amazon.mcf.ice.test.ice

import com.amazon.mcf.ice.test.IflowModel
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.ice.test.TestSupport.*

/**
 * ICE R2 "Read Inventory Change Events from Message Queue" (IceFlows.queue), R1 "Receive Inventory Change Events via SQS" (IceFlows.receive) and R4 "TEST - ICE HTTP Test Harness".
 *
 * R2 has one script of its own for the error path (classifyError.groovy) and one for the Monitor reference (setMonitorReference.groovy, the same file as in R1).
 * It calls R3 over ProcessDirect and, when R3 raises an error, decides between a rejected duplicate (route Duplicate), a retry (Error End, the JMS sender redelivers)
 * and the DLQ from the header SAPJMSRetries. These tests run the router and the Content Modifiers of the .iflw. What the tenant's JMS adapter does (the value of
 * SAPJMSRetries on each delivery, the redelivery timing) is not covered: the tests set the header themselves.
 */
class ReadIceFromQueueTest {

    static final String E01 = 'ice/process/actual_ice-01_incoming_event.json'
    static final String E02 = 'ice/process/actual_ice-02_incoming_event.json'
    static final String E03 = 'ice/queue/actual_ice-03_r2_incoming_event.json'
    static final String E04 = 'ice/process/actual_ice-04_incoming_event.json'
    static final String ENTRY = IceFlows.ENTRY
    static final Closure DOWN = { String request -> throw new IOException('made-up: RFC destination ECC_RFC_ED3 not reachable') }

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    /** R2 with the real R3 behind it; the SAP call fails with a technical error. */
    static def failing(int retries, Map parameters = [:], String event = E01) {
        IceFlows.queue(sample(event), [retries: retries, parameters: parameters, r3opts: [rfc: DOWN]])
    }

    /** R2 with the real R3 behind it, the Data Store holding the entry of the first run: R3 rejects the event as a duplicate. */
    static def duplicate(int retries) {
        IceFlows.queue(sample(E02), [retries: retries, r3opts: [dedup: { String k -> sample(ENTRY).trim() }]])
    }

    // ================================================================================================ R2: delivered, ignored, parked

    @Test
    @DisplayName('R2 sets the log title ICEIncoming and enableLogging true, sets the Monitor reference, then calls R3: the recorded ice-01 event is posted and the message is consumed')
    void delivered() {
        def r = IceFlows.queue(sample(E01))
        assert r.outcome == 'delivered' && r.r3.outcome == 'posted'
        assert r.message.getProperty('title') == 'ICEIncoming' && r.message.getProperty('enableLogging') == 'true'
        assert r.dlq == null && r.message.getProperty('SAP_MessageProcessingLogCustomStatus') == null
    }

    @Test
    @DisplayName('ice-03: an event with no Value Mapping entry is not an error to R2: delivered, no retry, no DLQ message, no custom status, nothing for anyone to look at except the ICEMappingResult')
    void noMappingIsDeliveredQuietly() {
        def r = IceFlows.queue(sample(E03))
        assert r.outcome == 'delivered' && r.r3.outcome == 'nothing-to-post' && r.error == null && r.dlq == null
        assert r.message.getProperty('SAP_MessageProcessingLogCustomStatus') == null && r.branches.isEmpty()
        assert r.r3.log.attachment('ICEMappingResult').contains('NOT FOUND')
    }

    @Test
    @DisplayName('ice-04: a rejection R3 parks itself (recorded E M3/351) is not an error to R2: delivered, no R2 retry, nothing in the R2 DLQ call; R3 holds the DLQ message')
    void rejectionIsNotRetried() {
        def r = IceFlows.queue(sample(E04), [r3opts: [rfc: { String q -> sample('ice/process/actual_ice-04_goods_movement_response_rejected.xml') }]])
        assert r.outcome == 'delivered' && r.dlq == null && r.r3.outcome == 'parked' && r.r3.dlq != null
        assert r.r3.dlq.body == sample(E04)
    }

    // ================================================================================================ R2: the duplicate route

    @Test
    @DisplayName('ice-02: R3\'s rejection of a duplicate is neither retried nor parked by R2, at any SAPJMSRetries: first route "Duplicate", status "Duplicate Rejected", the message is consumed')
    void duplicateIsRejectedNotRetried() {
        (0..5).each { n ->
            def r = duplicate(n)
            assert r.outcome == 'duplicate-rejected' && r.branches == ['Max # of retries reached? -> Duplicate'] : "SAPJMSRetries ${n}"
            assert r.message.getProperty('SAP_MessageProcessingLogCustomStatus') == 'Duplicate Rejected'
            assert r.dlq == null && r.error.message.startsWith('Duplicate event rejected') && r.r3.outcome == 'duplicate'
        }
    }

    @Test
    @DisplayName('the Duplicate route is the first outgoing flow of the router and comes first in the file; its condition is ${property.ICE_Duplicate} = \'true\' (the form the designer accepts), the other is as before')
    void duplicateRouteIsFirst() {
        def m = new IflowModel('ice', 'queue')
        def conds = m.conditions().findAll { it.router == 'Max # of retries reached?' }
        assert conds*.flow == ['Duplicate', 'Yes']
        assert conds[0].condition == '$' + '{property.ICE_Duplicate} = \'true\''
        assert conds[1].condition == '$' + '{header.SAPJMSRetries} > \'{{ICE JMS Retry Count}}\''
        assert !m.text.contains('contains')                                    // the designer rejects ${exception.message} contains '...' (Invalid format of condition expression value)
        def gw = m.doc.'**'.find { it.name() == 'bpmn2:exclusiveGateway' && it.@name.text() == 'Max # of retries reached?' }
        assert gw.'bpmn2:outgoing'*.text() == ['SequenceFlow_Dup', 'SequenceFlow_23', 'SequenceFlow_32']
    }

    @Test
    @DisplayName('Classify Error (classifyError.groovy) sets ICE_Duplicate true for the duplicate rejection (the text R2 recorded on the tenant, also wrapped as a cause) and false for any other error or none, including the ISN duplicate text')
    void classifyError() {
        def run = { Object caught ->
            def m = message('x'); if (caught != null) m.setProperty('CamelExceptionCaught', caught)
            com.amazon.mcf.ice.test.TestSupport.run('ice', 'queue', 'classifyError.groovy', 'classifyError', m)
            m.getProperty('ICE_Duplicate')
        }
        def recorded = expected('ice/queue/actual_ice-02_r2_exception_message.txt').trim()       // the text R2 logged on the tenant
        assert run(new Exception(recorded)) == 'true'
        assert run(new RuntimeException('script failed', new Exception(recorded))) == 'true'
        assert run(new IllegalStateException('Duplicate event rejected: dedup key K')) == 'true'
        assert run(new RuntimeException('ProcessDirect call failed', new IllegalStateException('Duplicate event rejected: dedup key K'))) == 'true'
        assert run(new IOException('made-up: RFC destination ECC_RFC_ED3 not reachable')) == 'false'
        assert run(new RuntimeException('outer', new IOException('inner'))) == 'false'
        assert run(new RuntimeException('Duplicate notification rejected: dedup key K')) == 'false'     // the ISN text is not an ICE duplicate
        assert run(null) == 'false' && run('not an exception') == 'false'
    }

    // ================================================================================================ R2: retries and the DLQ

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
    @DisplayName('SAPJMSRetries 4 (above the retry count 3): status "Max Retries Exceeded", the event goes to the DLQ ICE_JMS_DLQ as R2 read it')
    void maxRetries() {
        def r = failing(4)
        assert r.outcome == 'dlq' && r.branches == ['Max # of retries reached? -> Yes']
        assert r.message.getProperty('SAP_MessageProcessingLogCustomStatus') == 'Max Retries Exceeded'
        assert r.dlq.body == sample(E01) && r.dlq.headers.SAPJMSRetries == '4'
    }

    @Test
    @DisplayName('the retry count parameter drives the router: with ICE JMS Retry Count 1, SAPJMSRetries 2 goes to the DLQ and 1 is retried')
    void retryCountParameter() {
        assert failing(1, ['ICE JMS Retry Count': '1']).outcome == 'retry'
        assert failing(2, ['ICE JMS Retry Count': '1']).outcome == 'dlq'
    }

    @Test
    @DisplayName('with retry count 3, a message that keeps failing is delivered 5 times (SAPJMSRetries 0 to 4) before it reaches the DLQ; assumes the adapter starts SAPJMSRetries at 0 (not verified on the tenant)')
    void deliveriesBeforeDlq() {
        def attempts = (0..10).find { failing(it).outcome == 'dlq' } + 1
        assert attempts == 5
    }

    @Test
    @DisplayName('a body that is not JSON is a technical error of R3: retried 5 times, then parked in the R2 DLQ (it is not a functional rejection)')
    void notJsonIsRetriedThenParked() {
        assert (0..3).every { IceFlows.queue('not json', [retries: it]).outcome == 'retry' }
        def r = IceFlows.queue('not json', [retries: 4])
        assert r.outcome == 'dlq' && r.dlq.body == 'not json'
    }

    @Test
    @DisplayName('R2 parameters reach the adapters: main queue ICE_JMS01, DLQ ICE_JMS_DLQ, retry interval 2, exponential backoff, max interval 60, sender DLQ on, one process, ProcessDirect address of R3')
    void adapterSettings() {
        def r2 = new IflowModel('ice', 'queue'), r3 = new IflowModel('ice', 'process')
        assert r2.values('QueueName_inbound') == ['ICE_JMS01'] as Set && r2.values('QueueName_outbound') == ['ICE_JMS_DLQ'] as Set
        assert r2.values('RetryInterval') == ['2'] as Set && r2.values('ExponentialBackoff') == ['1'] as Set && r2.values('MaxRetryInterval') == ['60'] as Set
        assert r2.values('useDeadLetterQueue') == ['1'] as Set && r2.values('NumberConcurrentProcesses') == ['1'] as Set
        assert r2.values('address') == r3.values('address') && r2.values('address') == ['/MCF/Inventory/ChangeEvent'] as Set
    }

    // ================================================================================================ R1

    @Test
    @DisplayName('R1: the SQS sender reads queue Test-Merchant0-ICE2 of AWS account 123456789012 (region us-east-2) with the aliases sqsalias_isenguard and sqssecret_isenguard, and sends to the JMS queue R2 reads; queue and account are parameters')
    void r1SqsSettings() {
        def r1 = new IflowModel('ice', 'receive'), r2 = new IflowModel('ice', 'queue')
        assert r1.values('queueName') == ['Test-Merchant0-ICE2'] as Set
        assert r1.values('accountNumber') == ['123456789012'] as Set && r1.values('regionName') == ['us-east-2'] as Set
        assert r1.values('accessKey') == ['sqsalias_isenguard'] as Set && r1.values('secretKey') == ['sqssecret_isenguard'] as Set
        assert r1.placeholders().containsAll(['ICE Queue Name', 'ICE SQS Account Number'])
        assert !r1.text.contains('210987654321')                                  // the account is no longer a literal in the channel
        assert r1.values('QueueName_outbound') == r2.values('QueueName_inbound') && r1.values('QueueName_outbound') == ['ICE_JMS01'] as Set
    }

    @Test
    @DisplayName('R1 passes the event on to the JMS queue as received, with the Monitor reference set')
    void r1PassesTheEventOn() {
        def r = IceFlows.receive(sample(E01))
        assert r.outcome == 'queued' && r.queueMessage == sample(E01) && r.message.getHeader('SAP_ApplicationID') == 'TG60'
        assert r.message.getProperty('title') == 'ICEReceived'
    }

    // ================================================================================================ Monitor reference in R1 and R2

    @Test
    @DisplayName('R1 and R2 set SAP_ApplicationID to the first SKU of the first item (TG60 for ice-01, TG602 for ice-04) and leave the body unchanged')
    void applicationIdInR1AndR2() {
        [[E01, 'TG60'], [E04, 'TG602'], [E02, 'TG60'], [E03, 'TG60']].each { event, sku ->
            assert IceFlows.receive(sample(event)).message.getHeader('SAP_ApplicationID') == sku : event
            assert IceFlows.queue(sample(event), [r3: { m -> }]).message.getHeader('SAP_ApplicationID') == sku : event
        }
    }

    @Test
    @DisplayName('R2 runs that end in a retry, the DLQ or a rejected duplicate carry SAP_ApplicationID too (the step runs before anything that can fail)')
    void applicationIdOnFailedR2Runs() {
        assert duplicate(1).message.getHeader('SAP_ApplicationID') == 'TG60'
        def retry = failing(1), dlq = failing(4), other = failing(1, [:], E04)
        assert retry.outcome == 'retry' && dlq.outcome == 'dlq'
        assert [retry, dlq].every { it.message.getHeader('SAP_ApplicationID') == 'TG60' } && other.message.getHeader('SAP_ApplicationID') == 'TG602'
    }

    @Test
    @DisplayName('setMonitorReference: the first SKU of the first item of the Amazon event, the Payload envelope and the bare transaction; trimmed; camelCase; no header and no error for no SKU, a body that is not JSON, an empty body or a JSON array; the body is never changed')
    void setMonitorReferenceFormats() {
        def id = { String body ->
            def m = message(body)
            com.amazon.mcf.ice.test.TestSupport.run('ice', 'queue', 'setMonitorReference.groovy', 'setMonitorReference', m)
            assert m.getBody(String) == body
            m.getHeader('SAP_ApplicationID')
        }
        def e = new JsonSlurper().parseText(sample(E01)), t = e.data.InventoryLevelChangeTransaction
        assert id(sample(E01)) == 'TG60' && id(JsonOutput.toJson(t)) == 'TG60' && id(JsonOutput.toJson([Payload: t])) == 'TG60'
        assert id(sample('ice/process/synth_ice-05_incoming_event_two_items.json')) == 'TG60'                  // the first item
        t.Items[0].Product.Skus = [' FIRST ', 'SECOND']
        assert id(JsonOutput.toJson(t)) == 'FIRST'
        assert id(JsonOutput.toJson([changeId: 'c', items: [[product: [skus: ['cam-1']]]]])) == 'cam-1'
        assert id(sample('ice/process/synth_ice-07_incoming_event_no_sku.json')) == null
        assert id('not json') == null && id('') == null && id('[{"Payload":{}}]') == null && id('{"ChangeId":"c","Items":[{"EventId":"e"}]}') == null && id('{"Items":[]}') == null
    }

    @Test
    @DisplayName('the Set Monitor Reference step sits right after Set Initial Parameters and before the Log step in R1 and R2, and is a script of the flow itself; the script is the same file in both')
    void monitorReferenceStructure() {
        ['receive', 'queue'].each { key ->
            def m = new IflowModel('ice', key)
            def flows = m.doc.'**'.findAll { it.name() == 'bpmn2:sequenceFlow' }.collect { [it.@sourceRef.text(), it.@targetRef.text()] }
            def cm = m.doc.'**'.find { it.name() == 'bpmn2:callActivity' && it.@name.text() == 'Set Initial Parameters' }.@id.text()
            def log = m.doc.'**'.find { it.name() == 'bpmn2:callActivity' && it.@name.text() in ['Log Event', 'Log Incoming Message'] }.@id.text()
            assert [cm, 'SC_AppId'] in flows && ['SC_AppId', log] in flows && !([cm, log] in flows) : key
            assert m.scriptSteps().find { it.step == 'Set Monitor Reference' }.with { it.script == 'setMonitorReference.groovy' && it.function == 'setMonitorReference' && !it.bundle }
        }
        assert new IflowModel('ice', 'receive').scriptFile('setMonitorReference.groovy').text == new IflowModel('ice', 'queue').scriptFile('setMonitorReference.groovy').text
    }

    @Test
    @DisplayName('R1, R2 and R3 have no mail step and no alert parameter: ICE sends no email')
    void noEmailAnywhere() {
        ['receive', 'queue', 'process', 'test'].each { key ->
            def m = new IflowModel('ice', key)
            assert !m.text.contains('cname::Mail') && !m.text.toLowerCase().contains('smtp') : key
            assert !m.params.stringPropertyNames().any { it ==~ /(?i).*(smtp|mail|credential|alerts enabled|alert subject).*/ } : key   // 'Retention Alert Days' of the queue is a JMS monitor setting, not an email alert
        }
    }

    // ================================================================================================ R4

    @Test
    @DisplayName('R4: the HTTPS sender at /ICE/Test (role ESBMessaging.send, no XSRF check) relays the body to the ProcessDirect address of R3 with no step in between')
    void r4Relay() {
        def r4 = new IflowModel('ice', 'test'), r3 = new IflowModel('ice', 'process')
        assert r4.values('urlPath') == ['/ICE/Test'] as Set && r4.values('userRole') == ['ESBMessaging.send'] as Set && r4.values('xsrfProtection') == ['0'] as Set
        assert r4.values('address') == r3.values('address')
        assert r4.scriptSteps().isEmpty()
    }

    @Test
    @DisplayName('R4 relays directly to R3: a duplicate comes back to the caller as an error naming the key and the material document (no retry, no DLQ)')
    void r4Duplicate() {
        def r = IceFlows.process(sample(E02), [dedup: { String k -> sample(ENTRY).trim() }])
        assert r.outcome == 'duplicate' && r.dlq == null && r.sapWrites.isEmpty()
        assert r.error.message.contains('already posted as material document 4900000121/2026')
    }

    @Test
    @DisplayName('R4 relays directly to R3: a technical error comes back to the caller (no R2 retry, no R2 DLQ), a rejection is parked in the R3 DLQ, an unmapped event ends quietly')
    void r4Outcomes() {
        assert IceFlows.process(sample(E01), [rfc: DOWN]).outcome == 'error'
        def rejected = IceFlows.process(sample(E04), [rfc: { String q -> sample('ice/process/actual_ice-04_goods_movement_response_rejected.xml') }])
        assert rejected.outcome == 'parked' && rejected.dlq != null
        assert IceFlows.process(sample(E03)).outcome == 'nothing-to-post'
    }
}
