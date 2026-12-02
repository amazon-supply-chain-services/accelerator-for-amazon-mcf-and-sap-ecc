import groovy.json.JsonSlurper
import groovy.json.JsonOutput
import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ISN R3 step 6 - Parse Notification (design §4, rules R-TYPE and R-DELIVERY).
 *
 * Input body: the notification as received (restored by checkDuplicate).
 * Sets:
 *   ISN_Result     - 'IGNORED' when NotificationType is not INBOUND_SHIPMENT_RECEIPT or
 *                    externalReferenceId is blank (shipment not created by this accelerator); else 'OK'
 *   ISN_ShipmentId - Amazon shipment id (Payload...id)
 *   vbeln          - delivery number from externalReferenceId, zero-padded to 10 when numeric
 *   ISN_LinesJson  - [{sku, planLineItem, total, accepted, damaged}] from unitSummaries;
 *                    a missing amount counts as 0
 * Router 'Relevant?' (step 7): ${property.ISN_Result} = 'IGNORED' -> End.
 */
Message parseNotification(Message message) {
    def json = new JsonSlurper().parseText(message.getBody(String) ?: '{}')
    def type = str(json.NotificationType)
    def n = json.Payload?.inboundShipmentReceiptNotification ?: [:]

    def ext = str(n.externalReferenceId).trim()
    def vbeln = (ext ==~ /\d{1,10}/) ? ext.padLeft(10, '0') : ext

    def lines = (n.unitSummaries ?: []).collect { u ->
        def a = u.updateAmounts ?: [:]
        [sku: str(u.productIdentifier?.amazonSku).trim(), planLineItem: str(u.planLineItem),
         total: num(a.totalAmount?.value), accepted: num(a.acceptedAmount?.value), damaged: num(a.damagedAmount?.value)]
    }

    message.setProperty('ISN_ShipmentId', str(n.id))
    message.setProperty('vbeln', vbeln)
    message.setProperty('ISN_LinesJson', JsonOutput.toJson(lines))

    if (type != 'INBOUND_SHIPMENT_RECEIPT') {
        message.setProperty('ISN_Result', 'IGNORED')
        println("ISN: NotificationType '${type}' is not INBOUND_SHIPMENT_RECEIPT - ignored (dedupKey=${message.getProperty('ISN_DedupKey')})")
    } else if (!vbeln) {
        message.setProperty('ISN_Result', 'IGNORED')
        println("ISN: shipment ${str(n.id)} has no externalReferenceId - not created by this accelerator, ignored")
    } else {
        message.setProperty('ISN_Result', 'OK')
    }
    return message
}

private String str(Object o) { o == null ? '' : o.toString() }
private BigDecimal num(Object o) { o == null ? BigDecimal.ZERO : new BigDecimal(o.toString()) }
