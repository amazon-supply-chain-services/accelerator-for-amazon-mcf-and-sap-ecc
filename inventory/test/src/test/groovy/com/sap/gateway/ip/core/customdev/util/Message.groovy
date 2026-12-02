package com.sap.gateway.ip.core.customdev.util

import java.nio.charset.StandardCharsets

/**
 * Offline stand-in for the SAP CPI class com.sap.gateway.ip.core.customdev.util.Message.
 *
 * The flow scripts import this exact class. The real one exists only inside the SAP BTP Cloud Integration runtime and is not
 * redistributable, so this stub implements the methods the scripts use: getBody(), getBody(Class), setBody(Object),
 * getProperty / setProperty / getProperties, getHeader / setHeader / getHeaders.
 *
 * getBody(String) returns text for a byte[] body (the LWA token request body is set as bytes), as CPI converts it.
 */
class Message {

    private Object body
    private final Map<String, Object> properties = new LinkedHashMap<>()
    private final Map<String, Object> headers = new LinkedHashMap<>()

    Object getBody() { body }

    def <T> T getBody(Class<T> type) {
        if (body == null) return null
        if (type == String) {
            if (body instanceof byte[]) return (T) new String((byte[]) body, StandardCharsets.UTF_8)
            return (T) body.toString()
        }
        return (T) body
    }

    void setBody(Object newBody) { body = newBody }

    Object getProperty(String name) { properties.get(name) }

    void setProperty(String name, Object value) { properties.put(name, value) }

    Map<String, Object> getProperties() { properties }

    Object getHeader(String name) { headers.get(name) }

    def <T> T getHeader(String name, Class<T> type) {
        def v = headers.get(name)
        (v != null && type == String) ? (T) v.toString() : (T) v
    }

    void setHeader(String name, Object value) { headers.put(name, value) }

    Map<String, Object> getHeaders() { headers }
}
