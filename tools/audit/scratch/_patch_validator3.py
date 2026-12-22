from pathlib import Path
p=Path(r'C:\Users\tenfr\Documents\deepseek-harness\_validate_bilingual.py')
t=p.read_text(encoding='utf-8')
t=t.replace("            links.append((i,d))\n    for i,dest in links:","            links.append((i,d,label))\n    for i,dest,label in links:")
p.write_text(t,encoding='utf-8')
