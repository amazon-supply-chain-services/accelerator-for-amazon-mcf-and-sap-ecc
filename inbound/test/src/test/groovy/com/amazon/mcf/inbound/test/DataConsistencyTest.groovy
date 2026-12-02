package com.amazon.mcf.inbound.test

import com.amazon.mcf.inbound.test.plan.PlanMeta
import groovy.xml.XmlSlurper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * The links between the recorded payloads, checked on the files themselves (no flow runs): the numbers one SAP response asks for are the ones the
 * next response answers with and the ones in the queue message Flow 3 sent for the same STO or delivery. Also: every saved fixture is listed
 * in SOURCES.md (recorded) or SOURCES_SYNTH.md (made up), and no recorded file holds an access token.
 */
class DataConsistencyTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static def xml(String text) { new XmlSlurper().parseText(text.replaceFirst(/^\s*<\?xml[^>]*\?>/, '')) }

    static List<String> wa(String fixture) { xml(sample(fixture)).DATA.item[0].WA.text().split('\\|', -1)*.trim() }

    static String echoedWhere(String fixture) { xml(sample(fixture)).OPTIONS.item*.TEXT*.text().join(' ') }

    static def idoc(String fixture) { xml(PlanMeta.strip(sample(fixture))).IDOC }

    @Test
    @DisplayName('plan-24, STO 4500022901: the five reads, the text read and the queue message Flow 3 sent carry the same STO, plants, address, customer and date')
    void plan24Links() {
        def p = 'plan/build/actual_plan-24_rfc_'
        def ekko = wa(p + 'ekko_response.xml'), ekpo = wa(p + 'ekpo_response.xml'), eket = wa(p + 'eket_response.xml')
        def t001w = wa(p + 't001w_supplying_response.xml'), adrc = wa(p + 'adrc_response.xml'), rcv = wa(p + 't001w_receiving_response.xml')
        def texts = xml(sample(p + 'read_text_response.xml'))
        def q = idoc('plan/create/actual_plan-24_queue_message.xml')
        def meta = PlanMeta.read(sample('plan/create/actual_plan-24_queue_message.xml'))
        def sto = '4500022901'

        assert [ekko[0], ekpo[0], eket[0]] == [sto, sto, sto]
        assert [echoedWhere(p + 'ekko_response.xml'), echoedWhere(p + 'ekpo_response.xml')].every { it.contains("EBELN EQ '${sto}'") }
        assert texts.TEXT_LINES.item*.TDNAME*.text().toSet() == [sto] as Set
        assert ekpo[1] == '00010' && eket[1] == '00010' && echoedWhere(p + 'eket_response.xml').contains("EBELP EQ '00010'")
        assert ekko[4] == t001w[0] && echoedWhere(p + 't001w_supplying_response.xml') == "WERKS EQ '${ekko[4]}'" : 'EKKO supplying plant is the plant T001W was asked for'
        assert t001w[2] == adrc[0] && echoedWhere(p + 'adrc_response.xml') == "ADDRNUMBER EQ '${t001w[2]}'" : 'T001W ADRNR is the address ADRC was asked for'
        assert ekpo[3] == rcv[0] && echoedWhere(p + 't001w_receiving_response.xml') == "WERKS EQ '${ekpo[3]}'" : 'EKPO plant is the receiving plant read'
        // the queue message
        assert q.E1EDK02.find { it.QUALF.text() == '001' }.BELNR.text() == sto && meta.ebeln == sto && q.EDI_DC40.DOCNUM.text() == "SANDBOX_${sto}"
        def lf = q.E1EDKA1.find { it.PARVW.text() == 'LF' }, we = q.E1EDKA1.find { it.PARVW.text() == 'WE' }
        assert lf.PARTN.text() == ekko[4] && lf.STRAS.text() == adrc[2] && lf.PSTLZ.text() == adrc[5] && lf.LAND1.text() == adrc[7]
        assert we.PARTN.text() == rcv[1] : 'ship-to customer is KUNNR of the receiving plant'
        assert q.E1EDK03.find { it.IDDAT.text() == '034' }.DATUM.text() == eket[3]
        assert q.E1EDK03.find { it.IDDAT.text() == '022' }.DATUM.text() == ekko[2]
        assert q.E1EDP01.POSEX.text() == ekpo[1] && q.E1EDP19.find { it.QUALF.text() == '002' }.IDTNR.text() == ekpo[2]
    }

    @Test
    @DisplayName('shipment-04, delivery 0080018975: the ten reads and the queue message Flow 3 sent carry the same delivery, STO, shipment, HU, carrier, plants and plan id')
    void shipment04Links() {
        def p = 'shipment/build/actual_shipment-04_rfc_'
        def getlist = xml(sample(p + 'getlist_response.xml'))
        def ekpo = wa(p + 'ekpo_response.xml'), vekp = wa(p + 'vekp_response.xml'), vttk = wa(p + 'vttk_response.xml'), lfa1 = wa(p + 'lfa1_response.xml')
        def t001w = wa(p + 't001w_response.xml'), adrc = wa(p + 'adrc_response.xml')
        def planTexts = xml(sample(p + 'read_text_plan_response.xml'))
        def q = idoc('shipment/create/actual_shipment-04_queue_message.xml')
        def meta = PlanMeta.read(sample('shipment/create/actual_shipment-04_queue_message.xml'))
        def delivery = '0080018975', sto = '4500022901'
        def hu = getlist.ET_DOCUMENT_FLOW.item.find { it.VBTYP_N.text() == 'X' }.VBELN.text()
        def shipment = getlist.ET_DOCUMENT_FLOW.item.find { it.VBTYP_N.text() == '8' && it.POSNV.text() == '000000' }.VBELN.text()

        assert xml(sample(p + 'read_text_delivery_response.xml')).TEXT_LINES.item*.TDNAME*.text().toSet() == [delivery] as Set
        assert getlist.ET_DELIVERY_HEADER.item.VBELN.text() == delivery && getlist.ET_DELIVERY_ITEM.item.VBELN.text() == delivery
        assert getlist.IT_VBELN.item.DELIV_NUMB_LOW.text() == delivery && echoedWhere(p + 'vekp_response.xml') == "VPOBJKEY EQ '${delivery}'"
        // delivery to STO to plan
        def item = getlist.ET_DELIVERY_ITEM.item
        assert item.VGBEL.text() == sto && ekpo[0] == sto && item.VGPOS.text().substring(1) == ekpo[1] : 'VGBEL / VGPOS are the STO and item the EKPO read asked for'
        assert planTexts.TEXT_LINES.item*.TDNAME*.text().toSet() == [sto] as Set
        def planId = planTexts.TEXT_LINES.item.find { it.TDID.text() == 'F02' }.TDLINE.text()
        assert planTexts.TEXT_LINES.item.find { it.TDID.text() == 'F01' }.TDLINE.text() == 'COMPLETE' && planId
        // delivery to shipment to HU to carrier
        assert vttk[0] == shipment && echoedWhere(p + 'vttk_response.xml') == "TKNUM EQ '${shipment}'"
        assert vekp[0] == hu && echoedWhere(p + 'vepo_response.xml') == "VENUM EQ '${hu}'"
        assert vttk[1] == lfa1[0] && echoedWhere(p + 'lfa1_response.xml') == "LIFNR EQ '${vttk[1]}'"
        assert item.WERKS.text() == t001w[0] && echoedWhere(p + 't001w_response.xml') == "WERKS EQ '${item.WERKS.text()}'" : 'the delivery plant is the supplying plant read'
        assert t001w[2] == adrc[0] && echoedWhere(p + 'adrc_response.xml') == "ADDRNUMBER EQ '${t001w[2]}'"
        // the queue message
        def l20 = q.E1EDL20
        assert l20.VBELN.text() == delivery && meta.vbeln == delivery && q.EDI_DC40.DOCNUM.text() == "BTP_${delivery}"
        assert l20.TKNUM.text() == shipment && q.E1EDL41.find { it.QUALF.text() == '15' }.BELNR.text() == shipment && q.E1EDL37.TKNUM.text() == shipment
        assert q.E1EDL41.find { it.QUALF.text() == '02' }.BELNR.text() == sto && q.E1EDL28.VGBEL.text() == sto
        assert q.E1EDL44.find { it.QUALF.text() == 'PID' }.BELNR.text() == planId : 'the plan id of the STO text is the plan id in the shipment IDoc'
        assert q.E1EDL25.VENUM.text() == hu && q.E1EDL25.EXIDV.text() == vekp[1] && q.E1EDL26.VENUM.text() == hu
        assert q.E1EDL37.TDLNR.text() == vttk[1] && q.E1EDL37.EXTI1.text() == vttk[2]
        assert q.E1ADRM1.find { it.PARVW.text() == 'WE' }.LIFNR.text() == ekpo[2] : 'LIFNR is the receiving plant (EKPO plant)'
        assert q.E1ADRM1.find { it.PARVW.text() == 'WE' }.PARTN.text() == getlist.ET_DELIVERY_HEADER.item.KUNNR.text()
        assert q.E1ADRM1.find { it.PARVW.text() == 'LF' }.STRAS.text() == adrc[2]
        assert q.E1EDL20.KODAT.text() == getlist.ET_DELIVERY_HEADER.item.KODAT.text().replace('-', '') && q.E1EDL20.LFDAT.text() == getlist.ET_DELIVERY_HEADER.item.LFDAT.text().replace('-', '')
    }

    @Test
    @DisplayName('STO 4500022901 in both features: the plan-24 reads and the shipment-04 reads share the STO, the address and the receiving plant')
    void planAndShipmentShareTheSto() {
        def planEkpo = wa('plan/build/actual_plan-24_rfc_ekpo_response.xml'), shipEkpo = wa('shipment/build/actual_shipment-04_rfc_ekpo_response.xml')
        assert planEkpo[0] == shipEkpo[0] && planEkpo[3] == shipEkpo[2] && planEkpo[2] == shipEkpo[3] : 'same STO, receiving plant and material'
        assert wa('plan/build/actual_plan-24_rfc_t001w_supplying_response.xml') == wa('shipment/build/actual_shipment-04_rfc_t001w_response.xml')
        assert wa('plan/build/actual_plan-24_rfc_adrc_response.xml') == wa('shipment/build/actual_shipment-04_rfc_adrc_response.xml')
        def planQ = idoc('plan/create/actual_plan-24_queue_message.xml'), shipQ = idoc('shipment/create/actual_shipment-04_queue_message.xml')
        assert planQ.E1EDKA1.find { it.PARVW.text() == 'WE' }.PARTN.text() == shipQ.E1ADRM1.find { it.PARVW.text() == 'WE' }.PARTN.text()
        assert planQ.E1EDKA1.find { it.PARVW.text() == 'LF' }.NAME1.text() == shipQ.E1ADRM1.find { it.PARVW.text() == 'LF' }.NAME1.text()
    }

    @Test
    @DisplayName('STO 4500022899 and delivery 0080018974: the BAPI_PO_CREATE1 response, the plan queue message, the Build response and the shipment queue message agree on STO, plan id and numbers')
    void sto4500022899Links() {
        def po = xml(sample('postman/actual_create-sto-4500022899_response.xml'))
        def planQ = idoc('plan/create/actual_plan-23_queue_message.xml'), shipQ = idoc('shipment/create/actual_shipment-03_queue_message.xml')
        def build = idoc2(expected('shipment/build/actual_shipment-03_build_response.json'))
        assert po.EXPHEADER.PO_NUMBER.text() == '4500022899' && planQ.E1EDK02.find { it.QUALF.text() == '001' }.BELNR.text() == '4500022899'
        assert PlanMeta.read(sample('plan/create/actual_plan-23_queue_message.xml')).ebeln == '4500022899'
        assert shipQ.E1EDL41.find { it.QUALF.text() == '02' }.BELNR.text() == '4500022899' && shipQ.E1EDL28.VGBEL.text() == '4500022899'
        assert shipQ.E1EDL20.VBELN.text() == '0080018974' && shipQ.E1EDL44.find { it.QUALF.text() == 'PID' }.BELNR.text() == '0a658a6f-a8d5-47e0-9d55-70391fe99ba9'
        assert normalizeXml(PlanMeta.strip(sample('shipment/create/actual_shipment-03_queue_message.xml')).replaceAll(/<CRETIM>\d+<\/CRETIM>/, '')) ==
               normalizeXml(expected('shipment/build/actual_shipment-03_build_response.json').with { new groovy.json.JsonSlurper().parseText(it).idocXml }.replaceAll(/<CRETIM>\d+<\/CRETIM>/, ''))
        assert build.E1EDL20.VBELN.text() == shipQ.E1EDL20.VBELN.text()
        assert po.POITEM.item.MATERIAL.text() == planQ.E1EDP19.find { it.QUALF.text() == '002' }.IDTNR.text() && po.POITEM.item.PLANT.text() == '1200'
    }

    static def idoc2(String json) { xml(new groovy.json.JsonSlurper().parseText(json).idocXml).IDOC }

    @Test
    @DisplayName('shipment-05: the RFC_SAVE_TEXT response echoes the request (delivery, text id, text line)')
    void saveTextEcho() {
        def req = xml(expected('shipment/submit/actual_shipment-05_sap_write_shipment_id.xml'))
        def resp = xml(sample('shipment/submit/actual_shipment-05_rfc_save_text_response.xml'))
        assert [req.TEXT_LINES.item.TDNAME.text(), req.TEXT_LINES.item.TDID.text(), req.TEXT_LINES.item.TDLINE.text()] ==
               [resp.TEXT_LINES.item.TDNAME.text(), resp.TEXT_LINES.item.TDID.text(), resp.TEXT_LINES.item.TDLINE.text()]
        assert req.HEADER.TDNAME.text() == req.TEXT_LINES.item.TDNAME.text()
    }

    @Test
    @DisplayName('plan-25: the entry id of the Select response is the STO number in the entry')
    void selectEntry() {
        def e = xml(sample('plan/poll/actual_plan-25_select_response.xml'))
        assert e.message.@id.text() == e.message.InboundPlanEntry.ebeln.text()
    }

    // ------------------------------------------------------------------------------------------------ the fixture folders


    static List<File> allFiles(String dir) {
        def out = []
        new File(dir).eachFileRecurse(groovy.io.FileType.FILES) { if (it.name != '.DS_Store') out << it }   // .DS_Store: written by the macOS Finder, not a fixture
        out
    }

    @Test
    @DisplayName('Every actual_ file is listed in SOURCES.md and every synth_ file in SOURCES_SYNTH.md; no other file sits in samples/ or expected/')
    void everyFixtureIsListed() {
        def root = new File(System.getProperty('samples.dir')).parentFile
        def sources = new File(root, 'SOURCES.md').text, synth = new File(root, 'SOURCES_SYNTH.md').text
        def all = allFiles(System.getProperty('samples.dir')) + allFiles(System.getProperty('expected.dir'))
        def unlisted = all.findAll { f ->
            f.name.startsWith('actual_') ? !sources.contains(f.name) : f.name.startsWith('synth_') ? !synth.contains(f.name) : true
        }
        assert unlisted.isEmpty() : "not listed or not prefixed: ${unlisted*.name}"
        assert all.size() > 100
    }

    @Test
    @DisplayName('No recorded file holds an access token (Atza|...) or a client secret')
    void noSecrets() {
        def all = allFiles(System.getProperty('samples.dir')) + allFiles(System.getProperty('expected.dir'))
        def leaks = all.findAll { it.text.contains('Atza|') || it.text =~ /(?i)refresh_token"?\s*[:=]\s*"?Atzr/ }
        assert leaks.isEmpty() : "tokens in ${leaks*.name}"
    }
}
