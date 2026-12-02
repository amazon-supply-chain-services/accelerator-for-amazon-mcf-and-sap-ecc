package com.amazon.mcf.ice.test

import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

import static com.amazon.mcf.ice.test.TestSupport.FLOWS
import static org.junit.jupiter.api.DynamicTest.dynamicTest

/**
 * Static checks of every ICE .iflw (R1 to R4), no message run:
 *   - each Script step names a script file that exists and a function that file defines
 *   - each {{param}} in the .iflw is defined in the flow's parameters.prop
 *   - parameters.prop defines no parameter the .iflw does not use
 *   - each router condition tests a property or header that a step of the same flow sets
 *   - the ProcessDirect addresses, JMS queues and the Data Store two flows share resolve to the same value
 * What these checks cannot see (adapter credentials, tenant-only settings) is on the tenant checklist in TEST_STRATEGY.md.
 */
class IflowWiringTest {

    /** The tenant script collection the Log steps use; its logMessage.groovy is the copy in script-collection/, the rest of the collection is not in this repository. */
    static final String SCRIPT_COLLECTION = 'Reusable_Groovy_Scripts_for_Amazon_accelerators_Inventory'
    static final Set<String> COLLECTION_SCRIPTS = ['logException.groovy', 'logMessage.groovy'] as Set

    /** Headers a router may test that no step of the flow sets because an adapter sets them (the JMS sender adapter sets SAPJMSRetries). Not checked by this harness. */
    static final Set<String> PLATFORM_HEADERS = ['SAPJMSRetries'] as Set

    static Map<String, IflowModel> models() { FLOWS.ice.collectEntries { k, v -> [(k): new IflowModel('ice', k)] } }

    @TestFactory
    List<DynamicTest> perFlow() {
        def tests = []
        models().each { key, m ->
            tests << dynamicTest("ice ${m.name}: script steps resolve") {
                def missing = m.scriptSteps().findAll { !it.bundle }.findAll { s ->
                    def f = m.scriptFile(s.script)
                    !f.exists() || !(f.text =~ /(?m)^\s*(def\s+|Message\s+|void\s+|Object\s+)+${s.function}\s*\(/).find()
                }
                assert missing.isEmpty() : "steps whose script or function is missing: ${missing}"
                def external = m.scriptSteps().findAll { it.bundle }
                assert external.every { it.bundle == SCRIPT_COLLECTION && it.script in COLLECTION_SCRIPTS } : "script collection steps: ${external.collect { [it.step, it.bundle, it.script] }}"
                def used = m.scriptSteps().findAll { !it.bundle }*.script as Set
                def files = (new File(m.dir, 'src/main/resources/script').listFiles() ?: [])*.name as Set
                assert files == used : "script files not used by a step, or steps without a file: ${files ^ used}"
            }
            tests << dynamicTest("ice ${m.name}: every {{param}} is defined") {
                def undefined = m.placeholders().findAll { !m.params.containsKey(it) }
                assert undefined.isEmpty() : "not in parameters.prop: ${undefined}"
            }
            tests << dynamicTest("ice ${m.name}: no unused parameter") {
                def unused = m.params.stringPropertyNames() - m.placeholders()
                assert unused.isEmpty() : "defined but not used by the .iflw: ${unused}"
            }
            tests << dynamicTest("ice ${m.name}: router conditions test values the flow sets") {
                def props = m.propertiesSet(), headers = m.headersSet() + PLATFORM_HEADERS
                def bad = []
                m.conditions().each { c ->
                    (c.condition =~ /\$\{(property|header)\.([^}]+)\}/).each { all, kind, n ->
                        if (!(kind == 'property' ? props : headers).contains(n)) bad << "${c.router} / ${c.flow}: ${kind}.${n}"
                    }
                }
                assert bad.isEmpty() : "tested but never set in this flow: ${bad}"
            }
            tests << dynamicTest("ice ${m.name}: router conditions use the form the designer accepts") {
                m.conditions().each { c ->
                    assert c.condition ==~ /\$\{(property|header|exception)\.[^}]+\}\s*(=|!=|>|>=|<|<=)\s*'[^']*'/ : "${c.router} / ${c.flow}: ${c.condition}"
                }
            }
        }
        tests
    }

    @TestFactory
    List<DynamicTest> betweenFlows() {
        def ms = models()
        def tests = []
        [['queue', 'process'], ['test', 'process']].each { pair ->
            def (caller, callee) = pair
            tests << dynamicTest("ice: ${ms[caller].name} calls ${ms[callee].name} on a shared ProcessDirect address") {
                def a = ms[caller].values('address').findAll { it.startsWith('/') }
                def b = ms[callee].values('address').findAll { it.startsWith('/') }
                assert !a.intersect(b).isEmpty() : "${caller} ${a} / ${callee} ${b}"
            }
        }
        tests << dynamicTest('ice: R1 sends to the JMS queue that R2 reads') {
            def sent = ms.receive.values('QueueName_outbound'), read = ms.queue.values('QueueName_inbound')
            assert sent.size() == 1 && sent == read : "R1 ${sent} / R2 ${read}"
        }
        tests << dynamicTest('ice: R2 and R3 park in one DLQ, which is not the main queue') {
            def r2 = ms.queue.values('QueueName_outbound'), r3 = ms.process.values('QueueName_outbound'), main = ms.queue.values('QueueName_inbound')
            assert r2.size() == 1 && r2 == r3 && r2 != main : "R2 ${r2} / R3 ${r3} / main ${main}"
        }
        tests << dynamicTest('ice: R3 reads and writes the Data Store ICE_DEDUP') {
            assert ms.process.values('storageName') == ['ICE_DEDUP'] as Set
        }
        tests
    }
}
