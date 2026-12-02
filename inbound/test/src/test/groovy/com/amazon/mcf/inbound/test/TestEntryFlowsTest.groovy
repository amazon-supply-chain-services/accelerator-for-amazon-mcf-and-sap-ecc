package com.amazon.mcf.inbound.test

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * The manual test entry flows (07 TestInboundPlan, TestBuildInboundPlan, 07 TestInboundShipment, 07b TestBuildInboundShipment): one script
 * turns the HTTP request into the {number, source: TEST} body the next flow expects. The Shipment numbers are padded to 10 digits.
 */
class TestEntryFlowsTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static String entry(String feature, String key, String body, Map headers = [:]) {
        def m = message(body)
        headers.each { k, v -> m.setHeader(k, v) }
        run(feature, key, '01_BuildTestRequest.groovy', 'processData', m)
        m.getBody(String)
    }

    @Test
    @DisplayName('Plan test flows: {"ebeln"} body or ebeln header becomes {ebeln, source: TEST}; nothing given fails')
    void plan() {
        ['test', 'testbuild'].each { k ->
            assert entry('plan', k, '{"ebeln":"4500022887"}') == '{"ebeln":"4500022887","source":"TEST"}'
            assert entry('plan', k, '', [ebeln: '4500022893']) == '{"ebeln":"4500022893","source":"TEST"}'
            def e = null
            try { entry('plan', k, '') } catch (Throwable t) { e = t }
            assert e?.message?.contains('ebeln is required')
        }
    }

    @Test
    @DisplayName('Shipment test flows: {"vbeln"} body or header becomes {vbeln, source: TEST}, padded to 10 digits; nothing given fails')
    void shipment() {
        ['test', 'testbuild'].each { k ->
            assert entry('shipment', k, '{"vbeln":"80018970"}') == '{"vbeln":"0080018970","source":"TEST"}'
            assert entry('shipment', k, '', [vbeln: '0080018971']) == '{"vbeln":"0080018971","source":"TEST"}'
            def e = null
            try { entry('shipment', k, '{}') } catch (Throwable t) { e = t }
            assert e?.message?.contains('vbeln is required')
        }
    }

    @Test
    @DisplayName('shipment-01b: the recorded TestBuildInboundShipment request reaches Build as delivery 0080018971')
    void shipment01bRequest() {
        def body = entry('shipment', 'testbuild', sample('shipment/build/actual_shipment-01b_build_request.json'))
        assert body == '{"vbeln":"0080018971","source":"TEST"}'
        def m = message(body)
        initialParameters('shipment', 'build', m)
        run('shipment', 'build', '00_ParseInput.groovy', 'processData', m)
        assert m.getProperty('vbeln') == '0080018971' && m.getProperty('qualifies') == 'true'
    }
}
