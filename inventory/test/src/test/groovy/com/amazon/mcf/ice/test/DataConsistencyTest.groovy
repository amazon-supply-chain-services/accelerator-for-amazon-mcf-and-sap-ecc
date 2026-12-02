package com.amazon.mcf.ice.test

import groovy.json.JsonSlurper
import groovy.xml.XmlSlurper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

import static com.amazon.mcf.ice.test.TestSupport.*

/**
 * The links between the recorded payloads, checked on the files themselves (no flow runs): the ids and amounts one capture carries are the ones the next
 * capture answers with. Also: every saved fixture is listed in SOURCES.md (recorded) or SOURCES_SYNTH.md (made up), and no recorded file holds a secret.
 */
class DataConsistencyTest {

    @AfterEach
    void reportFixtures() { takeUsedFixtures().each { println "  fixture: ${it}" } }

    static def xml(String text) { new XmlSlurper().parseText(text.replaceFirst(/^\s*<\?xml[^>]*\?>/, '')) }

    static def tx(String path) { new JsonSlurper().parseText(sample(path)).data.InventoryLevelChangeTransaction }

    @Test
    @DisplayName('ice-01: the event, the BAPI request, the BAPI response and the mapping result carry the same ChangeId, EventId, SKU, plant, movement type and quantity; the material document of the response is the one the duplicate run names')
    void ice01Links() {
        def t = tx('ice/process/actual_ice-01_incoming_event.json'), item = t.Items[0]
        def req = xml(expected('ice/process/actual_ice-01_goods_movement_request.xml')), resp = xml(sample('ice/process/actual_ice-01_goods_movement_response.xml'))
        def i = req.GOODSMVT_ITEM.item, ri = resp.GOODSMVT_ITEM.item
        assert i.MATERIAL.text() == item.Product.Skus[0] && ri.MATERIAL.text() == item.Product.Skus[0]
        assert i.MOVE_TYPE.text() == ri.MOVE_TYPE.text() && i.PLANT.text() == ri.PLANT.text() && i.STGE_LOC.text() == ri.STGE_LOC.text()
        assert i.ENTRY_QNT.text() == item.Amount.Value.toString() && ri.ENTRY_QNT.text() == '1.000' && i.ENTRY_UOM.text() == ri.ENTRY_UOM.text()
        assert req.GOODSMVT_HEADER.DOC_DATE.text() == t.OccurredAt.substring(0, 10).replace('-', '')
        assert req.GOODSMVT_HEADER.REF_DOC_NO.text() == 'NPB3LMX7MK3H7NYUAXBM' && expected('ice/process/actual_ice-01_duplicate_check_attachment.txt').contains('NPB3LMX7MK3H7NYUAXBM')
        def mapping = expected('ice/process/actual_ice-01_mapping_result_attachment.txt')
        assert mapping.contains('ChangeId: ' + t.ChangeId) && mapping.contains('EventId=' + item.EventId) && mapping.contains('MOVE_TYPE=' + i.MOVE_TYPE.text()) && mapping.contains('MATERIAL=TG60')
        assert resp.MATERIALDOCUMENT.text() == '4900000121' && expected('ice/process/actual_ice-02_r3_last_error.txt').contains('material document 4900000121/2026')
        assert resp.RETURN.item.size() == 0
    }

    @Test
    @DisplayName('ice-02: the duplicate event is the same text as the ice-01 event; the dedup key, ChangeId and EventId in every recorded duplicate text (Last Error, causes, R2 message, attachment) are those of the event')
    void ice02Links() {
        assert sample('ice/process/actual_ice-01_incoming_event.json') == sample('ice/process/actual_ice-02_incoming_event.json')
        def t = tx('ice/process/actual_ice-02_incoming_event.json')
        ['ice/process/actual_ice-02_r3_last_error.txt', 'ice/process/actual_ice-02_r3_exception_cause.txt', 'ice/queue/actual_ice-02_r2_exception_message.txt', 'ice/queue/actual_ice-02_r2_exception_cause.txt'].each { f ->
            def text = expected(f)
            assert text.contains('dedup key NPB3LMX7MK3H7NYUAXBM, ChangeId ' + t.ChangeId + ', EventId ' + t.Items[0].EventId) : f
        }
        assert expected('ice/process/actual_ice-02_duplicate_check_attachment.txt').startsWith('Dedup key: NPB3LMX7MK3H7NYUAXBM')
        assert expected('ice/process/actual_ice-02_r3_stacktrace.txt') == expected('ice/queue/actual_ice-02_r2_stacktrace.txt')
    }

    @Test
    @DisplayName('ice-03 and ice-04: same ChangeId ...ad557 and EventId, hence the same dedup key TINQYNPU2WLF6IJFTFHC in every recorded attachment and in the BAPI request; they differ in TransactionType, SKU and plant answer')
    void ice03AndIce04Links() {
        def a = tx('ice/queue/actual_ice-03_r2_incoming_event.json'), b = tx('ice/process/actual_ice-04_incoming_event.json')
        assert a.ChangeId == b.ChangeId && a.Items[0].EventId == b.Items[0].EventId && a.ChangeId.endsWith('ad557')
        assert a.Items[0].TransactionType == 'FOUND123' && b.Items[0].TransactionType == 'FOUND' && a.Items[0].Product.Skus[0] == 'TG60' && b.Items[0].Product.Skus[0] == 'TG602'
        ['ice/process/actual_ice-03_duplicate_check_attachment.txt', 'ice/process/actual_ice-04_duplicate_check_attachment.txt'].each { assert expected(it).startsWith('Dedup key: TINQYNPU2WLF6IJFTFHC') }
        def req = xml(expected('ice/process/actual_ice-04_goods_movement_request.xml')), resp = xml(sample('ice/process/actual_ice-04_goods_movement_response_rejected.xml'))
        assert req.GOODSMVT_HEADER.REF_DOC_NO.text() == 'TINQYNPU2WLF6IJFTFHC' && req.GOODSMVT_ITEM.item.MATERIAL.text() == 'TG602'
        assert resp.GOODSMVT_ITEM.item.MATERIAL.text() == 'TG602' && resp.MATERIALDOCUMENT.text() == '' && resp.RETURN.item.size() == 1
        def row = resp.RETURN.item
        assert [row.TYPE.text(), row.ID.text(), row.NUMBER.text(), row.MESSAGE_V1.text(), row.MESSAGE_V2.text()] == ['E', 'M3', '351', 'TG602', '1200']
        assert req.GOODSMVT_ITEM.item.PLANT.text() == row.MESSAGE_V2.text()
        assert expected('ice/process/actual_ice-04_mapping_result_attachment.txt').contains('MATERIAL=TG602')
        assert expected('ice/process/actual_ice-03_mapping_result_attachment.txt').contains('key: FOUND123|FC_PROCESS|FC|DEFECTIVE|+')
    }

    @Test
    @DisplayName('the recorded requests of ice-01 and ice-04 differ only in the dedup key and the material (same header, same plant, storage location, movement type, quantity and unit)')
    void requestsDifferOnlyInKeyAndMaterial() {
        def a = expected('ice/process/actual_ice-01_goods_movement_request.xml'), b = expected('ice/process/actual_ice-04_goods_movement_request.xml')
        assert normalizeXml(a.replace('NPB3LMX7MK3H7NYUAXBM', 'KEY').replace('TG60', 'MAT')) == normalizeXml(b.replace('TINQYNPU2WLF6IJFTFHC', 'KEY').replace('TG602', 'MAT'))
    }

    @Test
    @DisplayName('the Monitor view\'s header names in the four recorded ICEDuplicateCheck attachments: the miss list is the hit list without SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt, and none of the five names checkDuplicate guessed appears')
    void headerLists() {
        def names = { String f -> (expected("ice/process/${f}_duplicate_check_attachment.txt") =~ /Headers after Data Store Get: \[(.*)\]/)[0][1].split(', ') as Set }
        def hit = names('actual_ice-02'), miss = names('actual_ice-01')
        assert hit - miss == ['SAP_DataStoreCreatedAt', 'SAP_DataStoreExpiresAt'] as Set && miss - hit == [] as Set
        assert names('actual_ice-03') == miss && names('actual_ice-04') == miss
        def guessed = ['SAP_DataStoreGeneratedEntryTimestamp', 'SAP_DataStoreEntryCreatedAt', 'SAP_DataStoreGetCreatedAt', 'SAP_DataStoreEntryExpireAt', 'CamelDataStoreCreatedAt'] as Set
        assert (hit + miss).intersect(guessed).isEmpty()
    }

    @Test
    @DisplayName('the derived fixtures follow the recorded ones: synth_ice-02_dedup_entry.json, the two-item, first-item-unmapped and no-SKU events keep the recorded ChangeId and EventId (except where the file says otherwise)')
    void synthFollowsActual() {
        def entry = new JsonSlurper().parseText(sample('ice/process/synth_ice-02_dedup_entry.json')), t = tx('ice/process/actual_ice-01_incoming_event.json')
        assert entry.changeId == t.ChangeId && entry.eventId == t.Items[0].EventId && entry.materialDocument == '4900000121'
        assert tx('ice/process/synth_ice-05_incoming_event_two_items.json').Items.size() == 2 && tx('ice/process/synth_ice-05_incoming_event_two_items.json').Items[0] == t.Items[0]
        assert tx('ice/process/synth_ice-06_incoming_event_first_item_unmapped.json').Items[1] == t.Items[0]
        assert tx('ice/process/synth_ice-07_incoming_event_no_sku.json').Items[0].Product.Skus == []
        ['ice/process/synth_ice-05_incoming_event_two_items.json', 'ice/process/synth_ice-06_incoming_event_first_item_unmapped.json', 'ice/process/synth_ice-07_incoming_event_no_sku.json'].each {
            assert tx(it).ChangeId == t.ChangeId : it
        }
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
        def unlisted = all.findAll { f -> f.name.startsWith('actual_') ? !sources.contains(f.name) : f.name.startsWith('synth_') ? !synth.contains(f.name) : true }
        assert unlisted.isEmpty() : "not listed or not prefixed: ${unlisted*.name}"
        assert all.size() == 30 : all.size()
    }

    @Test
    @DisplayName('No fixture holds an access token (Atza|...), a client secret or an email address')
    void noSecrets() {
        def all = allFiles(System.getProperty('samples.dir')) + allFiles(System.getProperty('expected.dir'))
        def leaks = all.findAll { it.text.contains('Atza|') || it.text =~ /(?i)refresh_token"?\s*[:=]\s*"?Atzr/ || it.text =~ /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/ }
        assert leaks.isEmpty() : "secrets or addresses in ${leaks*.name}"
    }
}
