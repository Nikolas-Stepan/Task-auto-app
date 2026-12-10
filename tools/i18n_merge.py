"""Adds translations from a JSON file to a language table: python tools/i18n_merge.py <language> <patch.json>
Refuses a translation whose number of {} gaps differs from its key."""
import io
import json
import sys

lang, patch = sys.argv[1], json.load(io.open(sys.argv[2], encoding='utf-8'))
path = 'shared/i18n/%s.json' % lang
try:
    table = json.load(io.open(path, encoding='utf-8'))
except IOError:
    table = {}
keys = set(io.open('shared/i18n/_keys.txt', encoding='utf-8').read().splitlines())
bad = [k for k, v in patch.items() if k not in keys or k.count('{}') != v.count('{}')]
assert not bad, bad
table.update(patch)
json.dump(table, io.open(path, 'w', encoding='utf-8', newline='\n'), ensure_ascii=False, indent=0, sort_keys=True)
print(lang, len(table), 'of', len(keys))
