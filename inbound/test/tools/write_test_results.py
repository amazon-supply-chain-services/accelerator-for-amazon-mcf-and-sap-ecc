#!/usr/bin/env python3
"""Write TEST_RESULTS.md from the JUnit XML of the last Gradle run.

Usage (from Test/):  ./gradlew test --rerun   then   python3 tools/write_test_results.py
Lists every test with its result and the fixtures it read (the "fixture:" lines the tests print), grouped by feature and class.
"""
import datetime, glob, os, re, xml.etree.ElementTree as ET

TEST = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
files = sorted(glob.glob(os.path.join(TEST, 'build/test-results/test/TEST-*.xml')))
if not files:
    raise SystemExit('no results: run ./gradlew test --rerun first')

ORDER = ['plan', 'shipment', 'isn', 'test']
TITLE = {'plan': 'Inbound Plan', 'shipment': 'Inbound Shipment', 'isn': 'Inbound Shipment Notification (ISN)', 'test': 'Harness and cross-flow checks'}
groups, total, failed, skipped, when = {}, 0, 0, 0, None
for f in files:
    suite = ET.parse(f).getroot()
    name = suite.get('name')
    pkg = name.split('.')[-2]
    feature = pkg if pkg in ('plan', 'shipment', 'isn') else 'test'
    when = max(when or '', suite.get('timestamp') or '')
    rows = []
    for case in suite.findall('testcase'):
        total += 1
        out = case.findtext('system-out') or ''
        fixtures = sorted(set(re.findall(r'fixture: (?:actual|synth)\s+(\S+)', out)))
        if case.find('failure') is not None or case.find('error') is not None:
            status = 'FAILED'; failed += 1
        elif case.find('skipped') is not None:
            status = 'SKIPPED'; skipped += 1
        else:
            status = 'passed'
        rows.append((case.get('name'), status, fixtures))
    groups.setdefault(feature, []).append((name.split('.')[-1], rows))

with open(os.path.join(TEST, 'TEST_RESULTS.md'), 'w', encoding='utf-8') as o:
    o.write('# Test results\n\n')
    o.write('Written by `tools/write_test_results.py` from the JUnit results of `./gradlew test --rerun`.\n\n')
    o.write('- Run: %s UTC\n- Tests: %d, failed: %d, skipped: %d\n\n' % ((when or '').replace('T', ' '), total, failed, skipped))
    o.write('What each layer proves, and what it cannot, is in [TEST_STRATEGY.md](TEST_STRATEGY.md).\n\n')
    for feature in ORDER:
        if feature not in groups:
            continue
        o.write('## %s\n\n' % TITLE[feature])
        for cls, rows in groups[feature]:
            n_ok = sum(1 for r in rows if r[1] == 'passed')
            o.write('### %s (%d of %d passed)\n\n' % (cls, n_ok, len(rows)))
            if cls == 'IflowWiringTest':
                bad = [r for r in rows if r[1] != 'passed']
                o.write('%d static checks over every Plan and Shipment .iflw.%s\n\n' % (len(rows), '' if not bad else ' Failed: ' + ', '.join(r[0] for r in bad)))
                continue
            o.write('| Test | Result | Fixtures read |\n|---|---|---|\n')
            for t, status, fx in rows:
                o.write('| %s | %s | %s |\n' % (t.replace('|', '/'), status, '<br>'.join('`%s`' % x for x in fx) or '-'))
            o.write('\n')
print('TEST_RESULTS.md: %d tests, %d failed' % (total, failed))
