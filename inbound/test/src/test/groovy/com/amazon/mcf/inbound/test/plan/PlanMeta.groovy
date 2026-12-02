package com.amazon.mcf.inbound.test.plan

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

/** Reads and rewrites the <!--PLANMETA {json}--> comment that Flows 3, 6 and 8 put in front of the IDoc (design 4.3). */
class PlanMeta {

    static final java.util.regex.Pattern COMMENT = ~/(?s)<!--PLANMETA\s*(.*?)\s*-->/

    /** The values of the comment, or null when the body has none. */
    static Map read(String body) {
        def m = COMMENT.matcher(body ?: '')
        return m.find() ? (Map) new JsonSlurper().parseText(m.group(1)) : null
    }

    /** The body with the comment's JSON replaced by these values (same place, same line breaks). */
    static String replace(String body, Map values) {
        def m = COMMENT.matcher(body)
        assert m.find() : 'no PLANMETA comment'
        return body.substring(0, m.start()) + '<!--PLANMETA ' + JsonOutput.toJson(values) + '-->' + body.substring(m.end())
    }

    /** The body without the comment and the line break after it. */
    static String strip(String body) {
        return (body ?: '').replaceFirst(/(?s)<!--PLANMETA\s*.*?\s*-->\r?\n?/, '')
    }

    /**
     * The queue message as Flow 3 or Flow 6 sends it (synth): a message Flow 8 logged, with the comment cut back to the two values
     * Flows 3 and 6 write (idempotencyToken, ebeln). Flow 8 adds finalAttempt and retries.
     */
    static String asSentToQueue(String flow8Output) {
        def v = read(flow8Output)
        return replace(flow8Output, [idempotencyToken: v.idempotencyToken, ebeln: v.ebeln])
    }

    static boolean isUuid(Object s) {
        try { UUID.fromString(s.toString()); return true } catch (Exception e) { return false }
    }
}
