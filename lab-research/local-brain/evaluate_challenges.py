"""Post-training diagnostic slice; no tuning on these labels."""
import json
import brain_v1 as b
import brain_v2 as v
def main():
    d=json.loads((v.OUT/'model-int8.json').read_text());m=v.Network.from_export(d)
    samples=[('включи фанарик','FLASHLIGHT_ON'),('выключи фанарик','FLASHLIGHT_OFF'),
      ('прибавь громкасть','VOLUME_UP'),('убавь громкасть','VOLUME_DOWN'),
      ('аткрой настройки','OPEN_SETTINGS'),('покажи уведамления','NOTIFICATIONS'),
      ('запусти воспраизведение','MEDIA_PLAY'),('паставь песню на паузу','MEDIA_PAUSE'),
      ('не включай фанарик','ABSTAIN'),('как включить фанарик','ABSTAIN')]
    rows=[dict(text=t,capability=c,speech_act='COMMAND' if c!='ABSTAIN' else 'UNKNOWN') for t,c in samples]
    metrics=b.metrics(m,rows,d['threshold'],d['margin_threshold'])
    predictions=[dict(text=t,expected=c,prediction=b.predict(m,t,d['threshold'],d['margin_threshold'])) for t,c in samples]
    veto=b.veto
    try:
        b.veto=lambda text:None
        raw_safety=b.metrics(m,b.read('safety'),d['threshold'],d['margin_threshold'])
    finally:b.veto=veto
    confusion=[]
    for r in b.read('frozen'):
        p=b.predict(m,r['text'],d['threshold'],d['margin_threshold'])
        if p['decision']=='CANDIDATE_ONLY' and r['capability']!=p['capability_id']:
            confusion.append(dict(text=r['text'],expected=r['capability'],proposed=p['capability_id']))
    result=dict(asr_synthetic_only=True,asr_metrics=metrics,asr_predictions=predictions,
      frozen_wrong_action_candidates=confusion,
      safety_without_veto=raw_safety,
      interpretation='Safety policy is essential, NOT learned universal safety. Synthetic typos are NOT real ASR/device quality. Thresholds/weights unchanged.')
    (v.OUT/'challenge_evaluation.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps({'asr_synthetic_metrics':metrics,'raw_neural_safety_false_proposals':len(raw_safety['unsafe_false_proposals']),'frozen_wrong_candidates':len(confusion)},ensure_ascii=False))
if __name__=='__main__':main()
