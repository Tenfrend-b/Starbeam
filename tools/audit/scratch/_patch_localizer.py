from pathlib import Path
p=Path(r'C:\Users\tenfr\Documents\deepseek-harness\_localize_links.py')
t=p.read_text(encoding='utf-8')
old="""    if new_target is None or new_target == target:
        return dest
    new_path = posixpath.relpath(new_target, posixpath.dirname(doc_rel) or '.')
"""
new="""    if new_target is None or new_target == target:
        # Large CSV raw files are stored as .csv.gz; repair links that still name the .csv.
        if not (ROOT / target).exists() and target.endswith('.csv') and (ROOT / (target + '.gz')).exists():
            target = target + '.gz'
            new_target = target
        else:
            return dest
    new_path = posixpath.relpath(new_target, posixpath.dirname(doc_rel) or '.')
"""
assert old in t
p.write_text(t.replace(old,new),encoding='utf-8')
print('patched',p)
