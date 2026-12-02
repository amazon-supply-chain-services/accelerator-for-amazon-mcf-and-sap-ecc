import groovy.json.JsonSlurper
import com.sap.gateway.ip.core.customdev.util.Message
import java.security.MessageDigest

/**
 * ISN idempotency pre-check (R3 step 2): compute the dedup key before any SAP call so the Data Store
 * gate can stop a duplicate notification.
 *
 * Clone of the ICE computeDedupKey.groovy. Same hashing and length; the inputs are the developer
 * guide's dedup combination:
 *   ISN_DedupKey = base32( SHA256( NotificationId + "|" + updatedTime ) )[0:20]
 *   NotificationId : NotificationMetadata.NotificationId
 *   updatedTime    : Payload.inboundShipmentReceiptNotification.updatedTime
 *
 * Sets:
 *   ISN_OriginalBody   - the notification as received (restored by checkDuplicate, parked by Park In DLQ)
 *   ISN_DedupKey       - the 20-char key used by Dedup Select and Write Dedup Key
 *   ISN_NotificationId - for logging and the dedup entry
 *   ISN_UpdatedTime    - for logging and the dedup entry
 *   ISN_ApplicationId  - the delivery number (externalReferenceId, zero-padded to 10 digits when numeric); also set as the header
 *                        SAP_ApplicationID, so Monitor shows it as the Application Message ID and every run of a delivery is found
 *                        with one search (as in the UIB flows). Not set when the notification has no externalReferenceId.
 * An empty or unparseable body hashes the empty inputs; Parse Notification then rejects the message.
 */
Message computeDedupKey(Message message) {
    def body = message.getBody(String) ?: ""
    message.setProperty("ISN_OriginalBody", body)

    String notificationId = ""
    String updatedTime = ""
    String reference = ""
    try {
        def json = new JsonSlurper().parseText(body)
        notificationId = str(json?.NotificationMetadata?.NotificationId)
        updatedTime = str(json?.Payload?.inboundShipmentReceiptNotification?.updatedTime)
        reference = str(json?.Payload?.inboundShipmentReceiptNotification?.externalReferenceId).trim()
    } catch (Exception e) {
        println("ISN: computeDedupKey could not parse body - " + e.getMessage())
    }

    String applicationId = (reference ==~ /\d{1,10}/) ? reference.padLeft(10, "0") : reference
    message.setProperty("ISN_ApplicationId", applicationId)
    if (applicationId) message.setHeader("SAP_ApplicationID", applicationId)   // Monitor reference, set before any check that can fail
    message.setProperty("ISN_DedupKey", dedupKey(notificationId, updatedTime))
    message.setProperty("ISN_NotificationId", notificationId)
    message.setProperty("ISN_UpdatedTime", updatedTime)
    return message
}

// ---------- helpers (identical to the ICE functions) ----------

private String str(Object o) { o == null ? "" : o.toString() }

private String dedupKey(String a, String b) {
    def md = MessageDigest.getInstance("SHA-256")
    byte[] d = md.digest((str(a) + "|" + str(b)).getBytes("UTF-8"))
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
