package com.amazon.mcf.inbound.test.plan

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Flow 1 InboundPlanScheduler, one timer run: the EKKO scan in (synth rows), one {ebeln, source} body per candidate out to
 * CreateInboundPlanFromSTO. The Scheduler does not read F01/F02; an STO that is already locked or done is sent anyway and Build answers
 * "not qualified" (journey test). No SAP write, no DLQ, no email.
 */
class InboundPlanSchedulerTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static Closure ekko(List<String> rows) {
        return { String req -> '<rfc:RFC_READ_TABLE.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions"><DATA>' +
            rows.collect { "<item><WA>${it}</WA></item>" }.join('') + '</DATA></rfc:RFC_READ_TABLE.Response>' }
    }

    static final Date NOW = Date.parse('yyyy-MM-dd HH:mm', '2026-11-24 09:00')

    @Test
    @DisplayName('Scan request: UB orders not deleted, changed since yesterday (aedatFrom = now - 1 day)')
    void scanRequest() {
        def s = PlanFlows.scheduler([ekko: ekko([]), now: NOW])
        assert s.aedatFrom == '20261123'
        def opts = (s.result.sapReads[0].request =~ /<TEXT>([^<]*)<\/TEXT>/).collect { it[1] }
        assert opts == ["BSART EQ 'UB'", "AND AEDAT GE '20261123'", "AND LOEKZ EQ ' '"]
    }

    @Test
    @DisplayName('Three candidates: three calls to CreateInboundPlanFromSTO, in EKKO order, body {ebeln, source: SCHEDULER}')
    void threeCandidates() {
        def rows = ['4500022887|UB  |20261123|1000|1300| ', '4500022893|UB  |20261123|1000|1300| ', '4500022894|UB  |20261124|1000|1300| ']
        def s = PlanFlows.scheduler([ekko: ekko(rows), now: NOW])
        assert s.sent == ['{"ebeln":"4500022887","source":"SCHEDULER"}', '{"ebeln":"4500022893","source":"SCHEDULER"}',
                          '{"ebeln":"4500022894","source":"SCHEDULER"}']
    }

    @Test
    @DisplayName('No candidates: the loop does not run')
    void none() {
        def s = PlanFlows.scheduler([ekko: ekko([]), now: NOW])
        assert s.sent.isEmpty()
        assert s.result.message.getBody(String).contains('0 candidate STO(s)')
    }

    @Test
    @DisplayName('A different document type parameter goes into the scan (amazonDocType = ZUB)')
    void docType() {
        def s = PlanFlows.scheduler([ekko: ekko([]), now: NOW, parameters: [amazonDocType: 'ZUB']])
        assert s.result.sapReads[0].request.contains("BSART EQ 'ZUB'")
    }

    @Test
    @DisplayName('More candidates than loopMaximum (500): the harness stops at 500 (what CPI does at the cap is on the tenant checklist)')
    void loopMaximum() {
        def rows = (1..501).collect { "45000${String.format('%05d', it)}|UB  |20261123|1000|1300| ".toString() }
        def s = PlanFlows.scheduler([ekko: ekko(rows), now: NOW])
        assert s.sent.size() == 500
    }
}
