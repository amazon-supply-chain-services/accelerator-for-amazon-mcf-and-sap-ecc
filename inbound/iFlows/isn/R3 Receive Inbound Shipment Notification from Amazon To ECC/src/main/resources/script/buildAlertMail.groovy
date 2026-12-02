import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ISN R3 - Build Mail (step of the local process Notify Alert, called by Park In DLQ after the notification is in the DLQ).
 *
 * One email for one functional rejection: a notification R3 parked in the DLQ (delivery not found or not readable,
 * a SKU on two delivery items, a bad updatedTime, a goods receipt SAP refused). The same contract as the UIB
 * Build Mail step: the property alertSend ('true' | 'false') for the router after this step, and for a mail the
 * headers CamelMailTo, CamelMailFrom and CamelEmailSubject and a text body. The notification payload is not put in the email.
 *
 * Properties read: ISN Alerts Enabled (a value of false sends nothing), ISN Alert Mail To (blank sends nothing),
 * ISN Alert Mail From, ISN Alert Subject Prefix, ISN DLQ Name, and from the run ISN_ErrorText, vbeln, ISN_ShipmentId,
 * ISN_NotificationId, ISN_UpdatedTime, ISN_DedupKey.
 */
Message buildAlertMail(Message message) {
    boolean enabled = p(message, 'ISN Alerts Enabled', 'true').toLowerCase() != 'false'
    String to = p(message, 'ISN Alert Mail To')
    boolean send = enabled && !to.isEmpty()
    message.setProperty('alertSend', send ? 'true' : 'false')
    if (!send) return message

    String delivery = p(message, 'vbeln')
    String prefix = p(message, 'ISN Alert Subject Prefix', '[UIB ISN]')
    String subject = prefix + ' Notification rejected' + (delivery ? ': delivery ' + delivery : '')

    StringBuilder body = new StringBuilder()
    body << 'An Inbound Shipment Notification was rejected and parked in the dead-letter queue'
    String dlq = p(message, 'ISN DLQ Name')
    if (dlq) body << ' ' << dlq
    body << '.\n\nReason:\n  ' << lines(p(message, 'ISN_ErrorText', 'not stated')) << '\n\n'
    body << 'Delivery:        ' << (delivery ?: '-') << '\n'
    body << 'Amazon shipment: ' << (p(message, 'ISN_ShipmentId') ?: '-') << '\n'
    body << 'NotificationId:  ' << (p(message, 'ISN_NotificationId') ?: '-') << '\n'
    body << 'updatedTime:     ' << (p(message, 'ISN_UpdatedTime') ?: '-') << '\n'
    body << 'Dedup key:       ' << (p(message, 'ISN_DedupKey') ?: '-') << '\n\n'
    body << 'The original notification is the body of the dead-letter queue message. No goods receipt was posted for it.\n'

    message.setHeader('CamelMailTo', to)
    message.setHeader('CamelMailFrom', p(message, 'ISN Alert Mail From'))
    message.setHeader('CamelEmailSubject', clip(subject.replaceAll(/[\r\n]+/, ' '), 200))
    message.setBody(body.toString())
    return message
}

private String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

// ' | ' separates the rows of a multi-row reason (ISN_ErrorText joins the SAP RETURN rows with it)
private String lines(String joined) { joined.split(/ \| /).collect { it.trim() }.findAll { it }.join('\n  ') }

private String clip(String s, int n) { s.length() > n ? s.substring(0, n - 3) + '...' : s }
