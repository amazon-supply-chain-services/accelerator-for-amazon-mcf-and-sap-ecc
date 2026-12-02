/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Parse VEKP handling units (design Appendix A.5). One row per HU:
 *   0 VENUM | 1 EXIDV | 2 BRGEW | 3 GEWEI | 4 LAENG | 5 BREIT | 6 HOEHE | 7 MEABM | 8 UEVEL
 * MEABM blank -> {{defaultDimUnit}}. Sets husJson and venumList (comma list for the VEPO read).
 * No HU -> qualifies='false', reason NO_HANDLING_UNITS (the delivery is not packed yet).
 * Pallet/carton classification needs the ship mode and is done in 12_BuildIdocXml.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import groovy.json.JsonOutput

def Message processData(Message message) {
    def defDim = (message.getProperty('defaultDimUnit') ?: 'CM').toString().trim()
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def hus = []
    xml.DATA.item.each { item ->
        def f = item.WA.text().split('\\|', -1)
        def g = { int i -> (i < f.size() ? f[i] : '').trim() }
        if (g(0)) {
            hus << [ venum: g(0), exidv: g(1), brgew: g(2), gewei: g(3), laeng: g(4), breit: g(5),
                     hoehe: g(6), meabm: g(7) ?: defDim, uevel: g(8) ]
        }
    }
    message.setProperty('husJson', JsonOutput.toJson(hus))
    message.setProperty('venumList', hus.collect { it.venum }.join(','))
    if (hus.isEmpty()) {
        message.setProperty('qualifies', 'false')
        message.setProperty('reason', 'NO_HANDLING_UNITS')
    }
    return message
}
