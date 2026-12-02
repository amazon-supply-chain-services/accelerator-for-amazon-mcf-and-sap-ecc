import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ISN R3 step 8 - Build GetList Request (design Appendix A.1).
 * BAPI_DELIVERY_GETLIST for the delivery in property vbeln. Same request as Inbound Shipment Flow 2
 * (verified on ED3).
 */
Message buildDeliveryRequest(Message message) {
    def vbeln = (message.getProperty('vbeln') ?: '').toString()
    message.setBody("""<rfc:BAPI_DELIVERY_GETLIST xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <IS_DLV_DATA_CONTROL>
    <HEAD_STATUS>X</HEAD_STATUS>
    <HEAD_PARTNER>X</HEAD_PARTNER>
    <ITEM>X</ITEM>
    <ITEM_STATUS>X</ITEM_STATUS>
    <DOC_FLOW>X</DOC_FLOW>
  </IS_DLV_DATA_CONTROL>
  <IT_VBELN>
    <item><SIGN>I</SIGN><OPTION>EQ</OPTION><DELIV_NUMB_LOW>${vbeln}</DELIV_NUMB_LOW></item>
  </IT_VBELN>
</rfc:BAPI_DELIVERY_GETLIST>""".toString())
    message.setHeader('Content-Type', 'application/xml')
    return message
}
