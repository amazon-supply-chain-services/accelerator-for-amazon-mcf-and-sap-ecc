package com.sap.it.api

import com.sap.it.api.mapping.ValueMappingApi

/**
 * Offline stand-in for the CPI API factory. transformInventoryChange.groovy asks it for the ValueMappingApi.
 * A test run sets valueMapping (see IceFlows); null means "the API is not available", which the script treats as: every item is not mapped.
 * Nothing real is read.
 */
class ITApiFactory {
    static ValueMappingApi valueMapping

    static <T> T getApi(Class<T> api, Object context) {
        if (api == ValueMappingApi) return (T) valueMapping
        throw new UnsupportedOperationException('No offline stub for ' + api.name)
    }
}
