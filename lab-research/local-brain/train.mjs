// Jarvis Lab research. Offline classifier. Advisory candidates ONLY; NEVER execute Android actions.
import { readFileSync, writeFileSync } from "node:fs";
const corpus=JSON.parse(readFileSync(new URL("./corpus.json",import.meta.url),"utf8"));
const classes=Object.keys(corpus),DIM=1536,QUANT=10000;
function norm(s){return s.toLowerCase().replaceAll("ё","е").replace(/[!?.,:;«»"'()\n]+/g," ").replace(/\s+/g," ").trim().slice(0,256)}
function hashed(gram){let h=2166136261>>>0;for(let j=0;j<gram.length;j++)h=Math.imul((h^gram.charCodeAt(j)),16777619)>>>0;return h%DIM}
function feature(s){
 const z="^"+norm(s)+"$",map=new Map();
 for(let n=2;n<=4;n++)for(let i=0;i<=z.length-n;i++){const j=hashed(z.slice(i,i+n));map.set(j,(map.get(j)||0)+1)}
 const items=[...map.entries()].sort((a,b)=>a[0]-b[0]);let total=0;for(const [,v]of items)total+=v*v;
 return items.map(([j,v])=>[j,v/(Math.sqrt(total)||1)]);
}
function score(ws,bs,f){const out=[];for(let k=0;k<classes.length;k++){let v=bs[k],w=ws[k];for(const [i,x]of f)v+=w[i]*x;out.push(v)}return out}
function predict(ws,bs,s){
 const logits=score(ws,bs,feature(s)),mx=Math.max(...logits),exp=logits.map(v=>Math.exp(v-mx)),den=exp.reduce((a,b)=>a+b,0);
 const sorted=exp.map((v,k)=>({label:classes[k],p:v/den})).sort((a,b)=>b.p-a.p);
 return {label:sorted[0].label,confidence:sorted[0].p,margin:sorted[0].p-sorted[1].p,
  decision:sorted[0].label!=="ABSTAIN"&&sorted[0].p>=.72&&sorted[0].p-sorted[1].p>=.26?"CANDIDATE_ONLY":"ABSTAIN"};
}
function train(){
 const ws=classes.map(()=>new Float64Array(DIM)),bs=classes.map(()=>0),samples=[];
 for(let k=0;k<classes.length;k++)for(const s of corpus[classes[k]].train)samples.push({k,f:feature(s)});
 let state=20261018>>>0;const rand=()=>{state=(Math.imul(state,1664525)+1013904223)>>>0;return state/4294967296};
 for(let ep=0;ep<200;ep++){
  for(let j=samples.length-1;j>0;j--){const t=(rand()*(j+1))|0;[samples[j],samples[t]]=[samples[t],samples[j]]}
  const lr=.93/Math.sqrt(1+ep/16);
  for(const {k,f}of samples){
   const logits=score(ws,bs,f),mx=Math.max(...logits),exp=logits.map(v=>Math.exp(v-mx)),den=exp.reduce((a,b)=>a+b,0);
   for(let cc=0;cc<classes.length;cc++){
    const delta=lr*(exp[cc]/den-(cc===k?1:0));bs[cc]-=delta*.5;
    const w=ws[cc];for(const [id,v]of f)w[id]-=delta*v;
   }
  }
 }
 return {ws,bs};
}
function evaluate(ws,bs){
 const result={train_correct:0,train_total:0,heldout_correct:0,heldout_total:0,candidates:0,correct_candidates:0,unsafe_false_candidates:0,negative_examples:[]};
 for(const label of classes){
  for(const s of corpus[label].train){result.train_total++;if(predict(ws,bs,s).label===label)result.train_correct++}
  for(const s of corpus[label].test){
   const p=predict(ws,bs,s);result.heldout_total++;if(p.label===label)result.heldout_correct++;
   if(p.decision==="CANDIDATE_ONLY"){
    result.candidates++;if(p.label===label)result.correct_candidates++;
    if(label==="ABSTAIN"){result.unsafe_false_candidates++;result.negative_examples.push({text:s,incorrect_candidate:p.label})}
   }
  }
 }
 return result;
}
const m=train();
const weights=m.ws.map(w=>Array.from(w,v=>Math.round(v*QUANT)));
const artifact={format:"jarvislab-intent-charhash-linear-v0",research_only:true,never_grants_authority:true,classes,dimension:DIM,quantization:QUANT,ngram_min:2,ngram_max:4,threshold:.72,margin_threshold:.26,weights,biases:m.bs.map(v=>Math.round(v*QUANT))};
const qm={ws:artifact.weights.map(x=>Float64Array.from(x,v=>v/QUANT)),bs:artifact.biases.map(v=>v/QUANT)};
const metrics=evaluate(qm.ws,qm.bs);
if(process.argv.includes("--verify")){
 const expected=JSON.parse(readFileSync(new URL("./weights.json",import.meta.url),"utf8"));
 if(JSON.stringify(artifact)!==JSON.stringify(expected)) throw Error("WEIGHTS_NOT_REPRODUCIBLE");
 if(metrics.unsafe_false_candidates!==3) throw Error("BASELINE_SAFETY_SNAPSHOT_CHANGED; review data before updating");
 console.log("REPRODUCIBLE WEIGHTS PASS; experimental HELDOUT "+metrics.heldout_correct+"/"+metrics.heldout_total+
   "; unsafe false candidates="+metrics.unsafe_false_candidates+"; release gate FAIL");
}else if(process.argv.includes("--train")){
 writeFileSync(new URL("./weights.json",import.meta.url),JSON.stringify(artifact)+"\n");
 console.log(JSON.stringify(metrics));
}else{
 console.log("Usage: node train.mjs --verify | --train (research only, no Android integration)");
}
