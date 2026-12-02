package com.amazon.mcf.inbound.test

/**
 * Offline stand-in for the CPI messageLogFactory binding and the MessageLog it returns.
 * Records what a script would have written to the Monitor run, so tests can check it: attachments (title, text, type),
 * custom header properties and string properties.
 */
class MessageLogRecorder {
    final List<Map<String, String>> attachments = []
    final List<List<String>> customHeaders = []
    final Map<String, String> stringProperties = [:]

    Object getMessageLog(Object message) { return this }

    void addAttachmentAsString(String title, String text, String mediaType) {
        attachments << [title: title, text: text, type: mediaType]
    }

    void addCustomHeaderProperty(String name, String value) { customHeaders << [name, value] }

    void setStringProperty(String name, String value) { stringProperties[name] = value }

    String attachment(String title) { attachments.find { it.title == title }?.text }
}
