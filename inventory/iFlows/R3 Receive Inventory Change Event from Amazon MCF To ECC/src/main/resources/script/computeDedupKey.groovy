import groovy.json.JsonSlurper
import com.sap.gateway.ip.core.customdev.util.Message
import java.security.MessageDigest

/**
 * ICE idempotency pre-check: compute the dedupKey BEFORE the transform so the
 * Data Store Select gate can short-circuit a duplicate before any BAPI call.
 *
 * Why this exists:
 *   The transform (transformInventoryChange.groovy) also computes the dedupKey,
 *   but it does so per mapped item and only AFTER mapping. The idempotency gate
 *   must run first - before transform and before the RFC post - so the key has
 *   to be available up front. This script computes it from the transaction's
 *   natural identity and exposes it as the property ICE_DedupKey.
 *
 * Key definition:
 *   dedupKey = base32( SHA256( ChangeId + "|" + EventId ) )[0:20]
 *
 * Granularity: the docs confirm single-item events are the norm, so ChangeId
 * and the first item's EventId identify the transaction. Using the first item's
 * EventId keeps this pre-check key identical to the transform's REF_DOC_NO key
 * for the common single-item case. For a multi-item transaction this gates at
 * the transaction level (have we seen this ChangeId+first-item before), which is
 * the safe superset for "already processed this delivery".
 *
 * Event shape: the body is the Amazon event (transaction under data.InventoryLevelChangeTransaction), the SQS
 * notification envelope (transaction under "Payload") or the bare transaction ("ChangeId" at the top level).
 * All three are read the same way (unwrap below). A body in which no ChangeId is found raises an error, so the
 * message is retried and then parked in the DLQ instead of ending quietly with nothing posted.
 *
 * Sets:
 *   ICE_DedupKey       - the 20-char key used by the Select, REF_DOC_NO and the Write
 *   ICE_ChangeId       - the transaction ChangeId (for logging and the DLQ message)
 *   ICE_EventId        - the first item EventId (for the dedup entry)
 *   ICE_OccurredAt     - the transaction OccurredAt (for the dedup entry)
 * On empty/unparseable body it sets ICE_DedupKey to "" and lets the flow proceed
 * (the transform will then set ICE_NoMappedItems=true and route to a clean end).
 */
Message computeDedupKey(Message message) {
    def body = message.getBody(String) ?: ""
    // Stash the original ICE JSON. The downstream Data Store Select overwrites
    // the message body with the stored entry on a hit (and empties it on a
    // miss), so the transform restores the original body from this property.
    message.setProperty("ICE_OriginalBody", body)
    if (body.trim().isEmpty()) {
        message.setProperty("ICE_DedupKey", "")
        message.setProperty("ICE_ChangeId", "")
        message.setProperty("ICE_EventId", "")
        message.setProperty("ICE_OccurredAt", "")
        message.setProperty("ICE_ApplicationId", "")
        return message
    }

    String changeId = ""
    String eventId  = ""
    String occurred = ""
    try {
        def json = unwrap(new JsonSlurper().parseText(body))
        changeId = str(firstNonNull(json.ChangeId, json.changeId))
        occurred = str(firstNonNull(json.OccurredAt, json.occurredAt))
        def items = firstNonNull(json.Items, json.items) ?: []
        String applicationId = firstSku(items)
        message.setProperty("ICE_ApplicationId", applicationId)
        if (applicationId) message.setHeader("SAP_ApplicationID", applicationId)   // Monitor reference, set before any check that can fail
        if (changeId.trim().isEmpty()) {
            throw new IllegalStateException("ICE: no ChangeId found in the event (expected data.InventoryLevelChangeTransaction, Payload or a bare transaction)")
        }
        if (items) {
            def first = items[0]
            eventId = str(firstNonNull(first.EventId, first.eventId))
        }
    } catch (IllegalStateException e) {
        throw e   // no ChangeId: a technical error (retry, then DLQ)
    } catch (Exception e) {
        // Leave the key empty on a parse failure; the transform raises the parse error.
        message.setProperty("ICE_DedupKey", "")
        message.setProperty("ICE_ChangeId", "")
        message.setProperty("ICE_EventId", "")
        message.setProperty("ICE_OccurredAt", "")
        message.setProperty("ICE_ApplicationId", "")
        println("ICE: computeDedupKey could not parse body - " + e.getMessage())
        return message
    }

    String key = dedupKey(changeId, eventId)
    message.setProperty("ICE_DedupKey", key)
    message.setProperty("ICE_ChangeId", changeId)
    message.setProperty("ICE_EventId", eventId)
    message.setProperty("ICE_OccurredAt", occurred)
    return message
}

// The event arrives in one of three shapes; return the transaction ({ChangeId, OccurredAt, Items}) in each case:
//   1. the Amazon event (version 2026-06-01): {"version", "eventId", "eventName", "data": {"InventoryLevelChangeTransaction": {...}}, "metadata"}
//   2. the SQS notification envelope: the transaction under "Payload"
//   3. the bare transaction: ChangeId at the top level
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

// ---------- helpers (kept identical to transformInventoryChange.groovy) ----------

// The first SKU of the first item (Product.Skus[0], camelCase tolerated); "" when there is none.
private String firstSku(Object items) {
    if (!(items instanceof List) || items.isEmpty() || !(items[0] instanceof Map)) return ""
    def product = firstNonNull(items[0].Product, items[0].product)
    if (!(product instanceof Map)) return ""
    def skus = firstNonNull(product.Skus, product.skus)
    if (!(skus instanceof List) || skus.isEmpty()) return ""
    return str(skus[0]).trim()
}
private Object firstNonNull(Object... vals) {
    for (v in vals) { if (v != null) return v }
    return null
}
private String str(Object o) { o == null ? "" : o.toString() }

private String dedupKey(String changeId, String eventId) {
    def md = MessageDigest.getInstance("SHA-256")
    byte[] d = md.digest((str(changeId) + "|" + str(eventId)).getBytes("UTF-8"))
    String b32 = base32(d)
    return b32.length() > 20 ? b32.substring(0, 20) : b32
}
private String base32(byte[] data) {
    final String A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    StringBuilder sb = new StringBuilder()
    int buffer = 0, bits = 0
    for (b in data) {
        buffer = (buffer << 8) | (b & 0xFF)
        bits += 8
        while (bits >= 5) {
            int idx = (buffer >> (bits - 5)) & 0x1F
            sb.append(A.charAt(idx))
            bits -= 5
        }
    }
    if (bits > 0) {
        int idx = (buffer << (5 - bits)) & 0x1F
        sb.append(A.charAt(idx))
    }
    return sb.toString()
}
