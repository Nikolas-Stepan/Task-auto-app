"""Turns a translator's line file into a table: python tools/i18n_import.py <language> <file.txt> [key list]
The file has one translation per line, in the order of shared/i18n/_keys.txt; "-" leaves a text in English;
a line "=====N" says the next line is key number N, so a slip is caught where it happens."""
import io
import json
import sys

lang, path = sys.argv[1], sys.argv[2]
# The line file may follow an older key list (third argument); keys since removed are dropped.
keys = io.open(sys.argv[3] if len(sys.argv) > 3 else 'shared/i18n/_keys.txt', encoding='utf-8').read().splitlines()
live = set(io.open('shared/i18n/_keys.txt', encoding='utf-8').read().splitlines())
table, n, problems = {}, 0, []
for line in io.open(path, encoding='utf-8').read().splitlines():
    if line.startswith('====='):
        want = int(line[5:]) - 1
        if want != n:
            problems.append('before key %d (%r) there are %d lines, expected %d' % (want + 1, keys[want][:40], n, want))
            n = want
        continue
    if n >= len(keys):
        problems.append('extra line: %r' % line[:50])
        continue
    key = keys[n]
    n += 1
    if line.strip() in ('-', ''):
        continue
    if line.count('{}') != key.count('{}'):
        problems.append('key %d %r has %d gaps, translation %r has %d' % (n, key[:40], key.count('{}'), line[:40], line.count('{}')))
        continue
    if key in live:
        table[key] = line
if n != len(keys):
    problems.append('%d lines for %d keys' % (n, len(keys)))
print('\n'.join(problems[:30]) or 'aligned')
if not problems:
    json.dump(table, io.open('shared/i18n/%s.json' % lang, 'w', encoding='utf-8', newline='\n'), ensure_ascii=False, indent=0, sort_keys=True)
    print(lang, len(table), 'of', len(keys), 'translated')
