import json, pathlib, posixpath, re

ROOT = pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
MAP = json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))

# Full language groups: zh file <-> en file
groups = {}
for e in MAP:
    if e['source_lang'] == 'zh':
        groups[e['source']] = e['target']  # zh -> en
rev = {v:k for k,v in groups.items()}

def lang_of(rel):
    if rel in groups: return 'zh'
    if rel in rev: return 'en'
    return None

def switch_target(rel, lang):
    if lang == 'zh':
        if rel in groups: return rel
        if rel in rev: return rev[rel]
    else:
        if rel in rev: return rel
        if rel in groups: return groups[rel]
    return rel

SWITCHER = re.compile(r'^\s*(?:\*\*简体中文\*\*\s*\|\s*\[English\]|\[简体中文\]\s*\|\s*\*\*English\*\*|\*\*English\*\*\s*\|\s*\[简体中文\])')
LINK = re.compile(r'(!?\[[^\]]*\]\()([^)]+)(\))')

def rewrite_dest(dest, doc_rel, doc_lang):
    # Split off a Markdown link title (rare) and angle brackets.
    s = dest.strip()
    angle = s.startswith('<') and '>' in s
    if angle:
        inner, rest = s[1:].split('>',1)
    else:
        m = re.match(r'^(\S+)(.*)$', s)
        if not m: return dest
        inner, rest = m.group(1), m.group(2)
    path_part, sep, anchor = inner.partition('#')
    if not path_part or '://' in path_part or path_part.startswith('mailto:') or path_part.startswith('/'):
        return dest
    target = posixpath.normpath(posixpath.join(posixpath.dirname(doc_rel), path_part))
    new_target = None
    if target == 'CHANGELOG.md':
        new_target = 'CHANGELOG.zh-CN.md' if doc_lang == 'zh' else 'CHANGELOG.en.md'
    elif lang_of(target) is not None:
        new_target = switch_target(target, doc_lang)
    if new_target is None or new_target == target:
        # Large CSV raw files are stored as .csv.gz; repair links that still name the .csv.
        if not (ROOT / target).exists() and target.endswith('.csv') and (ROOT / (target + '.gz')).exists():
            target = target + '.gz'
            new_target = target
        else:
            return dest
    new_path = posixpath.relpath(new_target, posixpath.dirname(doc_rel) or '.')
    new_inner = new_path + (('#' + anchor) if sep else '')
    if angle: new_inner = '<' + new_inner + '>'
    return new_inner + rest

def process(doc_rel, dry=False):
    lang = lang_of(doc_rel)
    if lang is None: return None
    p = ROOT / doc_rel
    raw = p.read_text(encoding='utf-8', newline='') if hasattr(p, 'read_text') else None
    # read_text cannot pass newline in older Python; use open
    with open(p, encoding='utf-8', newline='') as f: raw = f.read()
    lines = raw.splitlines(keepends=True)
    out = []
    fence = None
    changed = 0
    for ln in lines:
        stripped = ln.lstrip()
        if fence is None and (stripped.startswith('```') or stripped.startswith('~~~')):
            fence = stripped[:3]; out.append(ln); continue
        if fence is not None:
            if stripped.startswith(fence): fence = None
            out.append(ln); continue
        if ('**简体中文**' in ln and '[English]' in ln) or ('**English**' in ln and '[简体中文]' in ln):
            out.append(ln); continue
        def repl(m):
            nonlocal changed
            prefix, dest, suffix = m.groups()
            # Skip if inside an inline code span: odd number of backticks before the match
            if ln[:m.start()].count('`') % 2 == 1:
                return m.group(0)
            nd = rewrite_dest(dest, doc_rel, lang)
            if nd != dest: changed += 1
            return prefix + nd + suffix
        newln = LINK.sub(repl, ln)
        out.append(newln)
    if changed and not dry:
        with open(p, 'w', encoding='utf-8', newline='') as f: f.write(''.join(out))
    return changed

if __name__ == '__main__':
    import sys
    dry = '--dry' in sys.argv
    existing = [r for r in list(groups)+list(rev) if (ROOT/r).exists()]
    missing = [r for r in list(groups)+list(rev) if not (ROOT/r).exists()]
    print('existing bilingual docs', len(existing), 'missing', missing)
    total = 0
    for r in sorted(existing):
        n = process(r, dry=dry)
        if n: print(f'{n:3d} links -> {r}')
        total += n or 0
    print('total rewritten', total, '(dry-run)' if dry else '')
