from pathlib import Path
p=Path(r'C:\Users\tenfr\Documents\deepseek-harness\_localize_links.py')
t=p.read_text(encoding='utf-8')
old="""        if SWITCHER.match(ln):
            out.append(ln); continue
"""
new="""        if ('**简体中文**' in ln and '[English]' in ln) or ('**English**' in ln and '[简体中文]' in ln):
            out.append(ln); continue
"""
assert old in t
p.write_text(t.replace(old,new),encoding='utf-8')
print('localizer patched to skip all switcher lines')
