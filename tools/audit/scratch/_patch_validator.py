from pathlib import Path
p=Path(r'C:\Users\tenfr\Documents\deepseek-harness\_validate_bilingual.py')
t=p.read_text(encoding='utf-8')
old="""        for m in LINK.finditer(line):
            d=m.group(1).strip()
"""
new="""        if ('**简体中文**' in line and '[English]' in line) or ('**English**' in line and '[简体中文]' in line):
            continue
        for m in LINK.finditer(line):
            d=m.group(1).strip()
"""
assert old in t
p.write_text(t.replace(old,new),encoding='utf-8')
print('patched validator')
