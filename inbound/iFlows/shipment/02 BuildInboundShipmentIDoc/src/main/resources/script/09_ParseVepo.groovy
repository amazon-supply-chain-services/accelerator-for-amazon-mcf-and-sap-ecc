/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Parse VEPO, the units packed in each HU (design Appendix A.6):
 *   0 VENUM | 1 MATNR | 2 VEMNG | 3 VEMEH
 * Sample: 0000003914|TG60|1.000|ST
 * Rows with an empty MATNR are HU-in-HU entries and are skipped (nesting comes from VEKP UEVEL).
 *
 * VEPO returns no unit rows (HU created without packing the item):
 *   - exactly one carton  -> that carton holds every delivery item (itemsJson: MATNR, LFIMG, MEINS)
 *   - more than one carton -> qualifies='false', reason HUS_NOT_PACKED (contents per carton unknown)
 * A carton is an HU that is not the parent (UEVEL) of another HU.
 * Sets huposJson and huposSource (VEPO / DELIVERY_ITEMS).
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import groovy.json.JsonOutput
import groovy.json.JsonSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def hupos = []
    xml.DATA.item.each { item ->
        def f = item.WA.text().split('\\|', -1)
        def g = { int i -> (i < f.size() ? f[i] : '').trim() }
        if (g(0) && g(1)) hupos << [ venum: g(0), matnr: g(1), vemng: g(2), vemeh: g(3) ]
    }
    def source = 'VEPO'

    if (!hupos) {
        def js = new JsonSlurper()
        def hus     = js.parseText((message.getProperty('husJson') ?: '[]').toString())
        def items   = js.parseText((message.getProperty('itemsJson') ?: '[]').toString())
        def parents = hus.findAll { h -> h.uevel }.collect { h -> h.uevel } as Set
        def cartons = hus.findAll { h -> !parents.contains(h.venum) }
        if (cartons.size() == 1) {
            def venum = cartons[0].venum
            hupos = items.collect { li -> [ venum: venum, matnr: li.matnr, vemng: li.lfimg, vemeh: li.meins ] }
            source = 'DELIVERY_ITEMS'
        } else {
            message.setProperty('qualifies', 'false')
            message.setProperty('reason', 'HUS_NOT_PACKED')
        }
    }
    message.setProperty('huposJson', JsonOutput.toJson(hupos))
    message.setProperty('huposSource', source)
    return message
}
