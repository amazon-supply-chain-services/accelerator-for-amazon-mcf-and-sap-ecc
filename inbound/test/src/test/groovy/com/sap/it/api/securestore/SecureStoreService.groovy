package com.sap.it.api.securestore

/**
 * Offline stand-in for the CPI Secure Store. Holds fake test credentials only, keyed by the Security Material name
 * the flow passes (for example Amazon_SP_REST_Credentials_UIB). getUserCredential returns null for an unknown name,
 * as the real service does.
 */
class SecureStoreService {
    static final Map<String, UserCredential> CREDENTIALS = [:]

    static void register(String name, String username, String password) {
        CREDENTIALS[name] = new UserCredential(username, password.toCharArray())
    }

    UserCredential getUserCredential(String name) { CREDENTIALS[name] }
}
