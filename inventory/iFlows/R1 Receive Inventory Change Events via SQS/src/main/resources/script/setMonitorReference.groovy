import groovy.json.JsonSlurper
import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ICE R1 and R2 - Set Monitor Reference (the same file in both flows).
 *
 * Sets the header SAP_ApplicationID to the first SKU of the first item of the event (Product.Skus[0]). Monitor shows the header as the
 * Application Message ID, so one search finds every run of that SKU in R1, R2 and R3. Monitor matches the id as one exact string, so only
 * the first SKU is used. The step runs right after Set Initial Parameters, before anything that can fail, so a failed or retried run
 * carries it too. The body is not changed.
 *
 * The event arrives as the Amazon event (transaction under data.InventoryLevelChangeTransaction), the SQS notification envelope
 * (transaction under Payload) or the bare transaction (the same three shapes as computeDedupKey.groovy in R3).
 *
 * No SKU, a body that is not one JSON event, or an empty body: no header, no error (R3 decides what to do with such a message).
 * Headers do not cross the JMS queue between R1 and R2, so each flow sets its own.
 */
Message setMonitorReference(Message message) {
    try {
        def json = unwrap(new JsonSlurper().parseText(message.getBody(String) ?: ''))
        String sku = firstSku(json instanceof Map ? firstNonNull(json.Items, json.items) : null)
        if (sku) message.setHeader('SAP_ApplicationID', sku)
    } catch (Exception e) {
        println('ICE: setMonitorReference could not read the body - ' + e.getMessage())
    }
    return message
}

// The three event shapes; returns the transaction in each case.
private Object unwrap(Object json) {
    if (!(json instanceof Map)) return json
    def data = json.data
    if (data instanceof Map) {
        def t = firstNonNull(data.InventoryLevelChangeTransaction, data.inventoryLevelChangeTransaction)
        if (t instanceof Map) return t
    }
    if (json.Payload instanceof Map) return json.Payload
    return json
}

// The first SKU of the first item (Product.Skus[0], camelCase tolerated); '' when there is none.
private String firstSku(Object items) {
    if (!(items instanceof List) || items.isEmpty() || !(items[0] instanceof Map)) return ''
    def product = firstNonNull(items[0].Product, items[0].product)
    if (!(product instanceof Map)) return ''
    def skus = firstNonNull(product.Skus, product.skus)
    if (!(skus instanceof List) || skus.isEmpty()) return ''
    return (skus[0] == null ? '' : skus[0].toString()).trim()
}

private Object firstNonNull(Object... vals) {
    for (v in vals) { if (v != null) return v }
    return null
}
