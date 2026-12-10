"""Lists the English texts the apps can show, as translation keys: python tools/i18n_keys.py
Writes shared/i18n/_keys.txt (one key per line; {} marks a part that changes) and reports, for every
language table in shared/i18n, the keys it lacks. The changing parts come from "\\(x)" in Swift and
"$x" / "${x}" in Kotlin."""
import glob
import io
import json
import os
import re

BS = chr(92)
# The screens, plus the few core files whose messages reach the screen.
CORE = ['TaskRepository', 'ReminderEngine', 'RecurrenceCalculator', 'Format', 'Digest', 'Automations', 'RuleBasedExtractor',
        'CapturePipeline', 'ModelCatalog']
SOURCES = (['ios/App/*.swift', 'ios/Packages/RelayDesign/Sources/**/*.swift', 'app/src/main/java/app/spillway/ui/*.kt',
            'app/src/main/java/app/spillway/notifications/*.kt', 'app/src/main/java/app/spillway/audio/*.kt',
            'design/src/main/kotlin/**/*.kt']
           + ['ios/Packages/SpillwayCore/Sources/**/%s.swift' % n for n in CORE]
           + ['core/src/main/kotlin/**/%s.kt' % n for n in CORE] + ['app/src/main/java/**/%s.kt' % n for n in CORE])
# Texts put together from several pieces in code, which the scan below cannot see whole.
EXTRA = ['{} · {} OPEN · {} IN HAND', '{} · {} COMING UP', '{} · {} open · {} in hand', '{} · {} coming up',
         '{} – {}', 'Undo. {}']
# Not shown to people: identifiers, SQL, log lines, prompts for the model, file names.
SKIP = re.compile(r'(://|^[a-z0-9_.\-/]+$|^[A-Z0-9_]+$|SELECT |INSERT |UPDATE |DELETE |CREATE |PRAGMA|WHERE |'
                  r'^\s*[{\[<](?!})|\(\?|\[bsdw]|%[0-9.]*[sdf@]|\.json|\.gguf|\.bin|Bearer |application/|^#|^-|^\W*$)')


def literals(s, kotlin):
    """Yields each string literal with its changing parts replaced by {}."""
    i = 0
    while True:
        i = s.find('"', i)
        if i < 0:
            return
        if s.startswith('"""', i):
            end = s.find('"""', i + 3)
            i = len(s) if end < 0 else end + 3
            continue
        out, i = [], i + 1
        while i < len(s) and s[i] != '"' and s[i] != '\n':
            if not kotlin and s[i] == BS and s[i + 1] == '(' or kotlin and s[i] == '$' and s[i + 1] == '{':
                depth, i = 1, i + 2
                while depth and i < len(s):
                    if s[i] == '"':  # a nested literal inside the interpolation
                        i += 1
                        while s[i] != '"':
                            i += 2 if s[i] == BS else 1
                    depth += s[i] in '({'
                    depth -= s[i] in ')}'
                    i += 1
                out.append('{}')
            elif kotlin and s[i] == '$' and (s[i + 1].isalpha() or s[i + 1] == '_'):
                i += 1
                while i < len(s) and (s[i].isalnum() or s[i] == '_'):
                    i += 1
                out.append('{}')
            elif s[i] == BS:
                out.append({'n': '\n', 't': ' ', '"': '"', BS: BS, '$': '$'}.get(s[i + 1], s[i + 1]))
                i += 2
            else:
                out.append(s[i])
                i += 1
        i += 1
        yield ''.join(out)


# Files whose strings are for the parser or the AI model, not for people.
INTERNAL = re.compile(r'(DecisionTrainer|DecisionClassifier|TaskSplitter|TemporalParser|LlmExtractionPrompt|LlmExtractor|'
                      r'Tool|CoreTools|PlatformTools|ResearchTools|BriefBuilder|MessageDrafter|RelayIcons|TitleMaker|'
                      r'TextMatch|Purchase\w*|Providers?|\w+Provider|Json\w*|Hash\w*|Sanitizer|Redactor)\.(kt|swift)$')


def keys():
    found = set(EXTRA)
    for pattern in SOURCES:
        for f in glob.glob(pattern, recursive=True):
            if INTERNAL.search(f):
                continue
            s = io.open(f, encoding='utf-8').read()
            s = re.sub(r'(?m)^\s*(//|\*|/\*).*$', '', s)  # comment lines
            for lit in literals(s, f.endswith('.kt')):
                t = lit.strip()
                if len(re.sub(r'[^A-Za-z]', '', t.replace('{}', ''))) < 2 or SKIP.search(t) or '\n' in t:
                    continue
                if ' ' not in t and not re.fullmatch(r'[A-Z][a-z]+[.…:]?', t):  # one word: only a capitalised label
                    continue
                found.add(t)
    return sorted(found, key=lambda k: (k.lower(), k))


if __name__ == '__main__':
    all_keys = keys()
    io.open('shared/i18n/_keys.txt', 'w', encoding='utf-8', newline='\n').write('\n'.join(all_keys) + '\n')
    print(len(all_keys), 'keys,', sum(len(k) for k in all_keys), 'characters')
    for f in sorted(glob.glob('shared/i18n/*.json')):
        table = json.load(io.open(f, encoding='utf-8'))
        missing = [k for k in all_keys if not table.get(k)]
        print(os.path.basename(f), len(table), 'entries,', len(missing), 'keys without a translation')
