/*
 * Flow 4 — SubmitInboundShipment
 * Step 2 (design C.4): assemble the createInboundShipment JSON. The PUT body has the same shape.
 * Freight/tracking rules from C.3: SMALL_PARCEL sends no pallets, freightDetails = {} and per-carton
 * trackingDetails only when both SCAC and tracking id are present.
 * Maps: {{uomMap}} (format "ST=EACH,EA=EACH").
 * Unit conversion maps (format "SAPUNIT=AMAZONUNIT:factor"): {{weightUnitMap}} (Amazon accepts
 * KILOGRAM or POUND) and {{dimUnitMap}} (Amazon accepts CENTIMETER or INCH). The SAP value is
 * multiplied by the factor and rounded to 2 decimals. A SAP unit with no entry throws and sets validationError = true, so classifyAlert.groovy gives it class F.
 * The body is also stashed in spApiRequestBody: setAccessToken.groovy restores it after the LWA
 * token round-trip (same as the Inbound Plan Submit flow).
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.text.SimpleDateFormat
import java.util.Calendar

def Message processData(Message message) {
    def p = { String k -> (message.getProperty(k) ?: '').toString().trim() }
    def hus   = new JsonSlurper().parseText(p('husJson') ?: '[]')
    def hupos = new JsonSlurper().parseText(p('huposJson') ?: '[]')
    def weightMap = parseUnitMap(p('weightUnitMap'))
    def dimMap    = parseUnitMap(p('dimUnitMap'))
    def uomMap    = parseMap(p('uomMap'))
    def shipMode  = p('shipMode')
    def spd       = shipMode == 'SMALL_PARCEL'
    def scac = p('scacd'); def exti1 = p('exti1')

    def container = { h ->
        def c = [ referenceId: h.venum ]
        if (h.exidv) c.scannableIdentifiers = [[ type: 'SSCC', value: h.exidv ]]
        if (h.brgew) {
            def wu = unit(message, weightMap, h.gewei, 'weight', h.venum)
            c.weight = [ value: conv(h.brgew, wu.factor), unit: wu.unit ]
        }
        if (h.laeng) {
            def du = unit(message, dimMap, h.meabm ?: p('defaultDimUnit'), 'dimension', h.venum)
            c.dimensions = [ length: conv(h.laeng, du.factor), width: conv(h.breit, du.factor),
                             height: conv(h.hoehe, du.factor), unit: du.unit ]
        }
        return c
    }

    def pallets = spd ? [] : hus.findAll { it.hutyp == 'PALLET' }.collect { container(it) }
    def cartons = hus.findAll { spd || it.hutyp == 'CARTON' }.collect { h ->
        def c = container(h)
        if (!spd && h.uevel) c.parentReferenceId = h.uevel
        c.units = hupos.findAll { it.venum == h.venum }.collect { u ->
            [ productIdentifier: [ amazonSku: u.matnr ],
              amount: [ value: (u.vemng as BigDecimal), unit: uomMap[u.vemeh] ?: 'EACH' ] ]
        }
        if (spd && scac && exti1) c.trackingDetails = [ standardCarrierAlphaCode: scac, trackingId: exti1 ]
        return c
    }

    def freight = [:]
    if (!spd) {
        if (scac)          freight.standardCarrierAlphaCode = scac
        if (exti1)         freight.proNumber   = exti1
        if (p('bolnr'))    freight.billOfLading = p('bolnr')
        if (shipMode == 'FULL_TRUCK_LOAD' && p('signn')) freight.sealNumber = p('signn')
    }

    def body = [
        externalReferenceId: p('vbeln'),
        planId: p('planId'),
        shipMode: shipMode,
        containsStackedPallets: false,
        freightDetails: freight,
        shipInterval: [ startTime: iso(p('kodat')), endTime: iso(p('wadat')) ],
        estimatedDeliveryInterval: [ startTime: sundayBefore(p('lfdat')), endTime: saturdayAfter(p('lfdat')) ],
        origin: [ address: [
            name: p('addrName'), addressLine1: p('addrStreet'), city: p('addrCity'),
            postalCode: p('addrZip'), stateOrProvinceCode: p('addrRegion'), countryCode: p('addrCountry'),
            phoneNumber: p('addrPhone') ?: p('defaultPhoneNumber') ] ],
        destinationLocation: [ amazonFacility: [
            facilityId: p('facilityId'), countryCode: p('facilityCountry'), marketplaceId: p('marketplaceId') ] ],
        cartons: cartons
    ]
    if (pallets) body.pallets = pallets

    def json = JsonOutput.toJson(body).toString()
    message.setBody(json)
    message.setProperty('spApiRequestBody', json)
    message.setProperty('shipmentAction', message.getProperty('operation') == 'PUT' ? 'Update' : 'Create')   // log titles: CreateShipmentPayload / UpdateShipmentPayload
    message.setHeader('Content-Type', 'application/json')
    return message
}

// "M=CENTIMETER:100,IN=INCH:1" -> [M: [unit: 'CENTIMETER', factor: 100], ...]
def Map parseUnitMap(String s) {
    (s ?: '').split(',').findAll { e -> e.contains('=') }.collectEntries { e ->
        def kv = e.split('=', 2); def uf = kv[1].split(':', 2)
        [(kv[0].trim()): [ unit: uf[0].trim(), factor: (uf.size() > 1 ? uf[1].trim() : '1') as BigDecimal ]] }
}
def Map unit(Message message, Map map, String sapUnit, String what, String venum) {
    def u = map[(sapUnit ?: '').trim()]
    if (!u) { message.setProperty('validationError', 'true'); throw new Exception("SubmitInboundShipment HU ${venum}: ${what} unit '${sapUnit}' has no entry in the ${what} unit map") }
    return u
}
def BigDecimal conv(def v, BigDecimal factor) {
    ((v ?: '0').toString().trim() as BigDecimal).multiply(factor).setScale(2, java.math.RoundingMode.HALF_UP)
}
def Map parseMap(String s) {
    (s ?: '').split(',').findAll { it.contains('=') }.collectEntries { e ->
        def kv = e.split('=', 2); [(kv[0].trim()): kv[1].trim()] }
}
def String iso(String d) { def x = d.replace('-', ''); "${x[0..3]}-${x[4..5]}-${x[6..7]}T00:00:00Z".toString() }
def Calendar cal(String d) { def c = Calendar.getInstance(TimeZone.getTimeZone('UTC'))
    def f = new SimpleDateFormat('yyyyMMdd'); f.setTimeZone(TimeZone.getTimeZone('UTC'))
    c.setTime(f.parse(d.replace('-', ''))); c }
def String fmt(Calendar c) { String.format('%04d-%02d-%02dT00:00:00Z', c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DATE)) }
def String sundayBefore(String d) { def c = cal(d); while (c.get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY) c.add(Calendar.DATE, -1); fmt(c) }
def String saturdayAfter(String d) { def c = cal(d); while (c.get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY) c.add(Calendar.DATE, -1); c.add(Calendar.DATE, 6); fmt(c) }
