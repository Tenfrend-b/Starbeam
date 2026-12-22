import json,pathlib
p=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json')
data=json.loads(p.read_text(encoding='utf-8'))
paths={x['source'] for x in data}
new=[('benchmark-suite/results/RAW_DATA.zh-CN.md','benchmark-suite/results/RAW_DATA.md')]
for zh,en in new:
    for src,dst,sl,tl in [(zh,en,'zh','en'),(en,zh,'en','zh')]:
        if src not in paths:
            data.append({'source':src,'target':dst,'source_lang':sl,'target_lang':tl,'exists':True})
p.write_text(json.dumps(data,ensure_ascii=False,indent=1),encoding='utf-8')
print('entries',len(data))
