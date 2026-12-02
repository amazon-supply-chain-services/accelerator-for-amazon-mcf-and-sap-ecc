package com.amazon.mcf.inbound.test

import com.sap.it.api.securestore.SecureStoreService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

import static com.amazon.mcf.inbound.test.TestSupport.*

/**
 * The LWA token request that every flow calling Amazon builds first (buildSpAuthMetadata.groovy, a copy in each of
 * Plan 04 and 09, Shipment 04 and 09). Credentials are fake test values in the Secure Store stub; nothing real is read.
 * Expected values come from the LWA token request rules (form-encoded client_id, client_secret, grant_type, refresh_token).
 */
class LwaTokenRequestTest {

    @BeforeEach
    void clearSecureStore() { SecureStoreService.CREDENTIALS.clear() }

    private def prepared(String feature, String flow) {
        def p = parameters(feature, flow)
        SecureStoreService.register(p.getProperty('Selling Partner API Security Material'), 'test-client-id', 'test secret&1')
        SecureStoreService.register(p.getProperty('Selling Partner API Security Parameter'), 'unused', 'test-refresh-token')
        return initialParameters(feature, flow, message())
    }

    @ParameterizedTest(name = '{0} {1}: form body built from the Secure Store, values URL-encoded')
    @CsvSource(['plan,submit', 'plan,getandconfirm', 'shipment,submit', 'shipment,get'])
    void formBody(String feature, String flow) {
        def m = run(feature, flow, 'buildSpAuthMetadata.groovy', 'processData', prepared(feature, flow))
        assert m.getBody(String) == 'client_id=test-client-id&client_secret=test+secret%261&grant_type=refresh_token&refresh_token=test-refresh-token'
        assert m.getHeader('Content-Type') == 'application/x-www-form-urlencoded'
    }

    @ParameterizedTest(name = '{0} {1}: missing Security Material fails with a message naming it')
    @CsvSource(['plan,submit', 'plan,getandconfirm', 'shipment,submit', 'shipment,get'])
    @DisplayName('missing credentials')
    void missingCredentials(String feature, String flow) {
        def m = initialParameters(feature, flow, message())   // nothing registered in the Secure Store
        def name = parameters(feature, flow).getProperty('Selling Partner API Security Material')
        try {
            run(feature, flow, 'buildSpAuthMetadata.groovy', 'processData', m)
            assert false : 'expected an error for missing credentials'
        } catch (IllegalStateException e) {
            assert e.message == "No credentials found with name ${name} in Secure Store".toString()
        }
    }
}
