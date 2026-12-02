#!/usr/bin/env python3
"""Print the steps of an .iflw in sequence-flow order, with script/function, adapter address and router conditions.

Usage: python3 tools/iflw_steps.py <flow folder>
A reading aid for writing the flow drivers (PlanFlows, ShipmentFlows); it changes nothing.
"""
import glob, re, sys, html

path = glob.glob(sys.argv[1].rstrip('/') + '/src/main/resources/scenarioflows/integrationflow/*.iflw')[0]
x = open(path, encoding='utf-8').read()

elems = {}
for m in re.finditer(r'<bpmn2:(\w+)\s([^>]*)>', x):
    kind, attrs = m.groups()
    i = re.search(r'\bid="([^"]+)"', attrs)
    if not i or kind in ('sequenceFlow', 'conditionExpression'):
        continue
    end = x.find('</bpmn2:%s>' % kind, m.end())
    inner = '' if attrs.endswith('/') or end < 0 else x[m.end():end]
    name = re.search(r'\bname="([^"]*)"', attrs)
    props = dict(re.findall(r'<key>([^<]*)</key>\s*<value>([^<]*)</value>', inner))
    elems[i.group(1)] = (kind, name.group(1) if name else i.group(1), props, attrs)

def label(eid):
    kind, name, p, attrs = elems.get(eid, ('?', eid, {}, ''))
    extra = ''
    if p.get('script'):
        extra = ' [%s:%s%s]' % (p['script'], p.get('scriptFunction', 'processData'), ' @' + p['scriptBundleId'] if p.get('scriptBundleId') else '')
    if kind == 'exclusiveGateway':
        d = re.search(r'default="([^"]*)"', attrs)
        extra = ' <router, default %s>' % (d.group(1) if d else '-')
    if p.get('processId'):
        extra = ' {process call %s}' % p['processId']
    return '%s%s' % (name, extra)

flows = re.findall(r'<bpmn2:sequenceFlow ([^>]*?)(?:/>|>(.*?)</bpmn2:sequenceFlow>)', x, re.S)
for attrs, inner in flows:
    s = re.search(r'sourceRef="([^"]*)"', attrs).group(1)
    t = re.search(r'targetRef="([^"]*)"', attrs).group(1)
    n = re.search(r'name="([^"]*)"', attrs)
    fid = re.search(r'id="([^"]*)"', attrs).group(1)
    c = re.search(r'<bpmn2:conditionExpression[^>]*>(.*?)</bpmn2:conditionExpression>', inner or '', re.S)
    cond = ('  IF ' + html.unescape(c.group(1)).strip()) if c else ''
    print('%-40s -> %-40s %s%s' % (label(s)[:80], label(t)[:80], ('(%s %s)' % (fid, n.group(1)) if n else ''), cond))
