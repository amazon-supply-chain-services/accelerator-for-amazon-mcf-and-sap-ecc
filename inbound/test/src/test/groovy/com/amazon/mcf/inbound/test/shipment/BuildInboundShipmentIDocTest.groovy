package com.amazon.mcf.inbound.test.shipment

import groovy.json.JsonSlurper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * Flow 2 BuildInboundShipmentIDoc, one delivery per run: the SAP reads in (ShipmentSapTables stand-in), the Build response out
 * ({vbeln, qualifies, reason, idocXml}). The SAP data is synth, worked back from the recorded Build IDocs; the expected IDoc
 * (shipment-01) and the whole expected response (shipment-01b) are recorded. CREDAT and CRETIM are the run time and are masked.
 * Build is read-only: no SAP write, no DLQ, no email.
 */
class BuildInboundShipmentIDocTest {

    static final String S01 = 'shipment/build/synth_shipment-01_sap_tables.json'
    static final String S01B = 'shipment/build/synth_shipment-01b_sap_tables.json'
    static final String S03 = 'shipment/build/synth_shipment-03_sap_tables.json'

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static Map response(r) { (Map) new JsonSlurper().parseText(r.message.getBody(String)) }

    static String runTime(String idoc) {
        idoc.replaceAll(/<CREDAT>\d{8}<\/CREDAT>/, '<CREDAT>#</CREDAT>').replaceAll(/<CRETIM>\d{6}<\/CRETIM>/, '<CRETIM>#</CRETIM>').trim()
    }

    static String where(r, String table) { (r.sapReads.find { it.table == table }.request =~ /<TEXT>([^<]*)<\/TEXT>/).collect { it[1] }.join(' ') }

    static def idoc(r) { new groovy.xml.XmlSlurper().parseText(response(r).idocXml).IDOC }

    static def build(String vbeln, Closure change = {}) {
        def t = ShipmentSapTables.of([('0080018971'): S01B, ('0080018974'): S03].get(vbeln, S01))
        change(t.tables)
        ShipmentFlows.build(vbeln, [tables: t])
    }

    // ------------------------------------------------------------------------------------------------ recorded

    @Test
    @DisplayName('shipment-01-create (Build step): qualifies; the IDoc equals the recorded one; each read asks for the right keys')
    void shipment01() {
        def r = build('0080018970')
        assert r.outcome == 'qualifies'
        assert runTime(response(r).idocXml) == runTime(expected('shipment/build/actual_shipment-01_delivery_idoc.xml'))
        assert r.sapReads*.table == ['TEXTS_DELIVERY', 'GETLIST', 'EKPO', 'TEXTS_PLAN', 'VEKP', 'VTTK', 'LFA1', 'VEPO', 'T001W', 'ADRC']
        assert r.sapReads[0].request.contains('<TDOBJECT>VBBK</TDOBJECT><TDNAME>0080018970</TDNAME><TDID>0001</TDID>')
        assert r.sapReads[1].request.contains('<DELIV_NUMB_LOW>0080018970</DELIV_NUMB_LOW>')
        assert where(r, 'EKPO') == "EBELN EQ '4500022887' AND EBELP EQ '00010'" : 'EBELP = the last 5 digits of VGPOS 000010'
        assert r.sapReads[3].request.contains('<TDOBJECT>EKKO</TDOBJECT><TDNAME>4500022887</TDNAME><TDID>F01</TDID>')
        assert where(r, 'VEKP') == "VPOBJKEY EQ '0080018970'"
        assert where(r, 'VTTK') == "TKNUM EQ '0000001482'"
        assert where(r, 'LFA1') == "LIFNR EQ 'CEP-CR-02'"
        assert where(r, 'VEPO') == "VENUM EQ '0000003952'"
        assert where(r, 'T001W') == "WERKS EQ '1300'"
        assert where(r, 'ADRC') == "ADDRNUMBER EQ '0000099001'"
    }

    @Test
    @DisplayName('shipment-04 (real SAP responses, delivery 0080018975 on STO 4500022901): Build asks for the fields and keys SAP echoed, and builds the IDoc recorded for the same data on delivery 0080018974')
    void shipment04() {
        def r = ShipmentFlows.build('0080018975', [tables: ShipmentSapTables.recorded04()])
        assert r.outcome == 'qualifies'
        // the requests: SAP echoes the requested fields (FIELDS) and the where clause (OPTIONS) in each RFC_READ_TABLE response
        r.sapReads.findAll { it.table in ['EKPO', 'VEKP', 'VTTK', 'LFA1', 'VEPO', 'T001W', 'ADRC'] }.each { c ->
            def recorded = new groovy.xml.XmlSlurper().parseText(ShipmentSapTables.recorded04().respond(c.table, c.request))
            def asked = new groovy.xml.XmlSlurper().parseText(c.request)
            assert asked.FIELDS.item*.FIELDNAME*.text() == recorded.FIELDS.item*.FIELDNAME*.text() : "${c.table}: fields"
            assert asked.OPTIONS.item*.TEXT*.text() == recorded.OPTIONS.item*.TEXT*.text() : "${c.table}: where clause"
        }
        def getList = new groovy.xml.XmlSlurper().parseText(ShipmentSapTables.recorded04().respond('GETLIST', ''))
        assert getList.IT_VBELN.item.DELIV_NUMB_LOW.text() == '0080018975' : 'BAPI_DELIVERY_GETLIST echoes the delivery number asked for'
        // what the real data shows
        assert r.message.getProperty('huposSource') == 'DELIVERY_ITEMS' : 'VEPO has no rows: the delivery items go into the single carton'
        assert (new JsonSlurper().parseText(r.message.getProperty('husJson'))[0].meabm) == 'CM' : 'VEKP MEABM is blank: defaultDimUnit'
        assert r.message.getProperty('scacd') == 'UPSN' && r.message.getProperty('carrierName') == 'UPS' : 'LFA1 SCACD is blank: scacMap by name'
        assert r.message.getProperty('planId') == '9c6f2d5e-951a-40b2-8409-2f5a815c3d27' && r.message.getProperty('action') == ''
        // the IDoc: delivery 0080018974 (recorded) differs only in its numbers
        def swapped = new JsonSlurper().parseText(expected('shipment/build/actual_shipment-03_build_response.json')).idocXml
            .replace('0080018974', '0080018975').replace('0000001494', '0000001495').replace('4500022899', '4500022901')
            .replace('0a658a6f-a8d5-47e0-9d55-70391fe99ba9', '9c6f2d5e-951a-40b2-8409-2f5a815c3d27')
            .replace('0000003973', '0000003974').replace('00513005670000006717', '00513005670000006724').replace('1223344443310001', '32312331231422001')
        assert runTime(response(r).idocXml) == runTime(swapped)
    }

    @Test
    @DisplayName('shipment-03 (TestBuildInboundShipment, new delivery 0080018974 on STO 4500022899): the request goes through the test entry flow; the whole Build response equals the recorded one')
    void shipment03() {
        def m = message('{"vbeln":"0080018974"}')
        run('shipment', 'testbuild', '01_BuildTestRequest.groovy', 'processData', m)
        assert m.getBody(String) == '{"vbeln":"0080018974","source":"TEST"}'
        def r = build('0080018974')
        def recorded = new JsonSlurper().parseText(expected('shipment/build/actual_shipment-03_build_response.json'))
        def got = response(r)
        assert got.subMap(['vbeln', 'qualifies', 'reason']) == recorded.subMap(['vbeln', 'qualifies', 'reason'])
        assert runTime(got.idocXml) == runTime(recorded.idocXml)
        assert where(r, 'EKPO') == "EBELN EQ '4500022899' AND EBELP EQ '00010'" && where(r, 'VTTK') == "TKNUM EQ '0000001494'"
    }

    @Test
    @DisplayName('shipment-01b (TestBuildInboundShipment, pasted run): the whole Build response equals the recorded one')
    void shipment01b() {
        def r = build('0080018971')
        def recorded = new JsonSlurper().parseText(expected('shipment/build/actual_shipment-01b_build_response.json'))
        def got = response(r)
        assert got.subMap(['vbeln', 'qualifies', 'reason']) == recorded.subMap(['vbeln', 'qualifies', 'reason'])
        assert runTime(got.idocXml) == runTime(recorded.idocXml)
    }

    // ------------------------------------------------------------------------------------------------ not qualified (synth)

    @ParameterizedTest(name = 'not qualified: {0}')
    @CsvSource(value = [
        'SHIPMENT_EXISTS|0001 blank, 0003 set|1',
        'ALREADY_IN_PROGRESS|0001 IN_PROGRESS|1',
        'ALREADY_COMPLETE|0001 COMPLETE|1',
        'ALREADY_FAILURE|0001 FAILURE|1',
        'DELIVERY_NOT_FOUND|GETLIST empty|3',
        'PLANT_NOT_IN_SCOPE|EKPO receiving plant 1400|3',
        'NO_CONFIRMED_PLAN|F01 IN_PROGRESS|4',
        'NO_CONFIRMED_PLAN|F02 blank|4',
        'NO_HANDLING_UNITS|VEKP empty|5',
        'HUS_NOT_PACKED|VEPO empty, two cartons|8'], delimiter = '|')
    void notQualified(String reason, String state, int reads) {
        def r = build('0080018970') { t ->
            switch (state) {
                case '0001 blank, 0003 set': t.TEXTS_DELIVERY['0003'] = 'a60285a7-a09e-44e9-95a6-0b57bc90c84e'; break
                case '0001 IN_PROGRESS': t.TEXTS_DELIVERY['0001'] = 'IN_PROGRESS'; break
                case '0001 COMPLETE': t.TEXTS_DELIVERY['0001'] = 'COMPLETE'; break
                case '0001 FAILURE': t.TEXTS_DELIVERY['0001'] = 'FAILURE'; break
                case 'GETLIST empty': t.GETLIST = [header: [], items: [], flow: []]; t.EKPO = []; break
                case 'EKPO receiving plant 1400': t.EKPO = ['4500022887|00010|1400|TG60              |        5.000']; break
                case 'F01 IN_PROGRESS': t.TEXTS_PLAN.F01 = 'IN_PROGRESS'; break
                case 'F02 blank': t.TEXTS_PLAN.F02 = ''; break
                case 'VEKP empty': t.VEKP = []; break
                case 'VEPO empty, two cartons':
                    t.VEPO = []
                    t.VEKP << '0000003953|00513005670000006602|          2.000|KG |         40.000|         40.000|         40.000|CM |          '
                    break
            }
        }
        assert response(r) == [vbeln: '0080018970', qualifies: false, reason: reason, idocXml: '']
        assert r.sapReads.size() == reads : "reads ${r.sapReads*.table}"
        assert r.sapWrites.isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ content rules (synth)

    @Test
    @DisplayName('shipment-reprocess at Build: 0001 = REPROCESS with 0003 qualifies; ACT and SID go into E1EDL44')
    void reprocess() {
        def r = build('0080018970') { t -> t.TEXTS_DELIVERY = ['0001': 'REPROCESS', '0003': 'a60285a7-a09e-44e9-95a6-0b57bc90c84e'] }
        def l44 = idoc(r).E1EDL44.collectEntries { [(it.QUALF.text()): it.BELNR.text()] }
        assert l44 == [PID: '6f2f0f70-ea23-4d21-8431-bc01a9811ee0', ACT: 'REPROCESS', SID: 'a60285a7-a09e-44e9-95a6-0b57bc90c84e']
    }

    @Test
    @DisplayName('One carton and no VEPO rows: the delivery items are put in that carton (huposSource DELIVERY_ITEMS)')
    void oneCartonNoVepo() {
        def r = build('0080018970') { t -> t.VEPO = [] }
        assert r.outcome == 'qualifies' && r.message.getProperty('huposSource') == 'DELIVERY_ITEMS'
        def u = idoc(r).E1EDL26
        assert u.VENUM.text() == '0000003952' && u.MATNR.text() == 'TG60' && u.VEMNG.text() == '5.000' && u.VEMEH.text() == 'ST'
    }

    @Test
    @DisplayName('Packing items (PSTYV HUPM) are not delivery lines')
    void packingItems() {
        def r = build('0080018970') { t ->
            t.GETLIST.items << [VBELN: '0080018970', POSNR: '900001', MATNR: 'BOX', LFIMG: '1.000', MEINS: 'ST', WERKS: '1300', VGBEL: '', VGPOS: '', PSTYV: 'HUPM']
        }
        assert idoc(r).E1EDL28*.MATNR*.text() == ['TG60']
    }

    @Test
    @DisplayName('No shipment document (no doc flow row): no TKNUM, no E1EDL41 15, VTTK and LFA1 return nothing; the IDoc still builds')
    void noShipmentDocument() {
        def r = build('0080018970') { t -> t.GETLIST.flow = []; t.VTTK = []; t.LFA1 = [] }
        def d = idoc(r)
        assert r.outcome == 'qualifies' && d.E1EDL20.TKNUM.text() == ''
        assert d.E1EDL41.collect { it.QUALF.text() } == ['02']
        assert d.E1EDL37.SCACD.text() == '' && where(r, 'VTTK') == "TKNUM EQ ''"
    }

    @Test
    @DisplayName('Carrier without SCAC in LFA1: scacMap by carrier name (UPS -> UPSN)')
    void scacFromName() {
        def r = build('0080018970') { t -> t.LFA1 = ['CEP-CR-02 |UPS                                |    '] }
        assert idoc(r).E1EDL37.SCACD.text() == 'UPSN'
    }

    @Test
    @DisplayName('HU without a dimension unit (MEABM blank): {{defaultDimUnit}} (CM) is used')
    void defaultDimUnit() {
        def r = build('0080018970') { t -> t.VEKP = [t.VEKP[0].replace('|CM |', '|   |')] }
        assert idoc(r).E1EDL25.MEABM.text() == 'CM'
    }

    @Test
    @DisplayName('VSBED with no entry in shipModeMap: the run fails (Error End)')
    void unknownShippingCondition() {
        def e = null
        try { build('0080018970') { t -> t.GETLIST.header[0].VSBED = '09' } } catch (Throwable x) { e = x }
        assert e?.message == "BuildInboundShipmentIDoc 0080018970: VSBED '09' has no entry in shipModeMap"
    }

    @Test
    @DisplayName('shipment-ltl-pallet: VSBED 03 (LESS_THAN_TRUCK_LOAD) with a carton on a pallet; the parent is a PALLET, the carton keeps UEVEL')
    void palletLtl() {
        def r = build('0080018970') { t ->
            t.GETLIST.header[0].VSBED = '03'
            t.VEKP = ['0000003952|00513005670000006601|          3.000|KG |         50.000|         50.000|         50.000|CM |0000003960',
                      '0000003960|00513005670000006609|         25.000|KG |        120.000|        100.000|        150.000|CM |          ']
        }
        def d = idoc(r)
        assert d.E1EDL20.SHIPMODE.text() == 'LESS_THAN_TRUCK_LOAD'
        def hus = d.E1EDL25.collectEntries { [(it.VENUM.text()): [it.HUTYP.text(), it.UEVEL.text()]] }
        assert hus == ['0000003952': ['CARTON', '0000003960'], '0000003960': ['PALLET', '']]
        assert where(r, 'VEPO') == "VENUM EQ '0000003952' OR VENUM EQ '0000003960'"
    }

    @Test
    @DisplayName('Small parcel with nested HUs: UEVEL is not passed on and nothing is a PALLET')
    void smallParcelNested() {
        def r = build('0080018970') { t ->
            t.VEKP = ['0000003952|00513005670000006601|          3.000|KG |         50.000|         50.000|         50.000|CM |0000003960',
                      '0000003960|00513005670000006609|         25.000|KG |        120.000|        100.000|        150.000|CM |          ']
        }
        assert idoc(r).E1EDL25.collect { [it.HUTYP.text(), it.UEVEL.text()] } == [['CARTON', ''], ['CARTON', '']]
    }
}
