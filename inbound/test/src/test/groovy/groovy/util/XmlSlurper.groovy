package groovy.util

/**
 * Compatibility shim, as in the Amazon MCF + SAP ECC accelerator test harness.
 *
 * SAP CPI runs Groovy 2.4, where XmlSlurper is in groovy.util, so the flow scripts import groovy.util.XmlSlurper.
 * Groovy 3+ moved the class to groovy.xml.XmlSlurper and removed the old location. This subclass restores the old name,
 * delegating to the real class, so the unmodified scripts compile and run in the harness. Test source set only.
 */
class XmlSlurper extends groovy.xml.XmlSlurper {
    XmlSlurper() { super() }
    XmlSlurper(boolean validating, boolean namespaceAware) { super(validating, namespaceAware) }
    XmlSlurper(boolean validating, boolean namespaceAware, boolean allowDocTypeDeclaration) {
        super(validating, namespaceAware, allowDocTypeDeclaration)
    }
}
