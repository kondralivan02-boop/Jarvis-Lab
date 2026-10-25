"""Residual nonlinear char-ngram MLP: generalizes across positions with v0 features.
Own random weights. Separate trainable linear residual + tanh hidden32 and two heads.
No teacher, no pretrained weights. Dataset remains the previously frozen v1 splits.
"""
import argparse,hashlib,json,resource,time,functools
from pathlib import Path
import numpy as np
import brain_v1 as b
ROOT=Path(__file__).resolve().parent;OUT=ROOT/'v2';DIM=1536
@functools.lru_cache(maxsize=2048)
def feature(ids):
    text=''.join(b.VOCAB[i-1] for i in ids if i)
    # Same bounded normalizer and FNV-1a char2-4 family as v0; weights are new.
    z='^'+text+'$';v=np.zeros(DIM)
    for n in range(2,5):
        for i in range(len(z)-n+1):
            h=2166136261
            for c in z[i:i+n]:h=((h^ord(c))*16777619)&0xffffffff
            v[h%DIM]+=1
    return v/max(float(np.linalg.norm(v)),1e-12)
def features(x):return np.stack([feature(tuple(v)) for v in x])
class Network:
    def __init__(self,seed=20261018):
        r=np.random.default_rng(seed)
        self.p={'hidden':r.normal(0,.035,(DIM,32)),'hidden_bias':np.zeros(32),
                'cap':r.normal(0,.035,(32,len(b.CAPS))),'cap_bias':np.zeros(len(b.CAPS)),
                'act':r.normal(0,.035,(32,len(b.ACTS))),'act_bias':np.zeros(len(b.ACTS)),
                'cap_residual':np.zeros((DIM,len(b.CAPS))),'act_residual':np.zeros((DIM,len(b.ACTS)))}
    def forward(self,x,cache=False):
        f=features(x);h=np.tanh(f@self.p['hidden']+self.p['hidden_bias'])
        a=h@self.p['cap']+self.p['cap_bias']+f@self.p['cap_residual']
        c=h@self.p['act']+self.p['act_bias']+f@self.p['act_residual']
        return (a,c,(f,h)) if cache else (a,c)
    def loss_grad(self,x,y,a):
        cap,act,(f,h)=self.forward(x,True);g={};dh=np.zeros_like(h);loss=0
        for name,logit,target in [('cap',cap,y),('act',act,a)]:
            p=b.softmax(logit);loss-=np.log(p[np.arange(len(x)),target]+1e-12).mean()
            p[np.arange(len(x)),target]-=1;p/=len(x)
            g[name]=h.T@p;g[name+'_bias']=p.sum(0);g[name+'_residual']=f.T@p;dh+=p@self.p[name].T
        dz=dh*(1-h*h);g['hidden']=f.T@dz;g['hidden_bias']=dz.sum(0)
        return float(loss),g
    def export(self):
        ps={}
        for k,v in self.p.items():
            scale=max(float(abs(v).max())/127,1e-9)
            ps[k]={'shape':list(v.shape),'scale':scale,'values':np.clip(np.rint(v/scale),-127,127).astype(np.int8).reshape(-1).tolist()}
        return dict(format='jarvislab-charhash-residual-mlp-int8-v2',dimension=DIM,hidden=32,
                    vocab=b.VOCAB,length=b.LENGTH,capabilities=b.CAPS,speech_acts=b.ACTS,
                    never_grants_authority=True,parameters=ps)
    @classmethod
    def from_export(cls,d):
        if d.get('format')!='jarvislab-charhash-residual-mlp-int8-v2' or d.get('capabilities')!=b.CAPS or d.get('speech_acts')!=b.ACTS or d.get('dimension')!=DIM or d.get('hidden')!=32:raise ValueError('MODEL_SCHEMA')
        m=cls()
        for k,v in m.p.items():
            p=d['parameters'][k]
            if p['shape']!=list(v.shape) or len(p['values'])!=v.size or not 0<p['scale']<100 or not np.isfinite(p['scale']):raise ValueError('MODEL_SHAPE')
            a=np.array(p['values'],dtype=float)
            if not np.isfinite(a).all() or (abs(a)>127).any() or (a!=np.rint(a)).any():raise ValueError('MODEL_VALUES')
            m.p[k]=a.reshape(v.shape)*p['scale']
        return m
def train():
    rows=b.read('train');x=b.encode([r['text'] for r in rows]);y=np.array([b.CAPS.index(r['capability']) for r in rows]);a=np.array([b.ACTS.index(r['speech_act']) for r in rows])
    m=Network();rng=np.random.default_rng(20261018);first={k:np.zeros_like(v) for k,v in m.p.items()};second={k:np.zeros_like(v) for k,v in m.p.items()};step=0;curve=[]
    for ep in range(160):
        order=rng.permutation(len(x));losses=[]
        for j in range(0,len(x),32):
            ids=order[j:j+32];loss,g=m.loss_grad(x[ids],y[ids],a[ids]);losses.append(loss);step+=1
            for k in m.p:
                first[k]=.9*first[k]+.1*g[k];second[k]=.999*second[k]+.001*g[k]**2
                m.p[k]-=.004*(first[k]/(1-.9**step))/(np.sqrt(second[k]/(1-.999**step))+1e-8)
        if ep%40==0 or ep==159:curve.append(dict(epoch=ep+1,loss=float(np.mean(losses))))
    return m,curve
def main():
    p=argparse.ArgumentParser();p.add_argument('command',choices=['train','verify','eval','benchmark','infer']);p.add_argument('--text');args=p.parse_args();b.verify_data();OUT.mkdir(exist_ok=True)
    path=OUT/'model-int8.json'
    if args.command=='train':
        st=time.perf_counter();m,curve=train();q=m.export();qm=Network.from_export(q);best=None
        for threshold in [.7,.8,.9,.95,.98,.99,.995,.999,.9999]:
            for margin in [.2,.3,.4]:
                dev=b.metrics(qm,b.read('dev'),threshold,margin)
                if dev['unsafe_false_proposals'] or dev['candidate_precision']<.95:continue
                score=(dev['correct_candidates'],threshold,margin)
                if best is None or score>best[0]:best=(score,threshold,margin)
        q['threshold'],q['margin_threshold']=(best[1],best[2]) if best else (.9999,.4)
        q['dev_gate_found']=best is not None
        raw=(json.dumps(q,separators=(',',':'))+'\n').encode();path.write_bytes(raw)
        manifest=dict(seed=20261018,epochs=160,architecture='charhash1536 -> tanh32 + linear residual; capability12 / speech_act7',parameters=sum(v.size for v in m.p.values()),numpy=np.__version__,training_seconds=time.perf_counter()-st,peak_host_rss_kib=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,model_bytes=len(raw),model_sha256=hashlib.sha256(raw).hexdigest(),threshold=q['threshold'],margin_threshold=q['margin_threshold'],dev_gate_found=best is not None,curve=curve,provenance='Own weights trained from seed, no external data/teacher/pretrained model',quantization='symmetric INT8 per tensor; JSON format with float scales')
        (OUT/'model_manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print(json.dumps(manifest,indent=2));return
    artifact=json.loads(path.read_text());m=Network.from_export(artifact);t=artifact['threshold'];margin=artifact['margin_threshold']
    if args.command=='verify':
        manifest=json.loads((OUT/'model_manifest.json').read_text());assert hashlib.sha256(path.read_bytes()).hexdigest()==manifest['model_sha256'];fresh,_=train();d=fresh.export()
        for k in ['threshold','margin_threshold','dev_gate_found']:d[k]=artifact[k]
        assert d==artifact;print('REPRODUCIBLE V2 INT8 EXPORT: PASS');return
    if args.command=='infer':print(json.dumps(b.predict(m,args.text or '',t,margin),ensure_ascii=False));return
    if args.command=='benchmark':
        text='пожалуйста прибавь громкость';times=[]
        for _ in range(20):b.predict(m,text,t,margin)
        cpu=time.process_time()
        for _ in range(200):
            st=time.perf_counter_ns();b.predict(m,text,t,margin);times.append((time.perf_counter_ns()-st)/1e6)
        batch=b.encode([text]*32);st=time.perf_counter_ns();m.forward(batch);batchms=(time.perf_counter_ns()-st)/1e6
        warm_cpu=time.process_time()-cpu
        cold=[]
        for _ in range(200):
            feature.cache_clear();st=time.perf_counter_ns();b.predict(m,text,t,margin);cold.append((time.perf_counter_ns()-st)/1e6)
        result=dict(platform='Linux host CPU, NOT Samsung A52',warm_feature_cache_p50_ms=float(np.median(times)),warm_feature_cache_p95_ms=float(np.quantile(times,.95)),uncached_raw_text_p50_ms=float(np.median(cold)),uncached_raw_text_p95_ms=float(np.quantile(cold,.95)),samples=200,batch32_repeated_input_ms=batchms,warm_cpu_seconds=warm_cpu,peak_process_rss_kib=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,weights_bytes=path.stat().st_size)
        (OUT/'benchmark.json').write_text(json.dumps(result,indent=2)+'\n');print(json.dumps(result,indent=2));return
    report={s:{'v0':b.baseline(b.read(s)),'v2':b.metrics(m,b.read(s),t,margin)} for s in ['dev','frozen','safety','regression']}
    f=report['frozen']['v2'];safe=report['safety']['v2'];dev=report['dev']['v2'];reg=report['regression']['v2']
    report['shadow_gate']={'pass_gate':artifact['dev_gate_found'] and dev['candidate_precision']>=.95 and f['candidate_precision']>=.95 and f['candidate_recall']>=.25 and not safe['unsafe_false_proposals'] and not reg['unsafe_false_proposals'],
      'requirements':'DEV selected; zero fixed safety/regression unsafe proposals; frozen precision>=.95 and recall>=.25; not independent external validation'}
    (OUT/'evaluation.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps({s:{k:v for k,v in r['v2'].items() if k!='confusion'} for s,r in report.items() if s!='shadow_gate'},ensure_ascii=False,indent=2));print('SHADOW_GATE',report['shadow_gate'])
if __name__=='__main__':main()
