package com.amazon.mcf.inbound.test.shipment

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Flow 1 InboundShipmentScheduler, one timer run: the LIKP scan in (synth rows), one {vbeln, source} body per delivery out to
 * CreateInboundShipmentFromDelivery. The 0001 check is Build's. No SAP write, no DLQ, no email.
 */
class InboundShipmentSchedulerTest {

    static Closure likp(List<String> rows) {
        return { String req -> '<rfc:RFC_READ_TABLE.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions"><DATA>' +
            rows.collect { "<item><WA>${it}</WA></item>" }.join('') + '</DATA></rfc:RFC_READ_TABLE.Response>' }
    }

    static String daysAgo(int n) { LocalDate.now(ZoneOffset.UTC).minusDays(n).format(DateTimeFormatter.ofPattern('yyyyMMdd')) }

    @Test
    @DisplayName('Scan request: deliveries of type NL changed in the last 7 days (deliveryLookbackDays); shippingPoint * adds no filter')
    void scanRequest() {
        def s = ShipmentFlows.scheduler([likp: likp([])])
        def opts = (s.result.sapReads[0].request =~ /<TEXT>([^<]*)<\/TEXT>/).collect { it[1] }
        assert opts == ["LFART EQ 'NL'", "AND AEDAT GE '${daysAgo(7)}'".toString()]
    }

    @Test
    @DisplayName('A shipping point and a shorter lookback go into the scan')
    void parameters() {
        def s = ShipmentFlows.scheduler([likp: likp([]), parameters: [shippingPoint: '1300', deliveryLookbackDays: '2']])
        def opts = (s.result.sapReads[0].request =~ /<TEXT>([^<]*)<\/TEXT>/).collect { it[1] }
        assert opts == ["LFART EQ 'NL'", "AND AEDAT GE '${daysAgo(2)}'".toString(), "AND VSTEL EQ '1300'"]
    }

    @Test
    @DisplayName('Two deliveries, one listed twice: two calls, in LIKP order, body {vbeln, source: SCHEDULER}')
    void candidates() {
        def s = ShipmentFlows.scheduler([likp: likp(['0080018970|NL  |20261117', '0080018971|NL  |20261123', '0080018970|NL  |20261117'])])
        assert s.sent == ['{"vbeln":"0080018970","source":"SCHEDULER"}', '{"vbeln":"0080018971","source":"SCHEDULER"}']
    }

    @Test
    @DisplayName('No deliveries: Has Deliveries? ends the run; no call')
    void none() {
        def s = ShipmentFlows.scheduler([likp: likp([])])
        assert s.result.branch('Has Deliveries?') == 'No Deliveries' && s.sent.isEmpty()
    }
}
