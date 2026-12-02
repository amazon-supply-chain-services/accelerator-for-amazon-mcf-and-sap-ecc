package com.amazon.mcf.ice.test

import com.amazon.mcf.ice.test.ice.IceFlows
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.ice.test.TestSupport.*

/**
 * Proves the harness itself works before the flow tests rely on it:
 *  1. every script of every ICE flow, and the collection's logMessage.groovy, compiles here (Groovy 4, the Message stub, the XmlSlurper shim)
 *  2. Set ICE Config is applied from the flow's own .iflw and parameters.prop
 *  3. the Value Mapping stand-in reads the shipped artifact, and the tenant table differs from it in the one row the tenant changed
 *  4. one real check end to end: the recorded ice-01 event through the real R3 scripts gives the recorded BAPI request
 */
class HarnessSmokeTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    @Test
    @DisplayName('Every script of every ICE flow compiles in the harness, and so does the collection\'s logMessage.groovy')
    void everyScriptCompiles() {
        def failures = []
        int count = 0
        def files = []
        FLOWS.ice.each { key, name -> new File(flow('ice', key), 'src/main/resources/script').listFiles({ f -> f.name.endsWith('.groovy') } as FileFilter)?.each { files << it } }
        files << new File(System.getProperty('collection.dir'), 'logMessage.groovy')
        files.each { f ->
            count++
            try { new GroovyShell(TestSupport.classLoader, new Binding()).parse(f) }
            catch (Throwable t) { failures << "${f.parentFile.parentFile.parentFile.parentFile.name}/${f.name}: ${t.message?.readLines()?.first()}" }
        }
        println "  compiled ${count} scripts"
        assert count == 8   // R1 1, R2 2, R3 4, R4 0, the collection 1
        assert failures.isEmpty() : failures.join('\n')
    }

    @Test
    @DisplayName('Set ICE Config is applied from the flow configuration (R3): the six BAPI defaults and enableLogging')
    void initialParametersFromConfiguration() {
        def p = parameters('ice', 'process')
        def m = initialParameters('ice', 'process', message(), [:], 'Set ICE Config')
        assert m.getProperty('ICE Default Plant') == p.getProperty('ICE_Default_Plant') && m.getProperty('ICE Default Plant') == '1200'
        assert m.getProperty('ICE Default Storage Location') == '0002' && m.getProperty('ICE Default GM Code') == '04'
        assert m.getProperty('ICE Entry UOM') == 'ST' && m.getProperty('ICE Posting Date Mode') == 'today' && m.getProperty('enableLogging') == 'true'
        def o = initialParameters('ice', 'process', message(), ['ICE_Default_Plant': '1300'], 'Set ICE Config')
        assert o.getProperty('ICE Default Plant') == '1300'
    }

    @Test
    @DisplayName('The Value Mapping stand-in reads the shipped artifact (908 and 001 for FOUND DEFECTIVE); the tenant table has 322 and no reason for that key and equals the shipped table elsewhere')
    void valueMappingStandIns() {
        def shipped = IceFlows.api(IceFlows.shippedTable()), tenant = IceFlows.api(IceFlows.tenantTable())
        def key = 'FOUND|FC_PROCESS|FC|DEFECTIVE|+'
        assert IceFlows.shippedTable().size() == 36 : IceFlows.shippedTable().size()   // 36 composite keys, 66 groups in value_mapping.xml (a key has a MOVE_TYPE group, most also a MOVE_REAS group)
        assert shipped.getMappedValue('AmazonICE', 'ICE_MOVE_TYPE', key, 'SAP', 'MOVE_TYPE') == '908'
        assert shipped.getMappedValue('AmazonICE', 'ICE_MOVE_REAS', key, 'SAP', 'MOVE_REAS') == '001'
        assert tenant.getMappedValue('AmazonICE', 'ICE_MOVE_TYPE', key, 'SAP', 'MOVE_TYPE') == '322'
        assert tenant.getMappedValue('AmazonICE', 'ICE_MOVE_REAS', key, 'SAP', 'MOVE_REAS') == null
        assert tenant.getMappedValue('AmazonICE', 'ICE_MOVE_TYPE', 'FOUND123|FC_PROCESS|FC|DEFECTIVE|+', 'SAP', 'MOVE_TYPE') == null
        def other = 'LOST|FC_PROCESS|FC|SELLABLE|-'
        assert tenant.getMappedValue('AmazonICE', 'ICE_MOVE_TYPE', other, 'SAP', 'MOVE_TYPE') == shipped.getMappedValue('AmazonICE', 'ICE_MOVE_TYPE', other, 'SAP', 'MOVE_TYPE')
    }

    @Test
    @DisplayName('ice-01: the recorded event through the real R3 scripts gives the recorded BAPI_GOODSMVT_CREATE request (PSTNG_DATE = the day the test runs)')
    void ice01Request() {
        def r = IceFlows.process(sample('ice/process/actual_ice-01_incoming_event.json'))
        assert r.outcome == 'posted'
        def today = new Date().format('yyyyMMdd', TimeZone.getTimeZone('UTC'))
        assert normalizeXml(r.sapWrites[0]) == normalizeXml(expected('ice/process/actual_ice-01_goods_movement_request.xml').replace('<PSTNG_DATE>20261125</PSTNG_DATE>', "<PSTNG_DATE>${today}</PSTNG_DATE>"))
    }

    @Test
    @DisplayName('The comparison helpers catch a difference (a changed value, a missing key) and accept number scale')
    void comparisonCatchesDifferences() {
        assertJsonEquals('{"a":5000.0,"b":[1,2]}', '{"b":[1,2],"a":5000.00}', 'scale and key order')
        def caught = { Closure c -> try { c(); false } catch (AssertionError ignored) { true } }
        assert caught { assertJsonEquals('{"unit":"CENTIMETER"}', '{"unit":"METER"}', 'value') }
        assert caught { assertJsonEquals('{"a":1,"b":2}', '{"a":1}', 'missing key') }
        assert normalizeXml("<a>\n  <b x='1'>v</b>\n</a>") == normalizeXml('<?xml version="1.0"?><a><b x="1">v</b></a>')
        assert caught { sample('ice/process/ice-01_incoming_event.json') }   // a fixture without actual_ or synth_ is refused
    }
}
