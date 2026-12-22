import pathlib
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite\harness\src\main\java\bench')
for n in ['CadenceProbe.java','Caps.java','RaisedInsights.java','Main.java','Summary.java']:
    t=(root/n).read_text(encoding='utf-8').splitlines()
    print('\n===',n,'===')
    for l in t[:28]: print(l)
