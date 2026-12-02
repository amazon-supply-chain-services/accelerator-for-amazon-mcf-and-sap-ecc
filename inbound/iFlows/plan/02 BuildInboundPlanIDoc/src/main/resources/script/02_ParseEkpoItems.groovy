/*
 * Flow 2 — BuildInboundPlanIDoc
 * Parse EKPO RFC_READ_TABLE response into the multi-item itemList.
 * Source: design Appendix A.2. amazonSku = SAP material number (MATNR).
 * UoM map default is sandbox-observed; externalize via {{uomMap}}.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def itemList = []
    def uomMap = ['ST':'EACH','EA':'EACH','CA':'EACH','PR':'EACH','PC':'EACH']  // {{uomMap}} default; fallback EACH
    xml.DATA.item.each { item ->
        def fields = item.WA.text().trim().split('\\|')
        if (fields.size() >= 6) {
            def meins = fields[5].trim()
            itemList << [
                ebeln : fields[0].trim(), ebelp : fields[1].trim(),
                matnr : fields[2].trim(), werks : fields[3].trim(),
                menge : fields[4].trim().toDouble(), meins : meins,
                amazonUnit: uomMap[meins] ?: 'EACH',
                amazonSku : fields[2].trim(),   // Amazon SKU = MATNR
                pstyp : fields[8]?.trim() ?: ''
            ]
        }
    }
    message.setProperty('itemList',      itemList)
    // a plan has one destination: items on more than one receiving plant do not qualify (08_BuildResponse)
    message.setProperty('multiPlant', (itemList.collect { it.werks }.findAll { it }.toSet().size() > 1).toString())
    message.setProperty('openItemCount', itemList.size())
    if (itemList) {
        def f = itemList[0]
        message.setProperty('ebeln', f.ebeln); message.setProperty('ebelp', f.ebelp)
        message.setProperty('matnr', f.matnr); message.setProperty('werks', f.werks)
        message.setProperty('menge', f.menge.toString()); message.setProperty('meins', f.meins)
        message.setProperty('amazonUnit', f.amazonUnit)
    }
    return message
}
