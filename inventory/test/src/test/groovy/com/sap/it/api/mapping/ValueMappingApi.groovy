package com.sap.it.api.mapping

/** Offline stand-in for the CPI ValueMappingApi (the one method transformInventoryChange.groovy calls). */
interface ValueMappingApi {
    String getMappedValue(String sourceAgency, String sourceIdentifier, String sourceValue, String targetAgency, String targetIdentifier)
}
