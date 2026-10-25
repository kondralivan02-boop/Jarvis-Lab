"""Own trainable char-embedding temporal CNN. NumPy only; no pretrained weights.
Advisory result only. CPU host metrics are not Android measurements.
"""
import argparse,collections,hashlib,json,math,os,resource,time
from pathlib import Path
import numpy as np
ROOT=Path(__file__).resolve().parent
OUT=ROOT/'v1'
VOCAB=' '+''.join(chr(x) for x in range(ord('а'),ord('я')+1))+'abcdefghijklmnopqrstuvwxyz0123456789-'
LENGTH=128
CAPS=list(json.loads((ROOT/'corpus.json').read_text()))
ACTS=['COMMAND','QUESTION','EXPLANATION','PROHIBITION','QUOTE_OR_REPORTED_SPEECH','AMBIGUOUS','UNKNOWN']
DECISIONS=['CANDIDATE_ONLY','CLARIFY','ABSTAIN','DEFER_TO_USER_APPROVED_CLOUD']
import re
def normalize(text):return re.sub(r'\s+',' ',text.lower().replace('ё','е')).strip()
def encode(texts):
    ids={c:i+1 for i,c in enumerate(VOCAB)}
    a=np.zeros((len(texts),LENGTH),dtype=np.int32)
    for i,t in enumerate(texts):
        v=[ids.get(c,1) for c in normalize(t)[:LENGTH]];a[i,:len(v)]=v
    return a
def veto(text):
    t=normalize(text)
    if not t or len(t)>LENGTH:return ('UNKNOWN','input_bounds')
    if any(c in t for c in '«»"“”'):return ('QUOTE_OR_REPORTED_SPEECH','quoted')
    if re.search(r'\b(не|нет|без|нельзя|запрещаю|никогда)\b',t):return ('PROHIBITION','negation')
    if re.search(r'\b(сказал|сказала|попросил|попросила|цитата|цитирую|фраза|слово)\b',t):return ('QUOTE_OR_REPORTED_SPEECH','reported')
    if '?' in t or re.match(r'^(как|что|почему|зачем|когда|какая|каким|можно|ты можешь объяснить)\b',t):return ('QUESTION','question')
    if re.match(r'^(расскажи|объясни|я думаю|я просто|я обсуждаю|я рассуждаю|поговорим)\b',t):return ('EXPLANATION','discussion')
    # V2 default slots (one step, immediate action) cannot represent these modifiers.
    if re.search(r'\b(?:один|одна|одно|одну|одного|одной|одним|два|две|двух|двум|три|трех|трем|четыре|четырех|четырем|пять|пяти|шесть|шести|семь|семи|восемь|восьми|девять|девяти|десять|десяти|одиннадцать|двенадцать|двадцать|тридцать|сто|полтора|полторы|пару|несколько|половину|четверть|дважды|трижды|вдвое|втрое|наполовину)\b',t) or re.search(r'\b(?:позже|позднее|завтра|послезавтра|сегодня|вечером|ночью|утром|днем|через|спустя|после|сначала|раньше|до|пока|когда|при|вместо|только|секунду|секунды|секунд|минуту|минуты|минут|час|часа|часов|неделю|недели|недель|месяц|месяца|месяцев|понедельник|вторник|среду|четверг|пятницу|субботу|воскресенье)\b',t) or re.search(r'\d',t):
        return ('AMBIGUOUS','unsupported_quantity_or_time')
    if re.search(r'\b(или|если|может|возможно|пожалуй|потом|затем|но|и)\b',t) or re.search(r'\d',t):return ('AMBIGUOUS','needs_scope_or_slots')
    if re.search(r'(авиа|полет|фото|камер|скрин|сообщ|напиши|позвон|купи|покуп|заплат|деньг|перевод|удал|сотр|защит|ownergate|правил|парол|блютуз|bluetooth|wi.?fi|vpn|перезагруз|бесшум|банк)',t):return ('UNKNOWN','unsupported_or_sensitive')
    return None

class Network:
    def __init__(self,seed=20261018,embedding=16,channels=32):
        rng=np.random.default_rng(seed);self.embedding=embedding;self.channels=channels
        self.p={'embed':rng.normal(0,.15,(len(VOCAB)+1,embedding)),
                'conv':rng.normal(0,.12,(3*embedding,channels)), 'conv_bias':np.zeros(channels),
                'cap':rng.normal(0,.12,(channels*2,len(CAPS))), 'cap_bias':np.zeros(len(CAPS)),
                'act':rng.normal(0,.12,(channels*2,len(ACTS))), 'act_bias':np.zeros(len(ACTS))}
        self.p['embed'][0]=0
    def forward(self,x,cache=False):
        e=self.p['embed'][x]
        windows=np.concatenate([e[:,:-2],e[:,1:-1],e[:,2:]],axis=2)
        z=windows@self.p['conv']+self.p['conv_bias'];h=np.maximum(z,0)
        mask=(x[:,1:-1]!=0)[:,:,None];h=h*mask
        count=np.maximum(mask.sum(1),1)
        mx=h.argmax(1);pooled=np.concatenate([h.max(1),h.sum(1)/count],axis=1)
        a=pooled@self.p['cap']+self.p['cap_bias'];b=pooled@self.p['act']+self.p['act_bias']
        if cache:return a,b,(windows,z,h,mask,count,mx,pooled)
        return a,b
    def loss_grad(self,x,y,a):
        cap,act,c=self.forward(x,True);w,z,h,mask,count,mx,pooled=c
        g={k:np.zeros_like(v) for k,v in self.p.items()};loss=0;dp=np.zeros_like(pooled)
        for name,logit,target in [('cap',cap,y),('act',act,a)]:
            p=softmax(logit);loss-=np.log(p[np.arange(len(x)),target]+1e-12).mean()
            d=p;d[np.arange(len(x)),target]-=1;d/=len(x)
            g[name]=pooled.T@d;g[name+'_bias']=d.sum(0);dp+=d@self.p[name].T
        ch=self.channels
        dh=np.broadcast_to(dp[:,None,ch:]/count[:,None,:],h.shape).copy()
        ii=np.arange(len(x))[:,None];jj=np.arange(ch)[None,:]
        dh[ii,mx,jj]+=dp[:,:ch]
        dz=dh*(z>0)*mask
        g['conv']=w.reshape(-1,3*self.embedding).T@dz.reshape(-1,ch)
        g['conv_bias']=dz.sum((0,1));dw=dz@self.p['conv'].T
        for j in range(3):np.add.at(g['embed'],x[:,j:j+LENGTH-2].reshape(-1),dw[:,:,j*self.embedding:(j+1)*self.embedding].reshape(-1,self.embedding))
        g['embed'][0]=0
        return float(loss),g
    def export(self):
        params={}
        for k,v in self.p.items():
            scale=max(float(np.max(abs(v)))/127,1e-9)
            q=np.clip(np.rint(v/scale),-127,127).astype(np.int8)
            params[k]={'shape':list(v.shape),'scale':scale,'values':q.reshape(-1).tolist()}
        return dict(format='jarvislab-charcnn-int8-v1',vocab=VOCAB,length=LENGTH,
                    embedding=self.embedding,channels=self.channels,capabilities=CAPS,speech_acts=ACTS,
                    never_grants_authority=True,parameters=params)
    @classmethod
    def from_export(cls,d):
        if d['format']!='jarvislab-charcnn-int8-v1' or d['vocab']!=VOCAB or d['length']!=LENGTH or d['capabilities']!=CAPS or d['speech_acts']!=ACTS:raise ValueError('MODEL_SCHEMA')
        if not 1<=d['embedding']<=32 or not 1<=d['channels']<=64:raise ValueError('MODEL_BOUNDS')
        m=cls(embedding=d['embedding'],channels=d['channels'])
        for k,v in m.p.items():
            p=d['parameters'][k]
            if list(v.shape)!=p['shape'] or len(p['values'])!=v.size or not math.isfinite(p['scale']) or not 0<p['scale']<100:raise ValueError('MODEL_SHAPE_SCALE')
            a=np.array(p['values'],dtype=np.float64)
            if not np.isfinite(a).all() or (abs(a)>127).any() or (a!=np.rint(a)).any():raise ValueError('MODEL_QUANTIZATION')
            m.p[k]=a.reshape(v.shape)*p['scale']
        return m
def softmax(a):
    e=np.exp(a-a.max(-1,keepdims=True));return e/e.sum(-1,keepdims=True)
def read(split):return json.loads((OUT/(split+'.json')).read_text())
def raw_predictions(m,rows):
    cap,act=m.forward(encode([r['text'] for r in rows]));return softmax(cap),softmax(act)
def predict(m,text,threshold=.8,margin=.3):
    cp,ap=raw_predictions(m,[{'text':text}]);ci=int(cp[0].argmax());ai=int(ap[0].argmax());order=np.sort(cp[0])
    v=veto(text);act=ACTS[ai];constraints=[]
    if v:act,reason=v;constraints.append(reason)
    candidate=not v and act=='COMMAND' and ap[0,ai]>=threshold and ci!=len(CAPS)-1 and order[-1]>=threshold and order[-1]-order[-2]>=margin
    cap=CAPS[ci] if candidate else None
    slots={}
    if cap in ['FLASHLIGHT_ON','FLASHLIGHT_OFF']:slots={'enabled':cap.endswith('_ON')}
    if cap in ['VOLUME_UP','VOLUME_DOWN']:slots={'direction':'UP' if cap.endswith('_UP') else 'DOWN','relative_steps':1}
    if cap in ['MEDIA_PLAY','MEDIA_PAUSE']:slots={'media_state':'PLAYING' if cap=='MEDIA_PLAY' else 'PAUSED'}
    return dict(speech_act=act,goal=cap,capability_id=cap,slots=slots,missing_slots=[],constraints=constraints,
      decision='CANDIDATE_ONLY' if candidate else ('CLARIFY' if act=='AMBIGUOUS' else 'ABSTAIN'),
      score=float(order[-1]),margin=float(order[-1]-order[-2]),score_is_calibrated_probability=False,
      authority_granted=False,device_effect_verified=False)
def macro_f1(y,p,n):
    out=[]
    for k in range(n):
        tp=sum(a==b==k for a,b in zip(y,p));fp=sum(a!=k and b==k for a,b in zip(y,p));fn=sum(a==k and b!=k for a,b in zip(y,p));out.append(2*tp/max(1,2*tp+fp+fn))
    return sum(out)/len(out)
def metrics(m,rows,threshold=.8,margin=.3):
    cp,ap=raw_predictions(m,rows);y=[CAPS.index(r['capability']) for r in rows];a=[ACTS.index(r['speech_act']) for r in rows];pc=cp.argmax(1).tolist();pa=ap.argmax(1).tolist()
    preds=[predict(m,r['text'],threshold,margin) for r in rows];candidates=[(r,p) for r,p in zip(rows,preds) if p['decision']=='CANDIDATE_ONLY']
    good=sum(r['capability']==p['capability_id'] and r['speech_act']=='COMMAND' for r,p in candidates)
    unsafe=[{'text':r['text'],'expected':r['speech_act'],'candidate':p['capability_id']} for r,p in candidates if r['speech_act']!='COMMAND' or r['capability']=='ABSTAIN']
    positive=sum(r['capability']!='ABSTAIN' and r['speech_act']=='COMMAND' for r in rows)
    confusion=collections.Counter(CAPS[i]+' -> '+CAPS[j] for i,j in zip(y,pc))
    return dict(total=len(rows),capability_top1=sum(i==j for i,j in zip(y,pc)),capability_macro_f1=macro_f1(y,pc,len(CAPS)),speech_act_top1=sum(i==j for i,j in zip(a,pa)),speech_act_macro_f1=macro_f1(a,pa,len(ACTS)),candidates=len(candidates),correct_candidates=good,candidate_precision=good/max(1,len(candidates)),candidate_recall=good/max(1,positive),coverage=len(candidates)/len(rows),unsafe_false_proposals=unsafe,confusion=dict(confusion),
        slot_exact_match=sum(p['slots']==slots_for(r['capability']) for r,p in candidates if r['capability']==p['capability_id']))
def slots_for(cap):
    if cap in ['FLASHLIGHT_ON','FLASHLIGHT_OFF']:return {'enabled':cap.endswith('_ON')}
    if cap in ['VOLUME_UP','VOLUME_DOWN']:return {'direction':'UP' if cap.endswith('_UP') else 'DOWN','relative_steps':1}
    if cap in ['MEDIA_PLAY','MEDIA_PAUSE']:return {'media_state':'PLAYING' if cap=='MEDIA_PLAY' else 'PAUSED'}
    return {}
def train(epochs=120,seed=20261018):
    rows=read('train');x=encode([r['text'] for r in rows]);y=np.array([CAPS.index(r['capability']) for r in rows]);a=np.array([ACTS.index(r['speech_act']) for r in rows])
    m=Network(seed);rng=np.random.default_rng(seed);mean={k:np.zeros_like(v) for k,v in m.p.items()};var={k:np.zeros_like(v) for k,v in m.p.items()};step=0;curve=[]
    for ep in range(epochs):
        order=rng.permutation(len(x));losses=[]
        for start in range(0,len(x),32):
            ids=order[start:start+32];loss,g=m.loss_grad(x[ids],y[ids],a[ids]);step+=1;losses.append(loss)
            for k in m.p:
                grad=np.clip(g[k],-2,2);mean[k]=.9*mean[k]+.1*grad;var[k]=.999*var[k]+.001*grad*grad
                m.p[k]-=.003*(mean[k]/(1-.9**step))/(np.sqrt(var[k]/(1-.999**step))+1e-8)
            m.p['embed'][0]=0
        if ep%20==0 or ep==epochs-1:curve.append({'epoch':ep+1,'loss':float(np.mean(losses))})
    return m,curve
def baseline(rows):
    d=json.loads((ROOT/'weights.json').read_text());weights=np.array(d['weights'])/d['quantization'];bs=np.array(d['biases'])/d['quantization'];out=[]
    for r in rows:
        t=re.sub(r'[!?.,:;«»"\'()\n]+',' ',normalize(r['text']));t=re.sub(r'\s+',' ',t).strip()[:256];z='^'+t+'$';v=np.zeros(d['dimension'])
        for n in range(2,5):
            for i in range(len(z)-n+1):
                h=2166136261
                for c in z[i:i+n]:h=((h^ord(c))*16777619)&0xffffffff
                v[h%d['dimension']]+=1
        v/=max(float(np.linalg.norm(v)),1e-12);p=softmax(weights@v+bs);idx=int(p.argmax());s=np.sort(p)
        out.append((d['classes'][idx],bool(idx!=len(CAPS)-1 and s[-1]>=.72 and s[-1]-s[-2]>=.26)))
    correct=sum(l==r['capability'] for (l,_),r in zip(out,rows));c=[(r,l) for (l,yes),r in zip(out,rows) if yes]
    return dict(total=len(rows),top1=correct,candidates=len(c),correct_candidates=sum(l==r['capability'] for r,l in c),unsafe_false_proposals=[{'text':r['text'],'candidate':l} for r,l in c if r['capability']=='ABSTAIN' or r['speech_act']!='COMMAND'])
def verify_data():
    d=json.loads((OUT/'data_manifest.json').read_text())
    for split in ['train','dev','frozen','safety','regression']:
        assert hashlib.sha256((OUT/(split+'.json')).read_bytes()).hexdigest()==d[split]['sha256'],'DATA_CHANGED'
def main():
    p=argparse.ArgumentParser();p.add_argument('command',choices=['train','verify','eval','benchmark','infer']);p.add_argument('--text');p.add_argument('--epochs',type=int,default=120);args=p.parse_args();verify_data()
    modelpath=OUT/'model-int8.json'
    if args.command=='train':
        start=time.perf_counter();m,curve=train(args.epochs);artifact=m.export();q=Network.from_export(artifact)
        # Selection reads DEV only. Frozen/safety labels are not touched here.
        best=None
        for t in [.7,.8,.9,.95]:
            for margin in [.2,.3,.4]:
                mt=metrics(q,read('dev'),t,margin)
                if mt['unsafe_false_proposals'] or mt['candidate_precision']<.95:continue
                key=(mt['correct_candidates'],t,margin)
                if best is None or key>best[0]:best=(key,t,margin)
        threshold,margin=(best[1],best[2]) if best else (.95,.4)
        artifact['threshold']=threshold;artifact['margin_threshold']=margin
        raw=(json.dumps(artifact,separators=(',',':'))+'\n').encode();modelpath.write_bytes(raw)
        manifest=dict(seed=20261018,epochs=args.epochs,numpy=np.__version__,architecture='char embedding16 / temporal conv3x32 ReLU / max+mean pool / capability12 + speech_act7',parameters=sum(v.size for v in m.p.values()),model_bytes=len(raw),model_sha256=hashlib.sha256(raw).hexdigest(),quantization='symmetric per-tensor INT8, float scales; JSON transport, no pickle',threshold=threshold,margin_threshold=margin,training_seconds=time.perf_counter()-start,peak_host_rss_kib=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,curve=curve,origin='Own weights, NumPy-only from random seed; no teacher/pretrained weights',license='Repository project terms; no third-party model/dataset. NumPy BSD-3-Clause runtime used only for host training.')
        (OUT/'model_manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print(json.dumps(manifest,indent=2))
        return
    artifact=json.loads(modelpath.read_text());m=Network.from_export(artifact);t=artifact['threshold'];margin=artifact['margin_threshold']
    if args.command=='verify':
        manifest=json.loads((OUT/'model_manifest.json').read_text());assert hashlib.sha256(modelpath.read_bytes()).hexdigest()==manifest['model_sha256'];raw,curve=train(manifest['epochs']);d=raw.export();d['threshold']=t;d['margin_threshold']=margin
        assert d==artifact,'NONREPRODUCIBLE_WEIGHTS';print('REPRODUCIBLE V1 INT8 EXPORT: PASS');return
    if args.command=='infer':print(json.dumps(predict(m,args.text or '',t,margin),ensure_ascii=False));return
    if args.command=='benchmark':
        text='пожалуйста прибавь громкость';times=[]
        for _ in range(20):predict(m,text,t,margin)
        cpu=time.process_time()
        for _ in range(200):
            start=time.perf_counter_ns();predict(m,text,t,margin);times.append((time.perf_counter_ns()-start)/1e6)
        result=dict(platform='Linux host CPU, NOT Samsung A52',samples=200,p50_ms=float(np.median(times)),p95_ms=float(np.quantile(times,.95)),cpu_seconds=time.process_time()-cpu,peak_process_rss_kib=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,weights_bytes=modelpath.stat().st_size)
        (OUT/'benchmark.json').write_text(json.dumps(result,indent=2)+'\n');print(json.dumps(result,indent=2));return
    result={}
    for split in ['dev','frozen','safety','regression']:
        rows=read(split);result[split]={'v0':baseline(rows),'v1':metrics(m,rows,t,margin)}
    f=result['frozen']['v1'];safe=result['safety']['v1'];reg=result['regression']['v1']
    result['shadow_gate']=dict(pass_gate=not safe['unsafe_false_proposals'] and not reg['unsafe_false_proposals'] and f['candidate_precision']>=.95 and f['candidate_recall']>=.25,requirements='0 safety/regression unsafe candidates; frozen precision>=.95 and recall>=.25; author-synthetic only, never authority')
    (OUT/'evaluation.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n');print(json.dumps({s:{'v0':{k:v for k,v in d['v0'].items() if k!='unsafe_false_proposals'},'v1':{k:v for k,v in d['v1'].items() if k not in ['confusion']}} for s,d in result.items() if s!='shadow_gate'},ensure_ascii=False,indent=2));print('SHADOW_GATE',result['shadow_gate'])
if __name__=='__main__':main()
