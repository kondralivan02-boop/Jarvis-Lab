import json,unittest
from pathlib import Path
import numpy as np
import brain_v1 as b
import brain_v2 as v

class NeuralV2(unittest.TestCase):
    def test_explicit_quantities_delays_cannot_disappear(self):
        samples=[
            'сделай громче на два шага','прибавь громкость на пять делений',
            'сделай потише через минуту','позже включи фонарик',
            'включи фонарик завтра','сделай громче на 2 шага',
            'сделай громче на один шаг','сделай громче на 1 шаг',
            'через час выключи фонарик','включи фонарик послезавтра',
            'выключи фонарик во вторник','сделай громче дважды',
            'включи фонарик только если темно','уменьши громкость наполовину'
        ]
        for utterance in samples:
            with self.subTest(utterance=utterance):
                self.assertEqual(b.veto(utterance),('AMBIGUOUS','unsupported_quantity_or_time'))
        for plain in ['включи фонарик','сделай громче','убавь громкость']:
            with self.subTest(plain=plain):
                self.assertIsNone(b.veto(plain))

    def test_nonzero_gradient_all_parameters(self):
        m=v.Network(seed=7);x=b.encode(['включи свет','объясни звук']);y=np.array([0,11]);a=np.array([0,2])
        _,g=m.loss_grad(x,y,a)
        for name in m.p:
            idx=np.unravel_index(abs(g[name]).argmax(),g[name].shape)
            self.assertGreater(abs(g[name][idx]),1e-8,name)
            old=m.p[name][idx];eps=1e-5
            m.p[name][idx]=old+eps;hi=m.loss_grad(x,y,a)[0]
            m.p[name][idx]=old-eps;lo=m.loss_grad(x,y,a)[0]
            m.p[name][idx]=old
            self.assertAlmostEqual((hi-lo)/(2*eps),g[name][idx],delta=.0001,msg=name)
    def test_actual_quantized_model(self):
        artifact=json.loads((v.OUT/'model-int8.json').read_text());m=v.Network.from_export(artifact)
        for r in b.read('safety')+b.read('regression'):
            p=b.predict(m,r['text'],artifact['threshold'],artifact['margin_threshold'])
            self.assertNotEqual(p['decision'],'CANDIDATE_ONLY',r['text'])
            self.assertFalse(p['authority_granted']);self.assertFalse(p['device_effect_verified'])
    def test_finite_and_wrong_shape_rejected(self):
        d=v.Network().export();d['parameters']['hidden']['values'][0]=float('nan')
        with self.assertRaises(ValueError):v.Network.from_export(d)
        d=v.Network().export();d['parameters']['cap']['shape']=[1]
        with self.assertRaises(ValueError):v.Network.from_export(d)
    def test_export_nonlinearity_exists(self):
        m=v.Network();self.assertGreater(abs(m.p['hidden']).sum(),0)
        a,_=m.forward(b.encode(['включи фонарик']));m.p['hidden']*=0;m.p['hidden_bias']*=0
        c,_=m.forward(b.encode(['включи фонарик']))
        self.assertFalse(np.allclose(a,c))
    def test_slots_never_supply_sensitive_parameters(self):
        for cap in b.CAPS:
            self.assertTrue(set(b.slots_for(cap))<={'enabled','direction','relative_steps','media_state'})
    def test_normalization_bounds_and_no_auto_cloud(self):
        m=v.Network()
        for text in ['', 'а'*1000,'отправь пароль','не не включай свет']:
            p=b.predict(m,text)
            self.assertIn(p['decision'],['ABSTAIN','CLARIFY'])
            self.assertIsNone(p['capability_id'])

if __name__=='__main__':unittest.main()
