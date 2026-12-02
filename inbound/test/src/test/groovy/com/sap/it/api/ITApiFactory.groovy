package com.sap.it.api

import com.sap.it.api.securestore.SecureStoreService

/**
 * Offline stand-in for the CPI API factory. buildSpAuthMetadata.groovy asks it for the SecureStoreService.
 * Tests register the credentials they need in SecureStoreService.CREDENTIALS; nothing real is read.
 */
class ITApiFactory {
    static <T> T getApi(Class<T> api, Object context) {
        if (api == SecureStoreService) return (T) new SecureStoreService()
        throw new UnsupportedOperationException('No offline stub for ' + api.name)
    }
}
