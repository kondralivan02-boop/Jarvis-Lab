"""Portable bounded big-endian signed INT8 format; no Python runtime on Android."""
import hashlib,json,struct
from pathlib import Path
import brain_v2 as v
def main():
    d=json.loads((v.OUT/'model-int8.json').read_text());v.Network.from_export(d)
    e=json.loads((v.OUT/'evaluation.json').read_text());assert e['shadow_gate']['pass_gate'],'SHADOW_GATE_FAILED'
    raw=bytearray(b'JLB2')+struct.pack('>7iff',1,1536,32,12,7,128,8,d['threshold'],d['margin_threshold'])
    for k in ['hidden','hidden_bias','cap','cap_bias','act','act_bias','cap_residual','act_residual']:
        p=d['parameters'][k];raw+=struct.pack('>if',len(p['values']),p['scale'])
        raw+=bytes(x&255 for x in p['values'])
    path=v.OUT/'model-int8.bin';path.write_bytes(raw)
    manifest={'format':'JLB2 big-endian v1; fixed dimensions, tensor count/scale/int8','bytes':len(raw),'sha256':hashlib.sha256(raw).hexdigest(),'source_json_sha256':hashlib.sha256((v.OUT/'model-int8.json').read_bytes()).hexdigest()}
    (v.OUT/'binary_manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print(json.dumps(manifest,indent=2))
if __name__=='__main__':main()
