/*
 * Flow 2 — BuildInboundPlanIDoc
 * Parse the EKKO header row (RFC_READ_TABLE, pipe-delimited) and set the header properties the
 * IDoc builder needs: bsart, aedat, ekorg, reswk. Field order from buildEkko (proven structure):
 *   0 EBELN | 1 BSART | 2 AEDAT | 3 EKORG | 4 RESWK | 5 LOEKZ
 * Runs immediately after the EKKO Request-Reply (RFC receiver). Entry function: processData.
 * Read-only. If EKKO returns no row, properties are left unset and 07_BuildIdocXml uses defaults.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    xml.DATA.item.each { item ->
        def f = item.WA.text().split('\\|', -1)   // -1 keeps trailing empty fields
        def get = { int idx -> (idx < f.size() ? f[idx] : '').trim() }
        def bsart = get(1); def aedat = get(2); def ekorg = get(3); def reswk = get(4)
        if (bsart) message.setProperty('bsart', bsart)
        if (aedat) { message.setProperty('aedat', aedat) }
        if (ekorg) message.setProperty('ekorg', ekorg)
        if (reswk) message.setProperty('reswk', reswk)
    }
    return message
}
