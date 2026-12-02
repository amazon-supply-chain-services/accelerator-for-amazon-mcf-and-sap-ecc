import groovy.json.JsonSlurper
import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ISN duplicate check (R3 step 4) - runs after the Data Store Get (Dedup Select).
 *
 * Sets ISN_IsDuplicate ('true' / 'false') for the Already Processed? router, and REJECTS a duplicate by throwing:
 *     ISN_IsDuplicate = 'false'  (no entry     -> new, continue)
 *     ISN_IsDuplicate = 'true'   (entry found  -> already processed): this script throws
 *                                IllegalStateException("Duplicate notification rejected: ..."), so the run
 *                                ends in R3's exception subprocess (Last Error in the Monitor) and the error goes back to
 *                                the caller. No SAP call is made. R2 recognises the text 'Duplicate notification rejected'
 *                                and does not retry or park it.
 *
 * An entry is found when either signal holds:
 *   1. The Get returned the stored entry as the body: a JSON object whose notificationId and updatedTime equal
 *      this notification's (ISN_NotificationId, ISN_UpdatedTime, set by computeDedupKey). On a miss the Get leaves
 *      the incoming notification in place; it has no top-level notificationId, so it never matches.
 *   2. A Data Store timestamp header is present (set only when an entry is found).
 * The original notification (stashed by computeDedupKey in ISN_OriginalBody) is restored as the body.
 * The ISNDuplicateCheck attachment is written before the exception is thrown.
 */
Message checkDuplicate(Message message) {
    // Monitor reference again, in case the Data Store step did not keep the header set by computeDedupKey
    String applicationId = str(message.getProperty("ISN_ApplicationId"))
    if (applicationId) message.setHeader("SAP_ApplicationID", applicationId)
    def hdrs = message.getHeaders()
    def candidates = [
        "SAP_DataStoreGeneratedEntryTimestamp",
        "SAP_DataStoreEntryCreatedAt",
        "SAP_DataStoreGetCreatedAt",
        "SAP_DataStoreEntryExpireAt",
        "CamelDataStoreCreatedAt"
    ]
    def hitHeader = null
    for (h in candidates) {
        def v = hdrs.get(h)
        if (v != null && !v.toString().trim().isEmpty()) { hitHeader = h; break }
    }

    def original = message.getProperty("ISN_OriginalBody")
    def entry = storedEntry(message, original)
    boolean entryMatches = entry != null
    boolean found = entryMatches || hitHeader != null

    message.setProperty("ISN_IsDuplicate", found ? "true" : "false")

    if (original != null && !original.toString().isEmpty()) {
        message.setBody(original.toString())
    }

    println("ISN: duplicate check -> ISN_IsDuplicate=" + (found ? "true" : "false")
            + " (storedEntry=" + entryMatches + ", hitHeader=" + str(hitHeader) + ") dedupKey=" + str(message.getProperty("ISN_DedupKey")))
    println("ISN: duplicate check DIAG - headers present: " + hdrs.keySet())
    attach(message, "ISNDuplicateCheck", [
        "Dedup key: " + str(message.getProperty("ISN_DedupKey")),
        "Duplicate: " + (found ? "true, already processed, flow ends without a BAPI call" : "false, new notification, continue"),
        "Stored entry of this notification returned: " + entryMatches,
        "Matched header: " + (hitHeader ?: "(none)"),
        "Headers after Data Store Get: " + hdrs.keySet().sort()
    ].join("\n"))

    if (found) throw new IllegalStateException(duplicateText(message, entry))
    return message
}

// The text of the rejection. R2's retry router tests for the start 'Duplicate notification rejected'.
private String duplicateText(Message message, Map entry) {
    def t = "Duplicate notification rejected: dedup key " + str(message.getProperty("ISN_DedupKey")) +
            ", NotificationId " + str(message.getProperty("ISN_NotificationId")) + ", updatedTime " + str(message.getProperty("ISN_UpdatedTime"))
    if (entry != null) {
        t += ", already posted for delivery " + str(entry.vbeln) + " as material document " + str(entry.materialDocument) + "/" + str(entry.materialDocumentYear)
    }
    return t
}

// The stored dedup entry of this notification when the body is one (see signal 1 above), else null.
private Map storedEntry(Message message, Object original) {
    String body = (message.getBody(String) ?: "").toString()
    String notificationId = str(message.getProperty("ISN_NotificationId"))
    if (body.trim().isEmpty() || notificationId.isEmpty() || body == str(original)) return null
    try {
        def entry = new JsonSlurper().parseText(body)
        boolean same = entry instanceof Map &&
                       str(entry.notificationId) == notificationId &&
                       str(entry.updatedTime) == str(message.getProperty("ISN_UpdatedTime"))
        return same ? (Map) entry : null
    } catch (Exception e) {
        return null
    }
}

private String str(Object o) { o == null ? "" : o.toString() }

// Follows enableLogging like logMessage.groovy. messageLogFactory is a CPI script binding; absent in local tests.
private void attach(Message message, String title, String text) {
    def en = message.getProperty("enableLogging")
    if (en != null && en.toString().equalsIgnoreCase("false")) return
    def ml = null
    try {
        def f = binding.hasVariable("messageLogFactory") ? binding.getVariable("messageLogFactory") : null
        ml = f?.getMessageLog(message)
    } catch (Throwable ignored) { }
    if (ml != null) ml.addAttachmentAsString(title, text, "text/plain")
}
