package com.amazon.mcf.inbound.test

import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper
import groovy.xml.XmlSlurper as RealXmlSlurper

/**
 * Shared helpers for the offline tests.
 *
 *  - flow(feature, key)          the iFlow folder (paths come from build.gradle, folder names from FLOWS below)
 *  - script(feature, key, file)  the REAL script from that folder, parsed and ready to call; messageLogFactory is a recorder
 *  - initialParameters(...)      what the flow's own "Set Initial Parameters" step sets: its property and header rows,
 *                                read from the .iflw, with {{param}} resolved from the flow's parameters.prop
 *  - sample / expected           fixture text; only actual_ (captured) and synth_ (hand-written) files are accepted,
 *                                and every fixture a test reads is reported in the test output
 *  - assertJsonEquals / normalizeXml / mask   comparison helpers
 *
 * No SAP or Amazon connectivity is involved anywhere.
 */
class TestSupport {

    /** iFlow folder of each flow, per feature. The keys are the names the tests use. */
    static final Map<String, Map<String, String>> FLOWS = [
        plan    : [scheduler: '01 InboundPlanScheduler', build: '02 BuildInboundPlanIDoc', create: '03 CreateInboundPlanFromSTO',
                   submit: '04 SubmitInboundPlan', poll: '05 PollInboundPlan', receive: '06 ReceiveInboundPlanIDoc',
                   test: '07 TestInboundPlan', queue: '08 ReadInboundPlansFromQueue', getandconfirm: '09 GetAndConfirmInboundPlan',
                   testbuild: 'TestBuildInboundPlan'],
        shipment: [scheduler: '01 InboundShipmentScheduler', build: '02 BuildInboundShipmentIDoc',
                   create: '03 CreateInboundShipmentFromDelivery', submit: '04 SubmitInboundShipment', poll: '05 PollInboundShipment',
                   receive: '06 ReceiveInboundShipmentIDoc', test: '07 TestInboundShipment', testbuild: '07b TestBuildInboundShipment',
                   queue: '08 ReadInboundShipmentsFromQueue', get: '09 GetInboundShipment'],
        isn     : [receive: 'R1 Receive Inbound Shipment Notifications via SQS', queue: 'R2 Read Inbound Shipment Notifications from Message Queue',
                   process: 'R3 Receive Inbound Shipment Notification from Amazon To ECC', test: 'R4 TEST - ISN HTTP Test Harness'],
    ]

    // ------------------------------------------------------------------------------------------------ flows and scripts

    static File flow(String feature, String key) {
        def root = System.getProperty("flows.${feature}")
        assert root : "Missing system property flows.${feature} (check build.gradle)"
        def name = FLOWS[feature]?.get(key)
        assert name : "Unknown flow '${key}' for ${feature}"
        def dir = new File(root, name)
        assert dir.isDirectory() : "Flow folder not found: ${dir}"
        return dir
    }

    static File scriptFile(String feature, String key, String file) {
        def f = new File(flow(feature, key), 'src/main/resources/script/' + file)
        assert f.isFile() : "Script not found: ${f}"
        return f
    }

    /** The real script, parsed with a fresh binding. Call a function with script.invokeMethod(name, message). */
    static Script script(String feature, String key, String file, MessageLogRecorder log = new MessageLogRecorder()) {
        def binding = new Binding()
        binding.setVariable('messageLogFactory', log)
        return new GroovyShell(TestSupport.classLoader, binding).parse(scriptFile(feature, key, file))
    }

    /** Run one script function on the message, as a CPI Script step with that Script Function would. */
    static Message run(String feature, String key, String file, String function, Message msg, MessageLogRecorder log = new MessageLogRecorder()) {
        script(feature, key, file, log).invokeMethod(function, msg)
        return msg
    }

    // ------------------------------------------------------------------------------------------------ configuration

    /** The flow's parameters.prop, with Java properties escaping resolved (parameter names may contain spaces). */
    static Properties parameters(String feature, String key) {
        def p = new Properties()
        new File(flow(feature, key), 'src/main/resources/parameters.prop').withInputStream { p.load(it) }
        return p
    }

    static File iflw(String feature, String key) {
        def dir = new File(flow(feature, key), 'src/main/resources/scenarioflows/integrationflow')
        def files = dir.listFiles({ f -> f.name.endsWith('.iflw') } as FileFilter)
        assert files?.length == 1 : "Expected one .iflw in ${dir}"
        return files[0]
    }

    /**
     * Apply the flow's "Set Initial Parameters" Content Modifier to the message: every property row and header row of type
     * constant, with {{param}} replaced by the parameters.prop value. parameterOverrides replaces a parameter value for one
     * test (for example a temporary tenant value); it is keyed by parameter name, as in the Configure tab.
     */
    static Message initialParameters(String feature, String key, Message msg, Map<String, String> parameterOverrides = [:],
                                     String stepName = 'Set Initial Parameters') {
        def params = parameters(feature, key)
        parameterOverrides.each { k, v ->
            assert params.containsKey(k) : "Override for unknown parameter '${k}' in ${FLOWS[feature][key]}"
            params.setProperty(k, v)
        }
        def cm = contentModifier(feature, key, stepName)
        rows(cm.propertyTable).each { r -> msg.setProperty(r.Name, resolve(r.Value, params, feature, key)) }
        rows(cm.headerTable).each { r -> msg.setHeader(r.Name, resolve(r.Value, params, feature, key)) }
        return msg
    }

    /** {propertyTable, headerTable} of the Content Modifier with this step name. */
    static Map<String, String> contentModifier(String feature, String key, String stepName) {
        def doc = new RealXmlSlurper(false, false).parse(iflw(feature, key))
        def step = doc.'**'.find { it.name() == 'bpmn2:callActivity' && it.@name.text() == stepName }
        assert step : "No step '${stepName}' in ${iflw(feature, key).name}"
        def prop = { String k -> step.'bpmn2:extensionElements'.'ifl:property'.find { it.key.text() == k }?.value?.text() ?: '' }
        return [propertyTable: prop('propertyTable'), headerTable: prop('headerTable')]
    }

    /** Rows of a Content Modifier table (the value is XML escaped inside the .iflw, already unescaped here). */
    static List<Map<String, String>> rows(String table) {
        if (!table?.trim()) return []
        def doc = new RealXmlSlurper(false, false).parseText('<rows>' + table + '</rows>')
        return doc.row.collect { r -> r.cell.collectEntries { c -> [(c.@id.text()): c.text()] } }
            .findAll { it.Action == 'Create' && it.Type == 'constant' }
    }

    /** Every Create row of a Content Modifier table, whatever its type (rows() keeps only the constants). */
    static List<Map<String, String>> allRows(String table) {
        if (!table?.trim()) return []
        def doc = new RealXmlSlurper(false, false).parseText('<rows>' + table + '</rows>')
        return doc.row.collect { r -> r.cell.collectEntries { c -> [(c.@id.text()): c.text()] } }.findAll { it.Action == 'Create' }
    }

    /** The loop of a Looping Process Call step: [condition: the expression, max: loopMaximum]. */
    static Map loop(String feature, String key, String stepName) {
        def doc = new RealXmlSlurper(false, false).parse(iflw(feature, key))
        def step = doc.'**'.find { it.name() == 'bpmn2:callActivity' && it.@name.text() == stepName }
        assert step : "No step '${stepName}' in ${iflw(feature, key).name}"
        def lc = step.'bpmn2:standardLoopCharacteristics'
        return [condition: lc.'bpmn2:loopCondition'.text(), max: lc.@loopMaximum.text() as int]
    }

    private static String resolve(String value, Properties params, String feature, String key) {
        return value.replaceAll(/\{\{([^}]+)\}\}/) { all, name ->
            assert params.containsKey(name) : "{{${name}}} is not defined in ${FLOWS[feature][key]} parameters.prop"
            params.getProperty(name)
        }
    }

    // ------------------------------------------------------------------------------------------------ routers

    /**
     * The branch a router takes for this message, decided by the router's own conditions in the .iflw (not by the test).
     * Supports the condition forms the flows use: ${property.X} = 'v' / ${header.X} = 'v' (also !=, >, >=, <, <=), ${exception.message} contains 'v', joined by or / and.
     * Returns the name of the sequence flow taken: the first one whose condition holds, else the router's default flow.
     */
    static String route(String feature, String key, String gatewayName, Message msg, Map<String, String> parameterOverrides = [:]) {
        def doc = new RealXmlSlurper(false, false).parse(iflw(feature, key))
        def gws = doc.'**'.findAll { it.name() == 'bpmn2:exclusiveGateway' && it.@name.text() == gatewayName }
        assert gws.size() == 1 : "Router '${gatewayName}' found ${gws.size()} times in ${FLOWS[feature][key]}"
        def gw = gws[0]
        def flows = doc.'**'.findAll { it.name() == 'bpmn2:sequenceFlow' && it.@sourceRef.text() == gw.@id.text() }
        def params = parameters(feature, key)
        parameterOverrides.each { k, v -> params.setProperty(k, v) }
        def taken = flows.find { f -> f.'bpmn2:conditionExpression'.text() && holds(resolve(f.'bpmn2:conditionExpression'.text(), params, feature, key), msg) }
        if (!taken) taken = flows.find { it.@id.text() == gw.@default.text() }
        assert taken : "Router '${gatewayName}': no condition holds and no default flow"
        return taken.@name.text()
    }

    private static boolean holds(String expr, Message msg) {
        def ors = expr.split(/\s+or\s+/)
        return ors.any { o -> o.split(/\s+and\s+/).every { term(it.trim(), msg) } }
    }

    private static boolean term(String t, Message msg) {
        def m = (t =~ /^\$\{(property|header|exception)\.([^}]+)\}\s*(!?=|>=|<=|>|<|contains)\s*'([^']*)'$/)
        assert m.matches() : "Unsupported router condition: ${t}"
        def actual
        if (m.group(1) == 'exception') {
            // ${exception.message}: the message of the exception the run caught (the harness keeps it in the property CamelExceptionCaught)
            def ex = msg.getProperty('CamelExceptionCaught')
            assert m.group(2) == 'message' : "Unsupported exception field in: ${t}"
            actual = (ex instanceof Throwable) ? ex.message : null
        } else {
            actual = m.group(1) == 'property' ? msg.getProperty(m.group(2)) : msg.getHeader(m.group(2))
        }
        def a = actual?.toString() ?: '', b = m.group(4), op = m.group(3)
        if (op == 'contains') return a.contains(b)
        if (op == '=') return a == b
        if (op == '!=') return a != b
        // ordering: numeric when both sides are numbers, else string order. This is the harness's reading of the comparison; the tenant's Camel Simple behaviour is not verified here.
        int c = (a ==~ /-?\d+(\.\d+)?/ && b ==~ /-?\d+(\.\d+)?/) ? new BigDecimal(a).compareTo(new BigDecimal(b)) : a.compareTo(b)
        return op == '>' ? c > 0 : op == '>=' ? c >= 0 : op == '<' ? c < 0 : c <= 0
    }

    /**
     * The Content Modifier a router branch leads to ({propertyTable, headerTable}), found by following the sequence flow named
     * branch from the router; for flows that give several steps one name (R2 has two "Set custom status" steps).
     */
    static Map<String, String> contentModifierAfter(String feature, String key, String gatewayName, String branchStartsWith) {
        def doc = new RealXmlSlurper(false, false).parse(iflw(feature, key))
        def gw = doc.'**'.find { it.name() == 'bpmn2:exclusiveGateway' && it.@name.text() == gatewayName }
        assert gw : "No router '${gatewayName}' in ${iflw(feature, key).name}"
        def sf = doc.'**'.find { it.name() == 'bpmn2:sequenceFlow' && it.@sourceRef.text() == gw.@id.text() && it.@name.text().startsWith(branchStartsWith) }
        assert sf : "No branch '${branchStartsWith}' from '${gatewayName}'"
        def step = doc.'**'.find { it.name() == 'bpmn2:callActivity' && it.@id.text() == sf.@targetRef.text() }
        assert step : "Branch '${branchStartsWith}' of '${gatewayName}' does not lead to a step"
        def prop = { String k -> step.'bpmn2:extensionElements'.'ifl:property'.find { it.key.text() == k }?.value?.text() ?: '' }
        return [step: step.@name.text(), propertyTable: prop('propertyTable'), headerTable: prop('headerTable')]
    }

    // ------------------------------------------------------------------------------------------------ fixtures

    static final ThreadLocal<List<String>> USED = ThreadLocal.withInitial { [] }

    static String sample(String path) { fixture('samples.dir', path) }

    static String expected(String path) { fixture('expected.dir', path) }

    /** The fixtures read since the last call, with their source (actual or synth), for the test output. */
    static List<String> takeUsedFixtures() {
        def l = new ArrayList<>(USED.get())
        USED.get().clear()
        return l
    }

    private static String fixture(String dirProp, String path) {
        def name = new File(path).name
        assert name.startsWith('actual_') || name.startsWith('synth_') :
            "Fixture '${path}' must be named actual_ (captured) or synth_ (hand-written)"
        def f = new File(System.getProperty(dirProp), path)
        assert f.isFile() : "Fixture not found: ${f}"
        USED.get() << ((name.startsWith('actual_') ? 'actual ' : 'synth  ') + path)
        return f.getText('UTF-8')
    }

    // ------------------------------------------------------------------------------------------------ comparison

    static Message message(String body = '') {
        def m = new Message()
        m.setBody(body)
        return m
    }

    /** JSON equality on the parsed structure (key order and number scale such as 5000.0 vs 5000.00 do not matter). */
    static void assertJsonEquals(String expectedJson, String actualJson, String what) {
        def e = new JsonSlurper().parseText(expectedJson), a = new JsonSlurper().parseText(actualJson)
        def diffs = []
        diff(e, a, '$', diffs)
        assert diffs.isEmpty() : "${what}: ${diffs.size()} difference(s)\n  " + diffs.take(15).join('\n  ')
    }

    private static void diff(Object e, Object a, String path, List<String> out) {
        if (e instanceof Map && a instanceof Map) {
            (e.keySet() + a.keySet()).each { k ->
                if (!e.containsKey(k)) out << "${path}.${k}: unexpected ${a[k]}"
                else if (!a.containsKey(k)) out << "${path}.${k}: missing (expected ${e[k]})"
                else diff(e[k], a[k], "${path}.${k}", out)
            }
        } else if (e instanceof List && a instanceof List) {
            if (e.size() != a.size()) out << "${path}: ${a.size()} item(s), expected ${e.size()}"
            [e.size(), a.size()].min().times { i -> diff(e[i], a[i], "${path}[${i}]", out) }
        } else if (e instanceof Number && a instanceof Number) {
            if ((e as BigDecimal).compareTo(a as BigDecimal) != 0) out << "${path}: ${a}, expected ${e}"
        } else if (e != a) {
            out << "${path}: ${a}, expected ${e}"
        }
    }

    /** XML text with formatting removed and quotes made uniform, for comparing RFC payloads. */
    static String normalizeXml(String xml) {
        return xml.replaceAll(/<\?xml[^>]*\?>/, '').replaceAll(/>\s+</, '><').replace("'", '"').replaceAll(/\s+/, ' ').trim()
    }

    /** Replace every match of each pattern with <MASKED>, for values that differ per run (timestamps, tokens, Monitor ids). */
    static String mask(String text, List<String> patterns) {
        patterns.inject(text) { t, p -> t.replaceAll(p, '<MASKED>') }
    }
}
