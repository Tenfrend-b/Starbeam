import pathlib, gzip, hashlib, json, time, shutil
src=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
dst=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\benchmark-suite')
record_path=src.parent/'_imported_raw.json'
COMPRESS_THRESHOLD=2_000_000
def excluded(rel):
    p=rel.parts
    if p[0] in ('downloads','servers'): return 'thirdparty-runtime'
    if len(p)>=2 and p[0]=='harness' and p[1] in ('lib','out'): return 'tool-binary'
    if p[-1].endswith(('.class','.pyc')): return 'binary'
    if p[-1]=='.jar' and (('lib' in p) or ('out' in p)): return 'tool-binary'
    if '__pycache__' in p or 'classes' in p or (len(p)>=5 and p[0]=='results' and p[1]=='v1.1' and p[2]=='bench-round2' and p[3] in ('lib','out')): return 'tool-binary'
    return None
def sha(b): return hashlib.sha256(b).hexdigest()
records=[]; skipped={}; t=time.time()
for f in src.rglob('*'):
    if not f.is_file(): continue
    rel=f.relative_to(src); relpos=rel.as_posix()
    if (dst/rel).exists(): continue
    why=excluded(rel)
    if why:
        skipped[why]=skipped.get(why,0)+1; continue
    raw=f.read_bytes(); orig_size=len(raw); orig_sha=sha(raw); lines=raw.count(b'\n')
    target=(dst/rel).with_name((dst/rel).name+'.gz') if (rel.suffix.lower()=='.csv' and orig_size>COMPRESS_THRESHOLD) else dst/rel
    target.parent.mkdir(parents=True,exist_ok=True)
    if target.suffix.lower()=='.gz':
        with open(target,'wb') as out:
            with gzip.GzipFile(fileobj=out,mode='wb',compresslevel=6,mtime=0,filename='') as gz:
                gz.write(raw)
        mode='gzip'
    else:
        target.write_bytes(raw); mode='raw'
    st=target.stat()
    records.append({'repo_path':target.relative_to(dst.parent).as_posix(),'source_path':relpos,'storage':mode,'original_bytes':orig_size,'stored_bytes':st.st_size,'lines':lines,'sha256_original':orig_sha,'sha256_stored':sha(target.read_bytes()),'redacted':False})
record_path.write_text(json.dumps(records,ensure_ascii=False,indent=1),encoding='utf-8')
print('imported',len(records),'files in',round(time.time()-t,1),'s')
print('stored MB',round(sum(r['stored_bytes'] for r in records)/1e6,1),'original MB',round(sum(r['original_bytes'] for r in records)/1e6,1))
print('gzip files',sum(1 for r in records if r['storage']=='gzip'),'raw files',sum(1 for r in records if r['storage']=='raw'))
print('skipped',skipped)
