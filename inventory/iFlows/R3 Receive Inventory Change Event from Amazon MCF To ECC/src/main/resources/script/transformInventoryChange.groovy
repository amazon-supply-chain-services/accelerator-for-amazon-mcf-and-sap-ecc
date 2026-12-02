import groovy.json.JsonSlurper
import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.ITApiFactory
import com.sap.it.api.mapping.ValueMappingApi

/**
 * ICE -> BAPI_GOODSMVT_CREATE transform.
 *
 * Input body: the InventoryLevelChangeTransaction JSON, as the Amazon event (transaction under
 * data.InventoryLevelChangeTransaction), the SQS notification envelope (under "Payload") or the bare transaction
 *   { "ChangeId": "...", "OccurredAt": "...", "Items": [ { ... }, ... ] }
 * (field names are PascalCase per the master schema; camelCase is also
 *  tolerated for robustness).
 *
 * Output body: BAPI_GOODSMVT_CREATE RFC request XML with one GOODSMVT_ITEM
 * per mapped ICE item under a single header (one BAPI call per transaction).
 *
 * Design rules (see ICE_to_ECC_GoodsMovement_Design.md):
 *  - MOVE_TYPE / MOVE_REAS resolved from the decision table (CSV resource),
 *    used AS-IS; MOVE_REAS zero-padded to 4 chars, omitted when blank.
 *  - GM_CODE is a single configured value for all items (header-level).
 *  - MATERIAL = product.skus[0] (Amazon SKU = SAP Article), pass-through.
 *  - ENTRY_QNT = abs(amount.value), trailing ".0" dropped for whole numbers.
 *  - ENTRY_UOM = fixed configured value (event unitOfMeasure ignored).
 *  - PLANT / STGE_LOC / HEADER_TXT = single configured defaults.
 *  - DOC_DATE from OccurredAt (YYYYMMDD); PSTNG_DATE per Posting Date Mode.
 *  - REF_DOC_NO = ICE_DedupKey, the 20-char key computeDedupKey.groovy set before the Data Store check
 *    (see note on SAP field width in design).
 *  - Unmapped item (no MOVE_TYPE for its composite key) is IGNORED (logged),
 *    not an error. If NO item maps, the property ICE_NoMappedItems=true is set
 *    so the flow can route to a clean end without calling the BAPI.
 *  - Idempotency: the key is computed once (computeDedupKey.groovy) and used for the Data Store
 *    Select, REF_DOC_NO and the Data Store Write; this script does not compute or set it.
 *
 * The decision-table CSV (bundled resource) has a header row and columns:
 *   transactionType,reason,facilityType,disposition,sign,MOVE_TYPE,MOVE_REAS
 * sign is "+" or "-". Blank facilityType is allowed (country-level changes).
 */

Message processInventoryChange(Message message) {
    // The idempotency Data Store Select upstream overwrites the body on a hit.
    // On the New (non-duplicate) path we restore the original ICE JSON that the
    // pre-check step stashed in ICE_OriginalBody. Falls back to the current body
    // if the property is absent (e.g. flow run without the pre-check step).
    def stashed = message.getProperty("ICE_OriginalBody")
    def body = (stashed != null && !stashed.toString().isEmpty()) ? stashed.toString() : (message.getBody(String) ?: "")
    def props = message.getProperties()

    // ---- Resolve configured values (externalized parameters) ----
    // ---- Config values come from FLOW-LEVEL externalized parameters ----
    // A "Set ICE Config" Content Modifier (before this step) copies the iFlow
    // parameters (with their configured DEFAULTS) into these properties. The
    // defaults live in the flow configuration, NOT in this script - pget's
    // second argument is only a last-resort empty guard against null.
    String plant      = pget(message, "ICE Default Plant", "")
    String sloc       = pget(message, "ICE Default Storage Location", "")
    String gmCode     = pget(message, "ICE Default GM Code", "")
    String headerTxt  = pget(message, "ICE Default Header Text", "")
    String entryUom   = pget(message, "ICE Entry UOM", "")
    String dateMode   = pget(message, "ICE Posting Date Mode", "today")
    String srcAgency  = pget(message, "ICE Value Mapping Agency", "AmazonICE")
    String tgtAgency  = pget(message, "ICE Value Mapping Target Agency", "SAP")

    if (body.trim().isEmpty()) {
        message.setProperty("ICE_NoMappedItems", "true")
        attachTrace(message, ["Outcome: empty body, flow ends without a BAPI call"])
        return message
    }

    def json = unwrap(new JsonSlurper().parseText(body))

    String changeId  = str(firstNonNull(json.ChangeId, json.changeId))
    String occurred  = str(firstNonNull(json.OccurredAt, json.occurredAt))
    def items        = firstNonNull(json.Items, json.items) ?: []

    String docDate   = isoToYyyymmdd(occurred)
    String pstngDate = (dateMode == "occurred") ? docDate : today()

    def vmApi = ITApiFactory.getApi(ValueMappingApi.class, null)

    def itemXmls = []
    int mapped = 0, skipped = 0, seq = 0
    // Per-item trace for the ICEMappingResult attachment (what R3 decided and why)
    def trace = []
    if (vmApi == null) trace << "Value Mapping API not available: every item is treated as not mapped"

    items.each { it ->
        String tt = up(firstNonNull(it.TransactionType, it.transactionType))
        String rs = up(firstNonNull(it.Reason, it.reason))
        def loc   = firstNonNull(it.Location, it.location) ?: [:]
        def fac   = firstNonNull(loc.AmazonFacility, loc.amazonFacility)
        String ft = fac ? up(firstNonNull(fac.FacilityType, fac.facilityType)) : ""
        String dp = up(firstNonNull(it.Disposition, it.disposition)).replace(' ', '_')
        def amount = firstNonNull(it.Amount, it.amount) ?: [:]
        def valObj = firstNonNull(amount.Value, amount.value)
        double val = (valObj == null) ? 0.0d : (valObj as double)
        String sign = (val >= 0) ? "+" : "-"

        String key = [tt, rs, ft, dp, sign].join("|")
        // Value Mapping: composite key is the SOURCE value; MOVE_TYPE and MOVE_REAS
        // are two target identifiers under the same source/target agency pair.
        // A null MOVE_TYPE means no mapping exists -> unmapped = IGNORE.
        seq++
        String evId = str(firstNonNull(it.EventId, it.eventId))
        def errs = []
        String moveTypeRaw = vmLookup(vmApi, srcAgency, "ICE_MOVE_TYPE", key, tgtAgency, "MOVE_TYPE", errs)
        if (moveTypeRaw == null || moveTypeRaw.trim().isEmpty()) {
            skipped++
            log(message, "ICE: no mapping for key [${key}] changeId=${changeId} - IGNORED")
            trace << "Item ${seq}: EventId=${evId}"
            trace << "  key: ${key}"
            trace << (errs ? "  result: LOOKUP ERROR, item skipped: ${errs[0]}"
                           : "  result: NOT FOUND, no ${srcAgency}/ICE_MOVE_TYPE value for this key, item skipped")
            return // skip this item (unmapped = ignore)
        }
        mapped++

        String moveType = moveTypeRaw.trim()
        String moveReasRaw = vmLookup(vmApi, srcAgency, "ICE_MOVE_REAS", key, tgtAgency, "MOVE_REAS", errs)
        String moveReas = padReason(moveReasRaw)

        // MATERIAL = first SKU (Amazon SKU = SAP Article)
        def product = firstNonNull(it.Product, it.product) ?: [:]
        def skus    = firstNonNull(product.Skus, product.skus) ?: []
        String material = skus ? str(skus[0]) : ""

        String qty = fmtQty(Math.abs(val))
        trace << "Item ${seq}: EventId=${evId}"
        trace << "  key: ${key}"
        trace << "  result: MAPPED, MOVE_TYPE=${moveType} MOVE_REAS=${moveReas ?: '(none)'} MATERIAL=${material ?: '(none)'} QTY=${qty}"
        if (errs) trace << "  MOVE_REAS lookup error: ${errs[0]}"

        // Build item, omitting empty optional fields.
        StringBuilder item = new StringBuilder()
        item.append("      <item>\n")
        item.append(tag("MATERIAL", material))
        item.append(tag("PLANT", plant))
        item.append(tag("STGE_LOC", sloc))
        item.append(tag("MOVE_TYPE", moveType))
        item.append(tag("ENTRY_QNT", qty))
        item.append(tag("ENTRY_UOM", entryUom))
        if (moveReas) item.append(tag("MOVE_REAS", moveReas))
        item.append("      </item>\n")
        itemXmls << item.toString()
    }

    message.setProperty("ICE_MappedItemCount", mapped.toString())
    message.setProperty("ICE_SkippedItemCount", skipped.toString())
    message.setProperty("ICE_ChangeId", changeId)

    def head = ["ChangeId: ${changeId}",
                "Value Mapping: ${srcAgency}/ICE_MOVE_TYPE -> ${tgtAgency}/MOVE_TYPE, ${srcAgency}/ICE_MOVE_REAS -> ${tgtAgency}/MOVE_REAS",
                "Items: ${items.size()}, mapped: ${mapped}, skipped: ${skipped}"]
    if (mapped == 0) {
        // Nothing to post - all items ignored. Flow routes to a clean end.
        message.setProperty("ICE_NoMappedItems", "true")
        log(message, "ICE: no mapped items for changeId=${changeId} (${skipped} ignored) - skipping BAPI")
        attachTrace(message, head + ["Outcome: no mapped items, flow ends without a BAPI call", ""] + trace)
        return message
    }
    attachTrace(message, head + ["Outcome: ${mapped} item(s) go to BAPI_GOODSMVT_CREATE", ""] + trace)
    message.setProperty("ICE_NoMappedItems", "false")

    String refDocNo = pget(message, "ICE_DedupKey", "")  // 20-char dedupKey from computeDedupKey.groovy

    StringBuilder xml = new StringBuilder()
    xml.append('<rfc:BAPI_GOODSMVT_CREATE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">\n')
    xml.append("  <GOODSMVT_HEADER>\n")
    xml.append(tag4("DOC_DATE", docDate))
    xml.append(tag4("PSTNG_DATE", pstngDate))
    xml.append(tag4("REF_DOC_NO", refDocNo))
    xml.append(tag4("HEADER_TXT", headerTxt))
    xml.append("  </GOODSMVT_HEADER>\n")
    xml.append("  <GOODSMVT_CODE>\n")
    xml.append(tag4("GM_CODE", gmCode))
    xml.append("  </GOODSMVT_CODE>\n")
    xml.append("  <GOODSMVT_ITEM>\n")
    itemXmls.each { xml.append(it) }
    xml.append("  </GOODSMVT_ITEM>\n")
    xml.append("</rfc:BAPI_GOODSMVT_CREATE>\n")

    message.setBody(xml.toString())
    return message
}

// ---------- helpers ----------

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
private Object firstNonNull(Object... vals) {
    for (v in vals) { if (v != null) return v }
    return null
}
private String str(Object o) { o == null ? "" : o.toString() }
private String up(Object o)  { str(o).trim().toUpperCase() }

private String isoToYyyymmdd(String s) {
    if (!s || s.length() < 10) return today()
    return s.substring(0, 10).replace("-", "")
}
private String today() {
    return new Date().format("yyyyMMdd", TimeZone.getTimeZone("UTC"))
}
private String padReason(String mr) {
    if (!mr) return ""
    return mr.trim().padLeft(4, "0")
}
private String fmtQty(double v) {
    if (v == Math.floor(v) && !Double.isInfinite(v)) {
        return String.valueOf((long) v)   // whole number -> no ".0"
    }
    return String.valueOf(v)
}
private String esc(String s) {
    if (s == null) return ""
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
private String tag(String name, String value) {
    if (value == null || value.isEmpty()) return ""   // omit-empty
    return "        <" + name + ">" + esc(value) + "</" + name + ">\n"
}
private String tag4(String name, String value) {
    return "    <" + name + ">" + esc(value == null ? "" : value) + "</" + name + ">\n"
}
private void log(Message message, String msg) {
    def mf = message.getHeaders().get("SAP_MessageProcessingLogID")
    println(msg)
}
private String pget(Message message, String name, String dflt) {
    // Externalized parameters are injected as properties at design time.
    def v = message.getProperty(name)
    return (v == null || v.toString().isEmpty()) ? dflt : v.toString()
}

/**
 * Resolves one target value from the CPI Value Mapping artifact.
 *
 *   source agency / source id : (srcAgency, srcId)   - srcId namespaces the lookup
 *   source value              : the composite key "tt|reason|facilityType|disposition|sign"
 *   target agency / target id : (tgtAgency, tgtId)   - tgtId selects MOVE_TYPE or MOVE_REAS
 *
 * Returns the mapped string, or null when no mapping exists (which the caller
 * treats as "unmapped = ignore"). Any API error is logged and treated as a miss
 * so a transient lookup problem never hard-fails the whole transaction.
 *
 * The decision table is maintained as a Value Mapping artifact in the CPI package
 * (seeded from mapping/ice_to_mvt.csv). Merchants edit it in the Integration Suite
 * web UI with no iFlow redeploy.
 */
private String vmLookup(def vmApi, String srcAgency, String srcId, String srcValue, String tgtAgency, String tgtId, List errs) {
    if (vmApi == null) return null
    try {
        return vmApi.getMappedValue(srcAgency, srcId, srcValue, tgtAgency, tgtId)
    } catch (Exception e) {
        println("ICE: ValueMapping lookup error for [${srcValue}] ${tgtId} - ${e.getMessage()}")
        errs << "${tgtId}: ${e.getClass().getSimpleName()}: ${e.getMessage()}"
        return null
    }
}

// ICEMappingResult attachment: one line per decision, so a run that ends without a BAPI call shows why.
// Follows enableLogging like logMessage.groovy. messageLogFactory is a CPI script binding; absent in local tests.
private void attachTrace(Message message, List lines) {
    def en = message.getProperty("enableLogging")
    if (en != null && en.toString().equalsIgnoreCase("false")) return
    def ml = null
    try {
        def f = binding.hasVariable("messageLogFactory") ? binding.getVariable("messageLogFactory") : null
        ml = f?.getMessageLog(message)
    } catch (Throwable ignored) { }
    if (ml != null) ml.addAttachmentAsString("ICEMappingResult", lines.join("\n"), "text/plain")
}
