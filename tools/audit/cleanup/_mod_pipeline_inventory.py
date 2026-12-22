import pathlib,re
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
print('=== harness/src files referencing mods ===')
for p in sorted((root/'harness/src').rglob('*.java')):
    t=p.read_text(encoding='utf-8',errors='ignore')
    if re.search(r'Gc5|Northstar|AdAstra|BeyondOxygen|beyondoxygen|gc5|adastra|northstar',t):
        print(p.relative_to(root), len(t), '->', [x for x in ['Gc5Runner','NorthstarRunner','AdAstraRunner','BeyondOxygenRunner','MinCapExtra'] if x in t or x.replace('Runner','') in p.name])
print('\n=== harness/src files list with first line ===')
for p in sorted((root/'harness/src').rglob('*.java')):
    print(p.relative_to(root), p.stat().st_size)
print('\n=== mincap scripts ===')
for p in sorted((root/'results/kernel-mincap-all/scripts').iterdir()): print(p.name, p.stat().st_size)
print('\n=== notes files ===')
for p in sorted((root/'notes').iterdir()): print(p.name, p.stat().st_size)
