package com.amazon.mcf.inbound.test

import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

import static com.amazon.mcf.inbound.test.TestSupport.FLOWS
import static org.junit.jupiter.api.DynamicTest.dynamicTest

/**
 * Static checks of every Plan and Shipment .iflw, no message run:
 *   - each Script step names a script file that exists and a function that file defines
 *   - each {{param}} in the .iflw is defined in the flow's parameters.prop
 *   - parameters.prop defines no parameter the .iflw does not use (except the known ones listed below)
 *   - each router condition tests a property or header that a step of the same flow sets
 *   - the ProcessDirect addresses, JMS queues and Data Stores two flows share resolve to the same value
 * What these checks cannot see (adapter credentials, tenant-only settings) is on the tenant checklist in TEST_STRATEGY.md.
 */
class IflowWiringTest {

    /** The tenant script collection the Log steps use; it is not in this repository, so only its name and file names are checked. */
    static final String SCRIPT_COLLECTION = 'Reusable_Groovy_Scripts_for_Amazon_accelerators_Inbound'
    static final Set<String> COLLECTION_SCRIPTS = ['logException.groovy', 'logMessage.groovy'] as Set

    /** Headers a router may test that no step of the flow sets because an adapter sets them (the JMS sender adapter sets SAPJMSRetries). Not checked by this harness. */
    static final Set<String> PLATFORM_HEADERS = ['SAPJMSRetries'] as Set

    /** Parameters defined in parameters.prop that no .iflw step uses, as found; a new one fails the test until it is listed or used. */
    static final Map<String, Set<String>> KNOWN_UNUSED = [
        'plan/submit'       : ['SP_API_Token_Method'] as Set,            // design parameter table: "declared, not read by a step"
        'plan/poll'         : ['PollScheduler', 'pollIntervalMinutes'] as Set,   // design parameter table: "declared, not read by a step"
        'plan/getandconfirm': ['SP_API_Token_Method', 'logSuccessEvents'] as Set, // carried over from Poll; the design calls logSuccessEvents a logging toggle
    ]

    /** [caller, callee] over ProcessDirect: some address of the caller equals some address of the callee. */
    static final Map<String, List<List<String>>> PROCESS_DIRECT = [
        plan    : [['scheduler', 'create'], ['test', 'create'], ['create', 'build'], ['testbuild', 'build'], ['queue', 'submit'], ['poll', 'getandconfirm']],
        shipment: [['scheduler', 'create'], ['test', 'create'], ['create', 'build'], ['testbuild', 'build'], ['queue', 'submit'], ['poll', 'get']],
    ]
    static final Map<String, List<String>> QUEUE_FLOWS = [plan: ['create', 'receive', 'queue'], shipment: ['create', 'receive', 'queue']]
    static final Map<String, List<String>> STORE_FLOWS = [plan: ['submit', 'poll', 'getandconfirm'], shipment: ['submit', 'poll', 'get']]

    static Map<String, IflowModel> models(String feature) { FLOWS[feature].collectEntries { k, v -> [(k): new IflowModel(feature, k)] } }

    @TestFactory
    List<DynamicTest> perFlow() {
        def tests = []
        ['plan', 'shipment', 'isn'].each { feature ->
            models(feature).each { key, m ->
                tests << dynamicTest("${feature} ${m.name}: script steps resolve") {
                    def missing = m.scriptSteps().findAll { !it.bundle }.findAll { s ->
                        def f = m.scriptFile(s.script)
                        !f.exists() || !(f.text =~ /(?m)^\s*(def\s+|Message\s+|void\s+|Object\s+)+${s.function}\s*\(/).find()
                    }
                    assert missing.isEmpty() : "steps whose script or function is missing: ${missing}"
                    def external = m.scriptSteps().findAll { it.bundle }
                    assert external.every { it.bundle == SCRIPT_COLLECTION && it.script in COLLECTION_SCRIPTS } :
                        "script collection steps: ${external.collect { [it.step, it.bundle, it.script] }}"
                }
                tests << dynamicTest("${feature} ${m.name}: every {{param}} is defined") {
                    def undefined = m.placeholders().findAll { !m.params.containsKey(it) }
                    assert undefined.isEmpty() : "not in parameters.prop: ${undefined}"
                }
                tests << dynamicTest("${feature} ${m.name}: no unused parameter") {
                    def unused = (m.params.stringPropertyNames() - m.placeholders()) - (KNOWN_UNUSED["${feature}/${key}".toString()] ?: [] as Set)
                    assert unused.isEmpty() : "defined but not used by the .iflw: ${unused}"
                }
                tests << dynamicTest("${feature} ${m.name}: router conditions test values the flow sets") {
                    def props = m.propertiesSet(), headers = m.headersSet() + PLATFORM_HEADERS
                    def bad = []
                    m.conditions().each { c ->
                        (c.condition =~ /\$\{(property|header)\.([^}]+)\}/).each { all, kind, n ->
                            if (!(kind == 'property' ? props : headers).contains(n)) bad << "${c.router} / ${c.flow}: ${kind}.${n}"
                        }
                    }
                    assert bad.isEmpty() : "tested but never set in this flow: ${bad}"
                }
            }
        }
        tests
    }

    @TestFactory
    List<DynamicTest> betweenIsnFlows() {
        def ms = models('isn')
        def tests = []
        [['queue', 'process'], ['test', 'process']].each { pair ->
            def (caller, callee) = pair
            tests << dynamicTest("isn: ${ms[caller].name} calls ${ms[callee].name} on a shared ProcessDirect address") {
                def a = ms[caller].values('address').findAll { it.startsWith('/') }
                def b = ms[callee].values('address').findAll { it.startsWith('/') }
                assert !a.intersect(b).isEmpty() : "${caller} ${a} / ${callee} ${b}"
            }
        }
        tests << dynamicTest('isn: R1 sends to the JMS queue that R2 reads') {
            def sent = ms.receive.values('QueueName_outbound'), read = ms.queue.values('QueueName_inbound')
            assert sent.size() == 1 && sent == read : "R1 ${sent} / R2 ${read}"
        }
        tests << dynamicTest('isn: R2 and R3 park in one DLQ, which is not the main queue') {
            def r2 = ms.queue.values('QueueName_outbound'), r3 = ms.process.values('QueueName_outbound'), main = ms.queue.values('QueueName_inbound')
            assert r2.size() == 1 && r2 == r3 && r2 != main : "R2 ${r2} / R3 ${r3} / main ${main}"
        }
        tests
    }

    @TestFactory
    List<DynamicTest> betweenFlows() {
        def tests = []
        ['plan', 'shipment'].each { feature ->
            def ms = models(feature)
            PROCESS_DIRECT[feature].each { pair ->
                def (caller, callee) = pair
                tests << dynamicTest("${feature}: ${ms[caller].name} calls ${ms[callee].name} on a shared ProcessDirect address") {
                    def a = ms[caller].values('address').findAll { it.startsWith('/') }
                    def b = ms[callee].values('address').findAll { it.startsWith('/') }
                    assert !a.intersect(b).isEmpty() : "${caller} ${a} / ${callee} ${b}"
                }
            }
            tests << dynamicTest("${feature}: the flows that send to and read the queue use one queue name; the DLQ is another") {
                def names = QUEUE_FLOWS[feature].collect { k -> ms[k].values('QueueName.*') }
                assert names.every { it.size() == 1 } && names*.first().toSet().size() == 1 : "${QUEUE_FLOWS[feature]}: ${names}"
                def dlq = ms.submit.values('QueueName.*')
                assert dlq.size() == 1 && dlq.first() != names[0].first() : "DLQ ${dlq}"
            }
            tests << dynamicTest("${feature}: Submit writes, Poll selects and the Get flow deletes in one Data Store") {
                def stores = STORE_FLOWS[feature].collect { k -> ms[k].values('storageName') }
                def common = stores.inject { x, y -> x.intersect(y) }
                assert common.size() == 1 : "${STORE_FLOWS[feature]}: ${stores}"
            }
        }
        tests
    }
}
