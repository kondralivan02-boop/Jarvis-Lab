"""Report leakage honestly; safety contains disclosed familiar regressions."""
import hashlib,json
from pathlib import Path
import brain_v1 as b
def grams(s):
    s=b.normalize(s);return {s[i:i+3] for i in range(len(s)-2)}
def main():
    b.verify_data();sets={s:b.read(s) for s in ['train','dev','frozen','safety','regression']}
    exact={};near={}
    train={b.normalize(r['text']) for r in sets['train']}
    for split in ['dev','frozen','safety','regression']:
        exact[split]=[r['text'] for r in sets[split] if b.normalize(r['text']) in train]
        pairs=[]
        for r in sets[split]:
            g=grams(r['text']);best=max(((len(g&grams(t))/max(1,len(g|grams(t))),t) for t in train),default=(0,''))
            if best[0]>=.85:pairs.append({'eval':r['text'],'train':best[1],'trigram_jaccard':best[0]})
        near[split]=pairs
    assert not exact['dev'] and not exact['frozen']
    old=json.loads((b.ROOT/'corpus.json').read_text());rows=[dict(text=t,capability=c,speech_act='UNKNOWN' if c=='ABSTAIN' else 'COMMAND') for c,v in old.items() for t in v['test']]
    baseline=b.baseline(rows);assert baseline['top1']==45 and baseline['candidates']==31 and baseline['correct_candidates']==28 and len(baseline['unsafe_false_proposals'])==3
    result={'exact_train_overlap':exact,'near_train_overlap_at_085':near,'v0_independent_inference_reproduction':baseline,
      'limitations':'All developer-authored; familiar safety examples and v0 heldout have been seen. NOT independent language validation. Do not delete difficult examples or tune after frozen eval.'}
    (b.OUT/'data_audit.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n');print(json.dumps({'exact_overlap_counts':{s:len(v) for s,v in exact.items()},'near_overlap_counts':{s:len(v) for s,v in near.items()},'original_v0':baseline},ensure_ascii=False))
if __name__=='__main__':main()
