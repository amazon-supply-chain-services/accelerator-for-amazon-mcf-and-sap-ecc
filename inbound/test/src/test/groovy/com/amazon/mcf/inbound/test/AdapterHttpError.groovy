package com.amazon.mcf.inbound.test

/**
 * Stand-in for the exception the CPI HTTP receiver adapter raises on an error response (in place of a real Amazon call).
 * classifyAlert.groovy reads it the same way it reads the adapter's exception: getStatusCode, getResponseBody and the message
 * text "HTTP operation failed invoking <url> with statusCode: <n>".
 */
class AdapterHttpError extends Exception {
    final int statusCode
    final String responseBody

    AdapterHttpError(String message, int statusCode, String responseBody) {
        super(message)
        this.statusCode = statusCode
        this.responseBody = responseBody
    }

    /** As the adapter words it, for a call to url. */
    static AdapterHttpError of(String url, int status, String body = '') {
        new AdapterHttpError("HTTP operation failed invoking ${url} with statusCode: ${status}".toString(), status, body)
    }

    int getStatusCode() { statusCode }

    String getResponseBody() { responseBody }
}
