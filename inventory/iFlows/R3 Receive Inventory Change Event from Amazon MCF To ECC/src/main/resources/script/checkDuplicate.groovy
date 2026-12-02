import groovy.json.JsonSlurper
import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ICE duplicate check (R3) - runs after the Data Store Get (Dedup Select).
 *
 * Sets ICE_IsDuplicate ('true' / 'false') for the Already Processed? router, and REJECTS a duplicate by throwing:
 *     ICE_IsDuplicate = 'false'  (no entry     -> new, continue)
 *     ICE_IsDuplicate = 'true'   (entry found  -> already processed): this script throws
 *                                IllegalStateException("Duplicate event rejected: ..."), so the run ends in R3's
 *                                exception subprocess (Last Error in the Monitor) and the error goes back to the caller.
 *                                No SAP call is made. R2 recognises the text 'Duplicate event rejected' and does not
 *                                retry or park it.
 *
 * An entry is found when either signal holds:
 *   1. The Get returned the stored entry as the body: a JSON object whose changeId and eventId equal this event's
 *      (ICE_ChangeId, ICE_EventId, set by computeDedupKey). On a miss the Get leaves the incoming event in place; it has
 *      no top-level changeId, so it never matches.
 *   2. A Data Store timestamp header is present (set only when an entry is found).
 * The original event (stashed by computeDedupKey in ICE_OriginalBody) is restored as the body.
 * The ICEDuplicateCheck attachment is written before the exception is thrown.
 */
Message checkDuplicate(Message message) {
    // Monitor reference again, in case the Data Store step did not keep the header set by computeDedupKey
    String applicationId = str(message.getProperty("ICE_ApplicationId"))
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

    def original = message.getProperty("ICE_OriginalBody")
    def entry = storedEntry(message, original)
    boolean entryMatches = entry != null
    boolean found = entryMatches || hitHeader != null

    message.setProperty("ICE_IsDuplicate", found ? "true" : "false")

    // Restore the original ICE JSON for the transform (Get may have overwritten
    // the body with the stored entry on a hit).
    if (original != null && !original.toString().isEmpty()) {
        message.setBody(original.toString())
    }

    println("ICE: duplicate check -> ICE_IsDuplicate=" + (found ? "true" : "false")
            + " (storedEntry=" + entryMatches + ", hitHeader=" + str(hitHeader) + ") dedupKey=" + str(message.getProperty("ICE_DedupKey")))
    println("ICE: duplicate check DIAG - headers present: " + hdrs.keySet())
    attach(message, "ICEDuplicateCheck", [
        "Dedup key: " + str(message.getProperty("ICE_DedupKey")),
        "Duplicate: " + (found ? "true, already processed, flow ends without a BAPI call" : "false, new event, continue"),
        "Stored entry of this event returned: " + entryMatches,
        "Matched header: " + (hitHeader ?: "(none)"),
        "Headers after Data Store Get: " + hdrs.keySet().sort()
    ].join("\n"))

    if (found) throw new IllegalStateException(duplicateText(message, entry))
    return message
}

// The text of the rejection. R2's retry router tests for the start 'Duplicate event rejected'.
private String duplicateText(Message message, Map entry) {
    def t = "Duplicate event rejected: dedup key " + str(message.getProperty("ICE_DedupKey")) +
            ", ChangeId " + str(message.getProperty("ICE_ChangeId")) + ", EventId " + str(message.getProperty("ICE_EventId"))
    if (entry != null) {
        t += ", already posted as material document " + str(entry.materialDocument) + "/" + str(entry.materialDocumentYear)
    }
    return t
}

// The stored dedup entry of this event when the body is one (see signal 1 above), else null.
private Map storedEntry(Message message, Object original) {
    String body = (message.getBody(String) ?: "").toString()
    String changeId = str(message.getProperty("ICE_ChangeId"))
    if (body.trim().isEmpty() || changeId.isEmpty() || body == str(original)) return null
    try {
        def entry = new JsonSlurper().parseText(body)
        boolean same = entry instanceof Map &&
                       str(entry.changeId) == changeId &&
                       str(entry.eventId) == str(message.getProperty("ICE_EventId"))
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
