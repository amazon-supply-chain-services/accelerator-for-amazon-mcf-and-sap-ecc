/*
 * Flow 2 — BuildInboundShipmentIDoc (copied unchanged from BuildInboundPlanIDoc)
 * Parse ADRC (fixed-width) into the origin address, with fallbacks.
 * Source: design Appendix A.6. NAME1/CITY1 fall back to T001W plant name; REGION -> {{defaultRegion}}.
 * Gotchas: BAPI_ADDRESSORG_GETDETAIL fails AM 164 (bypassed); TELF1 not on T001W; ADR6 not called.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def plantName    = message.getProperty('plantName') ?: ''
    def defaultRegion = (message.getProperty('defaultRegion') ?: 'HE').toString()  // {{defaultRegion}}
    xml.DATA.item.each { item ->
        // WA is pipe-delimited (builder set <DELIMITER>|</DELIMITER>), field order from buildAdrc:
        // 0 ADDRNUMBER | 1 NAME1 | 2 STREET | 3 HOUSE_NUM1 | 4 CITY1 | 5 POST_CODE1 | 6 REGION | 7 COUNTRY
        def f = item.WA.text().split('\\|', -1)   // -1 keeps trailing empty fields
        def get = { int idx -> (idx < f.size() ? f[idx] : '').trim() }
        def name1    = get(1)
        def street   = get(2)
        def houseNum = get(3)
        def city1    = get(4)
        def postCode = get(5)
        def region   = get(6)
        def country  = get(7)
        message.setProperty('addr_name',    name1.isEmpty()    ? plantName : name1)
        message.setProperty('addr_street',  houseNum.isEmpty() ? street : "${street} ${houseNum}".trim())
        message.setProperty('addr_city',    city1.isEmpty()    ? plantName : city1)
        message.setProperty('addr_zip',     postCode)
        message.setProperty('addr_region',  region.isEmpty()   ? defaultRegion : region)
        message.setProperty('addr_country', country)
        message.setProperty('addr_phone',   '')
    }
    return message
}
