from pathlib import Path
lines=Path(r'C:\Users\tenfr\Documents\deepseek-harness\_validate_bilingual.py').read_text(encoding='utf-8').splitlines()
for i,l in enumerate(lines,1):
    if 35<=i<=80: print(i,l)
