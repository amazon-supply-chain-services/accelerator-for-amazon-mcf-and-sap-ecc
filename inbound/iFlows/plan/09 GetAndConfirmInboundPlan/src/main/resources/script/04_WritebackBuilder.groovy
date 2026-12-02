/*
 * Shared SAP writeback builder for the Inbound Plan flows (BAPI_PO_CHANGE on the PO header).
 * The same file ships in Flows 3, 4 and 5 (02_WritebackBuilder.groovy in Flow 3, 04_WritebackBuilder.groovy in
 * Flows 4 and 5); each Script step sets its Script Function:
 *   buildLock      (Flow 3)        F01 = IN_PROGRESS
 *   buildPlanId    (Flow 4, POST)  F02 = plan id, right after the create succeeded
 *   buildFailure   (Flow 4)        F01 = FAILURE, F16 = ||Submit failed...  (F02 stays as it is)
 *   buildSuccess   (Flow 5)        F01 = COMPLETE, F02 = plan id, F16 = status line, REF_1, item texts, block released
 *   buildTerminal  (Flow 5)        CONSTRAINT / TIMEOUT -> F01 = FAILURE, F02 kept; CLOSED -> F01 = CLOSED, F02 cleared;
 *                                  F16 = status line; block stays set
 * F16 (the status text) is one line, OpStatus|DocStatus|Reason, cut to 132 characters. Any '|' inside the reason becomes '/'.
 * Inputs (properties): ebeln, inboundPlanId, planOutcome, amazonReferenceId, lineItemMapJson,
 *   textIdAction, textIdPlanId, textIdLineItem, textIdStatusMsg, wbOpStatus, wbDocStatus, wbReason.
 * BAPI_PO_CHANGE reports problems in its RETURN table: each call is followed by the RFC receiver
 * (Transaction Commit = 1) and CheckBapiReturn.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper
import groovy.xml.MarkupBuilder

def String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

def Message write(Message message, Closure body) {
    def w = new StringWriter()
    def b = new MarkupBuilder(w)
    b.'rfc:BAPI_PO_CHANGE'('xmlns:rfc': 'urn:sap-com:document:sap:rfc:functions') { body.delegate = delegate; body(b) }
    message.setBody(w.toString())
    message.setHeader('Content-Type', 'application/xml')
    return message
}

// F16 text: OpStatus|DocStatus|Reason, one SAPscript line (max 132 characters)
def String statusLine(Message m) {
    def head = [p(m, 'wbOpStatus'), p(m, 'wbDocStatus')].join('|') + '|'
    def reason = p(m, 'wbReason').replace('|', '/')
    return head + reason.take(Math.max(0, 132 - head.length()))
}

// Flow 3: the pickup lock
def Message buildLock(Message message) {
    def ebeln = message.getProperty('ebeln')
    def f01Id = p(message, 'textIdAction', 'F01')
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POTEXTHEADER {
            item { TEXT_ID(f01Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE('IN_PROGRESS') }
        }
    }
}

// Flow 4, POST: the plan id, right after Amazon accepted the create
def Message buildPlanId(Message message) {
    def ebeln = message.getProperty('ebeln')
    def planId = p(message, 'inboundPlanId')
    if (!planId) throw new Exception("Writeback ${ebeln}: plan id is blank, ${p(message, 'textIdPlanId', 'F02')} not written")
    def f02Id = p(message, 'textIdPlanId', 'F02')
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POTEXTHEADER {
            item { TEXT_ID(f02Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(planId) }
        }
    }
}

// Flow 4, final submit error: F01 = FAILURE and the reason in F16; F02 and everything else stay as they are
def Message buildFailure(Message message) {
    def ebeln = message.getProperty('ebeln')
    def f01Id = p(message, 'textIdAction', 'F01')
    def f16Id = p(message, 'textIdStatusMsg', 'F16')
    def f16 = statusLine(message)
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POTEXTHEADER {
            item { TEXT_ID(f01Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE('FAILURE') }
            item { TEXT_ID(f16Id); LANGU('E'); FORMAT_COL('*'); TEXT_LINE(f16) }
        }
    }
}

// Flow 5, SUCCESS (CONFIRMED + COMPLETE)
def Message buildSuccess(Message message) {
    def ebeln     = message.getProperty('ebeln')
    def planId    = message.getProperty('inboundPlanId')
    def amazonRef = message.getProperty('amazonReferenceId')
    def f01Id     = p(message, 'textIdAction', 'F01')
    def f02Id     = p(message, 'textIdPlanId', 'F02')
    def f02ItemId = p(message, 'textIdLineItem', 'F02')
    def f16Id     = p(message, 'textIdStatusMsg', 'F16')
    def f16       = statusLine(message)
    def lines = new JsonSlurper().parseText(message.getProperty('lineItemMapJson') ?: '[]')
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POHEADER  { REF_1(amazonRef) }
        b.POHEADERX { REF_1('X') }
        b.POTEXTHEADER {
            item { TEXT_ID(f01Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE('COMPLETE') }
            item { TEXT_ID(f02Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(planId) }
            item { TEXT_ID(f16Id); LANGU('E'); FORMAT_COL('*'); TEXT_LINE(f16) }
        }
        b.POTEXTITEM {
            lines.each { ln -> item { PO_ITEM(ln.poItem); TEXT_ID(f02ItemId); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(ln.amazonLineItemId) } }
        }
        b.POITEM  { lines.each { ln -> item { PO_ITEM(ln.poItem); BLOCK_IND('') } } }
        b.POITEMX { lines.each { ln -> item { PO_ITEM(ln.poItem); BLOCK_IND('X') } } }
    }
}

// Flow 5, CONSTRAINT / CLOSED / TIMEOUT (terminal, block stays set; REF_1 and item texts are not written)
def Message buildTerminal(Message message) {
    def ebeln   = message.getProperty('ebeln')
    def planId  = message.getProperty('inboundPlanId')
    def outcome = message.getProperty('planOutcome')
    def f01Id   = p(message, 'textIdAction', 'F01')
    def f02Id   = p(message, 'textIdPlanId', 'F02')
    def f16Id   = p(message, 'textIdStatusMsg', 'F16')
    def f16     = statusLine(message)
    def f01Val  = (outcome == 'CLOSED') ? 'CLOSED' : 'FAILURE'
    def f02Val  = (outcome == 'CLOSED') ? '' : planId   // CLOSED clears F02 (plan dead); the others keep the plan id
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POTEXTHEADER {
            item { TEXT_ID(f01Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(f01Val) }
            item { TEXT_ID(f02Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(f02Val) }
            item { TEXT_ID(f16Id); LANGU('E'); FORMAT_COL('*'); TEXT_LINE(f16) }
        }
    }
}
