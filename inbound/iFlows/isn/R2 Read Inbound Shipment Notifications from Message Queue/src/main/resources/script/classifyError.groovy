import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ISN R2 - Classify Error (step of Exception Subprocess 1, after Log Exception and before Call standard retry handling).
 *
 * R3 rejects a duplicate notification with an error whose text starts 'Duplicate notification rejected' (checkDuplicate.groovy).
 * This step sets the property ISN_Duplicate to 'true' when that text is in the exception R2 caught or in any of its causes, else 'false'.
 * The router 'Max # of retries reached?' tests ${property.ISN_Duplicate} = 'true' and sends a duplicate to 'Set custom status'
 * (Duplicate Rejected) and an End: no retry, no DLQ.
 *
 * The exception is read from the property CamelExceptionCaught. Walking the causes keeps the check correct when the error
 * arrives wrapped by the ProcessDirect call.
 */
Message classifyError(Message message) {
    final String marker = 'Duplicate notification rejected'
    Object caught = message.getProperty('CamelExceptionCaught')
    Throwable t = (caught instanceof Throwable) ? (Throwable) caught : null
    boolean duplicate = false
    int depth = 0
    while (t != null && depth < 15) {
        String text = t.getMessage()
        if (text != null && text.contains(marker)) { duplicate = true; break }
        t = t.getCause()
        depth++
    }
    message.setProperty('ISN_Duplicate', duplicate ? 'true' : 'false')
    return message
}
