package com.amazon.mcf.inbound.test

import groovy.xml.XmlSlurper as RealXmlSlurper

import static com.amazon.mcf.inbound.test.TestSupport.*

/** Read-only view of one .iflw for the static wiring checks: steps, scripts, {{params}}, adapter values, router conditions. */
class IflowModel {

    final String feature, key
    final File dir
    final def doc
    final String text
    final Properties params

    IflowModel(String feature, String key) {
        this.feature = feature; this.key = key
        this.dir = flow(feature, key)
        def f = iflw(feature, key)
        this.text = f.getText('UTF-8')
        this.doc = new RealXmlSlurper(false, false).parseText(text)
        this.params = parameters(feature, key)
    }

    String getName() { FLOWS[feature][key] }

    /** Names in {{...}} anywhere in the .iflw. */
    Set<String> placeholders() { (text =~ /\{\{([^}]+)\}\}/).collect { it[1] } as Set }

    String resolve(String v) { v.replaceAll(/\{\{([^}]+)\}\}/) { all, n -> params.getProperty(n) ?: "<undefined ${n}>" } }

    /** The value of an ifl:property key on an element. */
    static String prop(el, String k) { el.'bpmn2:extensionElements'.'ifl:property'.find { it.key.text() == k }?.value?.text() ?: '' }

    /** All values, resolved, of the ifl:property keys matching the pattern, anywhere in the flow. */
    Set<String> values(String keyPattern) {
        doc.'**'.findAll { it.name() == 'ifl:property' && it.key.text() ==~ keyPattern && it.value.text() }.collect { resolve(it.value.text()) } as Set
    }

    /** Script steps: [step, script, function, bundle]; bundle = the script collection (scriptBundleId), blank for the flow's own scripts. */
    List<Map> scriptSteps() {
        doc.'**'.findAll { it.name() == 'bpmn2:callActivity' && prop(it, 'script') }.collect {
            [step: it.@name.text(), script: prop(it, 'script'), function: prop(it, 'scriptFunction') ?: 'processData', bundle: prop(it, 'scriptBundleId')]
        }
    }

    File scriptFile(String name) { new File(dir, "src/main/resources/script/${name}") }

    /** Every router condition, as [router, flow, condition]. */
    List<Map> conditions() {
        def gws = doc.'**'.findAll { it.name() == 'bpmn2:exclusiveGateway' }.collectEntries { [(it.@id.text()): it.@name.text()] }
        doc.'**'.findAll { it.name() == 'bpmn2:sequenceFlow' && gws[it.@sourceRef.text()] && it.'bpmn2:conditionExpression'.text() }.collect {
            [router: gws[it.@sourceRef.text()], flow: it.@name.text(), condition: it.'bpmn2:conditionExpression'.text()]
        }
    }

    /** Property names some step of this flow sets: Content Modifier property rows and setProperty('x', ...) in its scripts. */
    Set<String> propertiesSet() {
        def names = [] as Set
        doc.'**'.findAll { it.name() == 'bpmn2:callActivity' }.each { st ->
            allRows(prop(st, 'propertyTable')).each { names << it.Name }
        }
        new File(dir, 'src/main/resources/script').listFiles()?.each { f ->
            (f.text =~ /setProperty\(\s*['"]([A-Za-z0-9_]+)['"]/).each { names << it[1] }
        }
        names
    }

    /** Header names some step of this flow sets: Content Modifier header rows and setHeader('x', ...) in its scripts. */
    Set<String> headersSet() {
        def names = [] as Set
        doc.'**'.findAll { it.name() == 'bpmn2:callActivity' }.each { st ->
            allRows(prop(st, 'headerTable')).each { names << it.Name }
        }
        new File(dir, 'src/main/resources/script').listFiles()?.each { f ->
            (f.text =~ /setHeader\(\s*['"]([A-Za-z0-9_\-]+)['"]/).each { names << it[1] }
        }
        names
    }
}
