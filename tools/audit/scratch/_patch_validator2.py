from pathlib import Path
p=Path(r'C:\Users\tenfr\Documents\deepseek-harness\_validate_bilingual.py')
t=p.read_text(encoding='utf-8')
old="""        for m in LINK.finditer(line):
            d=m.group(1).strip()
"""
new="""        for m in LINK.finditer(line):
            d=m.group(1).strip()
            label=m.group(0).split('](',1)[0].lstrip('![')
"""
assert old in t
t=t.replace(old,new)
old2="""            if tl!=lang: issues.append(f'{rel}:{i}: wrong-language target {dest} -> {target}')
"""
new2="""            if tl!=lang:
                # Explicit cross-language references (e.g. "the Chinese version is [REPORT.zh-CN.md](...)") are allowed.
                expected_suffix = '.zh-CN.md' if tl=='zh' else '.en.md'
                if not label.endswith(expected_suffix):
                    issues.append(f'{rel}:{i}: wrong-language target {dest} -> {target}')
"""
assert old2 in t
t=t.replace(old2,new2)
p.write_text(t,encoding='utf-8')
print('validator updated')
