package com.sap.it.api.securestore

/** Offline stand-in for the CPI UserCredential: a user name and a password as char[]. */
class UserCredential {
    private final String username
    private final char[] password

    UserCredential(String username, char[] password) {
        this.username = username
        this.password = password
    }

    String getUsername() { username }

    char[] getPassword() { password }
}
