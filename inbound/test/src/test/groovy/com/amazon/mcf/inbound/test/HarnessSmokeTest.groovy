package com.amazon.mcf.inbound.test

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Proves the harness itself works before the flow tests rely on it:
 *  1. every script of every Plan and Shipment flow compiles here (Groovy 4, the Message stub, the shims)
 *  2. Set Initial Parameters is applied from the flow's own .iflw and parameters.prop
 *  3. one real check end to end inside a flow: the recorded shipment-01 IDoc through the real Flow 4 scripts gives the recorded payload
 */
class HarnessSmokeTest {

    @AfterEach
    void reportFixtures() {
        takeUsedFixtures().each { println "  fixture: ${it}" }
    }

    @Test
    @DisplayName('Every script of every Plan and Shipment flow compiles in the harness')
    void everyScriptCompiles() {
        def failures = []
        int count = 0
        FLOWS.each { feature, flows ->
            flows.each { key, name ->
                def dir = new File(flow(feature, key), 'src/main/resources/script')
                dir.listFiles({ f -> f.name.endsWith('.groovy') } as FileFilter)?.each { f ->
                    count++
                    try { new GroovyShell(TestSupport.classLoader, new Binding()).parse(f) }
                    catch (Throwable t) { failures << "${feature}/${name}/${f.name}: ${t.message?.readLines()?.first()}" }
                }
            }
        }
        println "  compiled ${count} scripts"
        assert count > 0
        assert failures.isEmpty() : failures.join('\n')
    }

    @Test
    @DisplayName('Set Initial Parameters is applied from the flow configuration (Shipment Flow 4)')
    void initialParametersFromConfiguration() {
        def p = parameters('shipment', 'submit')
        def m = initialParameters('shipment', 'submit', message())
        assert m.getProperty('dimUnitMap') == p.getProperty('dimUnitMap')
        assert m.getProperty('facilityMap') == p.getProperty('facilityMap')
        assert m.getProperty('P_AUTH_HEADER_KEY') == p.getProperty('API Auth Header Key')

        def o = initialParameters('shipment', 'submit', message(), [dimUnitMap: 'M=METER:100'])
        assert o.getProperty('dimUnitMap') == 'M=METER:100'
    }

    @Test
    @DisplayName('shipment-01: recorded IDoc through the real Flow 4 parse and payload scripts gives the recorded createInboundShipment payload')
    void shipment01Payload() {
        def m = initialParameters('shipment', 'submit', message(sample('shipment/submit/actual_shipment-01_incoming_idoc.xml')))
        run('shipment', 'submit', '01_ParseIdoc.groovy', 'processData', m)
        assert m.getProperty('operation') == 'POST'
        run('shipment', 'submit', '02_AssemblePayload.groovy', 'processData', m)
        assertJsonEquals(expected('shipment/submit/actual_shipment-01_create_shipment_payload.json'), m.getBody(String),
            'createInboundShipment payload')
    }

    @Test
    @DisplayName('The comparison helpers catch a difference (a changed value, a missing key) and accept number scale')
    void comparisonCatchesDifferences() {
        assertJsonEquals('{"a":5000.0,"b":[1,2]}', '{"b":[1,2],"a":5000.00}', 'scale and key order')
        def caught = { Closure c -> try { c(); false } catch (AssertionError ignored) { true } }
        assert caught { assertJsonEquals('{"unit":"CENTIMETER"}', '{"unit":"METER"}', 'value') }
        assert caught { assertJsonEquals('{"a":1,"b":2}', '{"a":1}', 'missing key') }
        assert caught { assertJsonEquals('{"l":[1,2]}', '{"l":[1]}', 'list size') }
        assert normalizeXml("<a>\n  <b x='1'>v</b>\n</a>") == normalizeXml('<?xml version="1.0"?><a><b x="1">v</b></a>')
        assert caught { sample('shipment/submit/shipment-01_incoming_idoc.xml') }   // a fixture without actual_ or synth_ is refused
    }
}
