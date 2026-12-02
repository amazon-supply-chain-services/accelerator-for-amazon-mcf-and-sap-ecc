/*
 * Flow 5 — PollInboundPlan
 * Option A: the FULL SP-API URL is visible in each HTTP receiver Address field as the config param
 * {{spapiInboundPlansUrl}}; the adapter appends the dynamic plan id (and /confirm). This script only
 * exposes planId so the Address stays fully readable in the Request-Reply config. Source: Appendix C.5.
 *   GET  getInboundPlan : Address = {{spapiInboundPlansUrl}}/${property.planId}
 *   POST confirm        : Address = {{spapiInboundPlansUrl}}/${property.planId}/confirm   (no body)
 */
import com.sap.gateway.ip.core.customdev.util.Message

def Message processData(Message message) {
    message.setProperty('planId', (message.getProperty('inboundPlanId') ?: '').toString())
    // getInboundPlan (GET) and confirm (POST) carry no request body; keep the stash empty so
    // setAccessToken.groovy sets an empty body after the LWA token round-trip.
    message.setProperty('spApiRequestBody', '')
    return message
}
