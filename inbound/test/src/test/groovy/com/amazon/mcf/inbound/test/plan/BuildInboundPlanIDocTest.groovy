package com.amazon.mcf.inbound.test.plan

import groovy.json.JsonSlurper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Flow 2 BuildInboundPlanIDoc, one STO per run: the SAP reads in (SapTables stand-in), the Build response out ({ebeln, qualifies, idocXml}).
 * The SAP rows are synth, worked back from the recorded IDocs (tools/derive_synth_fixtures.py); the receiving plant T001W responses and the
 * expected IDocs and the plan-04 response are recorded. So the recorded cases prove the builder reproduces what it built on the tenant from
 * rows consistent with it; they do not prove what SAP returned. Build is read-only: no SAP write, no DLQ, no email in any case.
 * CREDAT and CRETIM are the run time and are masked.
 */
class BuildInboundPlanIDocTest {

    static final String PLAN_01 = 'plan/build/synth_plan-01_sap_tables.json'
    static final String PLAN_03 = 'plan/build/synth_plan-03_sap_tables.json'

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static Map response(r) { (Map) new JsonSlurper().parseText(r.message.getBody(String)) }

    static String runTime(String idoc) {
        idoc.replaceAll(/<CREDAT>\d{8}<\/CREDAT>/, '<CREDAT>#</CREDAT>').replaceAll(/<CRETIM>\d{6}<\/CRETIM>/, '<CRETIM>#</CRETIM>').trim()
    }

    /** The IDoc Build returned, as recorded at Submit: the queue body without its PLANMETA line. */
    static String recordedIdoc(String submitFixture) { runTime(PlanMeta.strip(sample(submitFixture))) }

    static String where(r, String table) { (r.sapReads.find { it.table == table }.request =~ /<TEXT>([^<]*)<\/TEXT>/).collect { it[1] }.join(' ') }

    // ------------------------------------------------------------------------------------------------ recorded IDocs

    @Test
    @DisplayName('plan-01-create-confirmed (Build step): F01 and F02 blank, one open item; the IDoc equals the recorded one')
    void plan01() {
        def r = PlanFlows.build('4500022887', [tables: SapTables.of(PLAN_01)])
        def resp = response(r)
        assert r.outcome == 'qualifies' && resp.ebeln == '4500022887'
        assert runTime(resp.idocXml) == recordedIdoc('plan/submit/actual_plan-01_incoming_idoc.xml')
        assert r.sapReads*.table == ['EKKO', 'EKPO', 'EKET', 'TEXTS', 'T001W', 'ADRC', 'T001W_RECEIVING']
        assert where(r, 'EKKO') == "EBELN EQ '4500022887' AND LOEKZ EQ ' '"
        assert where(r, 'EKPO') == "EBELN EQ '4500022887' AND ELIKZ EQ ' ' AND LOEKZ EQ ' '"
        assert where(r, 'EKET') == "EBELN EQ '4500022887' AND EBELP EQ '00010'"
        assert where(r, 'T001W') == "WERKS EQ '1300'" : 'supplying plant = EKKO-RESWK'
        assert where(r, 'ADRC') == "ADDRNUMBER EQ '0000099001'"
        assert where(r, 'T001W_RECEIVING') == "WERKS EQ '1200'" : 'receiving plant = EKPO-WERKS'
        assert r.sapWrites.isEmpty()
    }

    @Test
    @DisplayName('plan-03-reprocess-update-confirm (Build step): F01 = REPROCESS with the plan id in F02 qualifies; the IDoc equals the recorded one')
    void plan03() {
        def r = PlanFlows.build('4500022894', [tables: SapTables.of(PLAN_03)])
        assert r.outcome == 'qualifies'
        assert runTime(response(r).idocXml) == recordedIdoc('plan/submit/actual_plan-03_incoming_idoc.xml')
    }

    @Test
    @DisplayName('plan-24 (real SAP responses, STO 4500022901): Build asks for exactly the fields and keys SAP echoed back, and builds the IDoc recorded for the same data on STO 4500022898')
    void plan24() {
        def r = PlanFlows.build('4500022901', [tables: SapTables.recorded24()])
        assert r.outcome == 'qualifies'
        // the request: SAP echoes the requested fields (FIELDS) and the where clause (OPTIONS) in each RFC_READ_TABLE response
        r.sapReads.findAll { it.table != 'TEXTS' }.each { c ->
            def recorded = new groovy.xml.XmlSlurper().parseText(SapTables.recorded24().respond(c.table, c.request))
            def asked = new groovy.xml.XmlSlurper().parseText(c.request)
            assert asked.FIELDS.item*.FIELDNAME*.text() == recorded.FIELDS.item*.FIELDNAME*.text() : "${c.table}: fields"
            assert asked.OPTIONS.item*.TEXT*.text() == recorded.OPTIONS.item*.TEXT*.text() : "${c.table}: where clause"
        }
        // the IDoc: plan-22 (STO 4500022898) was built from the same plants, material, quantity and dates
        def expectedIdoc = new JsonSlurper().parseText(expected('plan/build/actual_plan-22_build_response.json')).idocXml.replace('4500022898', '4500022901')
        assert runTime(response(r).idocXml) == runTime(expectedIdoc)
    }

    @Test
    @DisplayName('Real RFC_READ_TEXT for a text never saved: SAP answers an item with an empty TDLINE plus an E message; F01 and F02 read as blank and the order qualifies')
    void textNeverSaved() {
        def r = PlanFlows.build('4500022901', [tables: SapTables.recorded24()])
        assert r.message.getProperty('f01Text') == '' && r.message.getProperty('f02Text') == '' && r.message.getProperty('qualifies') == true
    }

    @Test
    @DisplayName('plan-23: the PO values of the recorded BAPI_PO_CREATE1 response for STO 4500022899 are the ones the Build rows for plan-23 hold')
    void plan23PoValuesMatchRows() {
        def po = new groovy.xml.XmlSlurper().parseText(sample('postman/actual_create-sto-4500022899_response.xml'))
        def rows = SapTables.of('plan/build/synth_plan-23_sap_tables.json').tables
        def ekko = rows.EKKO[0].split('\\|', -1)*.trim()
        def ekpo = rows.EKPO[0].split('\\|', -1)*.trim()
        def eket = rows.EKET[0].split('\\|', -1)*.trim()
        assert [po.EXPHEADER.PO_NUMBER.text(), po.EXPHEADER.DOC_TYPE.text(), po.EXPHEADER.PURCH_ORG.text(), po.EXPHEADER.SUPPL_PLNT.text(),
                po.EXPHEADER.CREAT_DATE.text().replace('-', '')] == [ekko[0], ekko[1], ekko[3], ekko[4], ekko[2]]
        def item = po.POITEM.item
        assert [item.MATERIAL.text(), item.PLANT.text(), item.PO_UNIT.text(), item.ITEM_CAT.text(), item.QUANTITY.text() as BigDecimal] ==
               [ekpo[2], ekpo[3], ekpo[5], ekpo[8], ekpo[4] as BigDecimal]
        assert po.POSCHEDULE.item.STAT_DATE.text().replace('-', '') == eket[3]
        assert po.POTEXTHEADER.item.size() == 0 : 'no F01 or F02 text on a new STO'
    }

    @Test
    @DisplayName('plan-22-testbuild (TestBuildInboundPlan, pasted run, STO 4500022898): the request goes through the test entry flow; the whole Build response equals the recorded one')
    void plan22() {
        def request = new groovy.json.JsonSlurper().parseText(sample('plan/build/actual_plan-22_build_request.json'))
        def m = message(sample('plan/build/actual_plan-22_build_request.json'))
        run('plan', 'testbuild', '01_BuildTestRequest.groovy', 'processData', m)
        assert m.getBody(String) == '{"ebeln":"4500022898","source":"TEST"}'
        def r = PlanFlows.build(request.ebeln, [tables: SapTables.of('plan/build/synth_plan-22_sap_tables.json')])
        def recorded = new JsonSlurper().parseText(expected('plan/build/actual_plan-22_build_response.json'))
        def got = response(r)
        assert got.subMap(['ebeln', 'qualifies']) == recorded.subMap(['ebeln', 'qualifies'])
        assert runTime(got.idocXml) == runTime(recorded.idocXml)
    }

    @Test
    @DisplayName('plan-04-not-qualified: after plan-02 wrote F01 = FAILURE (F02 kept), Build answers exactly the recorded response')
    void plan04() {
        def t = SapTables.of(PLAN_03)
        t.tables.TEXTS = [F01: 'FAILURE', F02: '56461bd5-7402-4bd7-8d1c-77d2c9fd809a']
        def r = PlanFlows.build('4500022894', [tables: t])
        assertJsonEquals(expected('plan/build/actual_plan-04_build_response.json'), r.message.getBody(String), 'Build response')
    }

    // ------------------------------------------------------------------------------------------------ qualification table (synth)

    @ParameterizedTest(name = 'not qualified: F01 = {0}, F02 = {1}')
    @CsvSource(value = ["IN_PROGRESS|''", "COMPLETE|plan-id", "FAILURE|plan-id", "FAILURE|''", "CLOSED|''", "SOMETHING|''", "''|plan-id"], delimiter = '|')
    void notQualifiedTexts(String f01, String f02) {
        def t = SapTables.of(PLAN_01)
        t.tables.TEXTS = [F01: f01, F02: f02]
        def r = PlanFlows.build('4500022887', [tables: t])
        assert response(r) == [ebeln: '4500022887', qualifies: false, idocXml: '']
        assert r.sapWrites.isEmpty()
    }

    @Test
    @DisplayName('plan-12 at Build: F01 = REPROCESS with F02 blank qualifies (SubmitInboundPlan refuses it and writes FAILURE)')
    void reprocessWithoutId() {
        def t = SapTables.of(PLAN_01)
        t.tables.TEXTS = [F01: 'REPROCESS', F02: '']
        def r = PlanFlows.build('4500022887', [tables: t])
        assert r.outcome == 'qualifies'
        assert response(r).idocXml.contains('<E1EDKT2 SEGMENT="1"><TDLINE>REPROCESS</TDLINE></E1EDKT2>')
    }

    @Test
    @DisplayName('No open items (all delivered or deleted): not qualified; the plant reads still run and do not fail')
    void noOpenItems() {
        def t = SapTables.of(PLAN_01)
        t.tables.EKPO = []
        t.tables.EKET = []
        def r = PlanFlows.build('4500022887', [tables: t])
        assert response(r) == [ebeln: '4500022887', qualifies: false, idocXml: '']
    }

    @Test
    @DisplayName('STO not found (or deleted): EKKO and EKPO return nothing; not qualified')
    void stoNotFound() {
        def t = SapTables.of(PLAN_01)
        t.tables.EKKO = []
        t.tables.EKPO = []
        t.tables.EKET = []
        t.tables.T001W = []
        t.tables.ADRC = []
        def r = PlanFlows.build('4500099999', [tables: t])
        assert response(r) == [ebeln: '4500099999', qualifies: false, idocXml: '']
    }

    @Test
    @DisplayName('Open items on two receiving plants: not qualified (a plan has one destination)')
    void multiPlant() {
        def t = SapTables.of(PLAN_01)
        t.tables.EKPO << '4500022887|00020|TG61              |1400|        2.000|ST | | |7'
        def r = PlanFlows.build('4500022887', [tables: t])
        assert r.message.getProperty('multiPlant') == 'true'
        assert response(r).qualifies == false
    }

    @Test
    @DisplayName('Open items but no supplying plant on the PO (EKKO-RESWK blank): the run fails before the T001W read (Error End)')
    void noSupplyingPlant() {
        def t = SapTables.of(PLAN_01)
        t.tables.EKKO = ['4500022887|UB  |20261117|1000|    | ']
        def e = null
        try { PlanFlows.build('4500022887', [tables: t]) } catch (Throwable x) { e = x }
        assert e?.message == 'BuildInboundPlanIDoc 4500022887: no supplying plant (EKKO-RESWK) on the PO'
    }

    // ------------------------------------------------------------------------------------------------ content rules (synth)

    @Test
    @DisplayName('Two open items on one plant: two item blocks, SUMME 2 and 7.0; every item gets the first item\'s delivery date (EKET is read for the first item)')
    void twoItems() {
        def t = SapTables.of(PLAN_01)
        t.tables.EKPO << '4500022887|00020|TG61              |1200|        2.000|ST | | |7'
        def r = PlanFlows.build('4500022887', [tables: t])
        def idoc = new groovy.xml.XmlSlurper().parseText(response(r).idocXml).IDOC
        assert idoc.E1EDP01*.POSEX*.text() == ['00010', '00020']
        assert idoc.E1EDP01*.MENGE*.text() == ['5.0', '2.0']
        assert idoc.E1EDP19.findAll { it.QUALF.text() == '002' }*.IDTNR*.text() == ['TG60', 'TG61']
        assert idoc.E1EDP20*.EDATU*.text() == ['20261127', '20261127']
        assert idoc.E1EDS01*.SUMME*.text() == ['2', '7.0']
        assert where(r, 'EKET') == "EBELN EQ '4500022887' AND EBELP EQ '00010'"
    }

    @ParameterizedTest(name = 'delivery window for EINDT {0}: {1} to {2}')
    @CsvSource(['20261127,2026-11-22T00:00:00Z,2026-11-28T00:00:00Z',   // Friday (plan-01)
                '20261129,2026-11-29T00:00:00Z,2026-12-05T00:00:00Z',   // Sunday: the window starts that day
                '20261128,2026-11-22T00:00:00Z,2026-11-28T00:00:00Z',   // Saturday: the last day of its window
                '20261231,2026-12-27T00:00:00Z,2027-01-02T00:00:00Z'])  // over the year end
    void window(String eindt, String start, String end) {
        def t = SapTables.of(PLAN_01)
        t.tables.EKET = ["4500022887|00010|0001|${eindt}|        5.000|        0.000".toString()]
        def r = PlanFlows.build('4500022887', [tables: t])
        assert r.message.getProperty('startTime') == start && r.message.getProperty('endTime') == end
    }

    @Test
    @DisplayName('Several schedule lines: the earliest EINDT sets the dates')
    void earliestScheduleLine() {
        def t = SapTables.of(PLAN_01)
        t.tables.EKET = ['4500022887|00010|0001|20261204|        3.000|        0.000',
                         '4500022887|00010|0002|20261127|        2.000|        0.000']
        def r = PlanFlows.build('4500022887', [tables: t])
        assert r.message.getProperty('eindt') == '20261127'
    }

    @Test
    @DisplayName('ADRC with blank name, city and region: plant name and {{defaultRegion}} (HE) are used; no house number keeps the street')
    void addressFallbacks() {
        def t = SapTables.of(PLAN_01)
        t.tables.ADRC = ['0000099001| |Hauptstrasse| | |60311| |DE ']
        def r = PlanFlows.build('4500022887', [tables: t])
        def lf = new groovy.xml.XmlSlurper().parseText(response(r).idocXml).IDOC.E1EDKA1.find { it.PARVW.text() == 'LF' }
        assert lf.NAME1.text() == 'Frankfurt' && lf.ORT01.text() == 'Frankfurt' : 'T001W NAME1'
        assert lf.STRAS.text() == 'Hauptstrasse' && lf.REGIO.text() == 'HE' && lf.PSTLZ.text() == '60311'
    }

    @Test
    @DisplayName('Receiving plant with no customer number: WE PARTN blank (SubmitInboundPlan refuses it: no ship-to customer)')
    void noKunnr() {
        def t = SapTables.of(PLAN_01)
        t.tables.T001W_RECEIVING = ['1200|          ']
        def r = PlanFlows.build('4500022887', [tables: t])
        assert r.outcome == 'qualifies'
        assert response(r).idocXml.contains('<PARVW>WE</PARVW><PARTN></PARTN>')
    }
}
