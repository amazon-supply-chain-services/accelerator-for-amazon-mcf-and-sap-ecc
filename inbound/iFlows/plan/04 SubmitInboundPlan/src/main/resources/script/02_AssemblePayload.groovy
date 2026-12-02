/*
 * Flow 4 — SubmitInboundPlan
 * Step 2 (C.4): assemble the Amazon Inbound Plan JSON. Source: design Appendix C.4.
 * Multi-item: one lineItems[] per SAP line; externalReferenceId = EBELP (POSEX) so Amazon echoes
 * it back on getInboundPlan for the writeback mapping. PUT adds inboundPlanId. SKIP short-circuits.
 * origin.address.phoneNumber is required by Amazon: uses SAP TELF1 when present, else {{defaultPhoneNumber}}.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput

def Message processData(Message message) {
    def operation = message.getProperty('operation')
    if (operation == 'SKIP') { message.setBody('{"status":"SKIPPED"}'); return message }
    message.setProperty('planAction', operation == 'PUT' ? 'Update' : 'Create')   // log titles: CreatePlanPayload / UpdatePlanPayload
    def items = message.getProperty('itemList') ?: [[
        ebelp: message.getProperty('ebelp'), amazonSku: message.getProperty('amazonSku'),
        menge: (message.getProperty('menge') as Double), amazonUnit: message.getProperty('amazonUnit')
    ]]
    def lineItems = items.collect { it -> [
        externalReferenceId: (it.ebelp as String),
        productIdentifier: [amazonSku: it.amazonSku],
        amount: [value: (it.menge as Double), unit: it.amazonUnit]
    ] }
    def payload = [
        externalReferenceId: message.getProperty('ebeln'),
        intent: [businesses: ['FULFILLMENT']],
        lineItems: lineItems,
        origin: [address: [
            name: message.getProperty('lf_name'), phoneNumber: (message.getProperty('lf_phone') ?: message.getProperty('defaultPhoneNumber')),
            addressLine1: message.getProperty('lf_street'), city: message.getProperty('lf_city'),
            countryCode: message.getProperty('lf_country'), postalCode: message.getProperty('lf_zip'),
            stateOrProvinceCode: message.getProperty('lf_region')
        ]],
        destinationLocation: [amazonFacility: [
            facilityId: message.getProperty('facilityId'), countryCode: message.getProperty('facilityCountry'),
            marketplaceId: message.getProperty('marketplaceId')
        ]],
        deliveryWindowInterval: [
            startTime: message.getProperty('startTime'), endTime: message.getProperty('endTime')
        ]
    ]
    if (operation == 'PUT') { payload.inboundPlanId = message.getProperty('f02Text') }
    def json = JsonOutput.toJson(payload)
    message.setBody(json)
    // Stash the SP-API request body so setAccessToken.groovy can restore it AFTER the LWA token
    // round-trip (the token call overwrites the body with the form request + token response).
    message.setProperty('spApiRequestBody', json)
    // Option A: the FULL URL is visible in the HTTP receiver Address field as the config param
    // {{spapiInboundPlansUrl}}; the adapter appends the dynamic id/verb. Here we only expose planId.
    //   POST first-time create : Address = {{spapiInboundPlansUrl}}/confirm      (no planId yet)
    //   PUT  update            : Address = {{spapiInboundPlansUrl}}/${property.planId}
    message.setProperty('planId', (operation == 'PUT') ? (message.getProperty('f02Text') ?: '') : '')
    message.setHeader('Content-Type', 'application/json')
    return message
}
