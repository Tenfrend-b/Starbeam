import pathlib,re
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
for f in ['notes/thresholds.md','notes/live-setup.md']:
    t=(root/f).read_text(encoding='utf-8')
    print('====',f,'====')
    for i,l in enumerate(t.splitlines(),1):
        if re.search(r'(?i)31250|blocksPerRpm|maxDistributionBlocks|maxSealingPower|MAX_SEALER|oxygenSealerBlocksPerRpm|修改|编辑|改.*cap|cap.*改|recompil|重新编|patch|覆盖|替换',l):
            print(i,l[:300])
