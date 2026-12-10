"""Routes on-screen text through tr(). Run after adding screens: python tools/i18n_wrap.py
Wraps the first argument of Text(...) and the string-literal arguments of a few other calls. Idempotent."""
import glob
import io
import re

BS = chr(92)


def skip_string(s, i):
    """i is at an opening quote; returns the index past the closing one, honouring \\( ) and ${ } nesting."""
    i += 1
    while s[i] != '"':
        if (s[i] == BS and s[i + 1] == '(') or (s[i] == '$' and s[i + 1] == '{'):
            depth, i = 1, i + 2
            while depth:
                if s[i] == '"':
                    i = skip_string(s, i)
                    continue
                depth += s[i] in '({'
                depth -= s[i] in ')}'
                i += 1
            continue
        if s[i] == BS:
            i += 1
        i += 1
    return i + 1


def first_arg_end(s, i):
    """Index of the top-level ',' or ')' that ends the argument starting at i."""
    depth = 0
    while i < len(s):
        ch = s[i]
        if ch == '"':
            i = skip_string(s, i)
            continue
        if ch in '([{':
            depth += 1
        elif ch in ')]}':
            if depth == 0:
                return i
            depth -= 1
        elif ch == ',' and depth == 0:
            return i
        i += 1
    return i


def wrap(s, opener, literal_only, kotlin):
    out, pos = [], 0
    for m in re.finditer(r'(?<![A-Za-z0-9_.])' + opener, s):
        j = m.end()
        if j < pos:
            continue
        if kotlin and s.startswith('text = ', j):
            j += 7
        end = first_arg_end(s, j)
        arg = s[j:end]
        if not arg.strip() or arg.lstrip().startswith(('tr(', 'raw(', 'verbatim:')) or '\n' in arg:
            continue
        if literal_only and not arg.startswith('"'):
            continue
        if re.match(r',\s*(style|format):', s[end:end + 12]):  # Text(date, style: .time)
            continue
        out.append(s[pos:j] + 'tr(' + arg + ')')
        pos = end
    out.append(s[pos:])
    return ''.join(out)


def run(files, kotlin):
    for f in files:
        s = io.open(f, encoding='utf-8', newline='').read()
        o = s
        s = wrap(s, r'Text\(', False, kotlin)
        if kotlin:
            s = wrap(s, r'showSnackbar\(', False, True)
            for op in (r'contentDescription = ', r'actionLabel = '):
                s = wrap(s, op, True, True)
            in_design = re.search(r'^package app\.spillway\.design\s*$', s, re.M)
            if s != o and 'import app.spillway.design.tr' not in s and not in_design:
                s = re.sub(r'(\r?\n)(import )', r'\1import app.spillway.design.tr\1\2', s, count=1)
        else:
            for op in (r'Button\(', r'Picker\(', r'Toggle\(', r'TextField\(', r'DatePicker\(', r'Label\(',
                       r'\.accessibilityLabel\(', r'\.accessibilityHint\(', r'\.accessibilityValue\('):
                s = wrap(s, op, True, False)
        if s != o:
            io.open(f, 'w', encoding='utf-8', newline='').write(s)
            print('wrapped', f)


if __name__ == '__main__':
    def g(p):
        return [f for f in glob.glob(p, recursive=True) if not f.endswith(('I18n.swift', 'I18n.kt'))]
    # Widgets and the share sheet do not link RelayDesign, so they stay English.
    run(g('ios/App/*.swift') + g('ios/Packages/RelayDesign/Sources/**/*.swift'), False)
    run(g('app/src/main/java/**/*.kt') + g('design/src/main/kotlin/**/*.kt'), True)
