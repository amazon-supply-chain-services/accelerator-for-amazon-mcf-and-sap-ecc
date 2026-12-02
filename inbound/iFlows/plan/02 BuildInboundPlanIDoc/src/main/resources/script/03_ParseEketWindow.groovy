/*
 * Flow 2 — BuildInboundPlanIDoc
 * Parse EKET response, capture EINDT, and compute the delivery window:
 * Sunday on/before the first delivery date to the Saturday 6 days later (one calendar week, Sunday to Saturday).
 * Source: design Appendix A.3 + C.3. Field is ETENR (not ETENS).
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import java.text.SimpleDateFormat
import java.util.Calendar

def Message processData(Message message) {
    def xml   = new XmlSlurper().parseText(message.getBody(String))
    def dates = []
    xml.DATA.item.each { item ->
        def fields = item.WA.text().trim().split('\\|')
        if (fields.size() >= 4) {
            def eindt = fields[3].trim()
            if (eindt) dates << eindt
        }
    }
    if (dates) {
        dates.sort()
        message.setProperty('eindt',     dates.first())
        message.setProperty('startTime', sundayBefore(dates.first()))
        message.setProperty('endTime',   saturdayAfter(dates.first()))
    }
    return message
}
def String sundayBefore(String d){ def c=Calendar.getInstance(); c.setTime(new SimpleDateFormat("yyyyMMdd").parse(d)); while(c.get(Calendar.DAY_OF_WEEK)!=Calendar.SUNDAY) c.add(Calendar.DATE,-1); return iso(c) }
def String saturdayAfter(String d){ def c=Calendar.getInstance(); c.setTime(new SimpleDateFormat("yyyyMMdd").parse(d)); while(c.get(Calendar.DAY_OF_WEEK)!=Calendar.SUNDAY) c.add(Calendar.DATE,-1); c.add(Calendar.DATE,6); return iso(c) }
def String iso(Calendar c){ String.format("%04d-%02d-%02dT00:00:00Z", c.get(Calendar.YEAR), c.get(Calendar.MONTH)+1, c.get(Calendar.DATE)) }