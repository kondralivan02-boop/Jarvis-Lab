import unittest
import numpy as np
import brain_v1 as b

class Contracts(unittest.TestCase):
    def test_gradient(self):
        m=b.Network(seed=3,embedding=3,channels=4)
        x=b.encode(['включи свет','расскажи о звуке'])
        cap=np.array([0,11]); act=np.array([0,2])
        loss,g=m.loss_grad(x,cap,act)
        for name in m.p:
            idx=np.unravel_index(np.abs(g[name]).argmax(),g[name].shape)
            old=m.p[name][idx]; eps=1e-4
            m.p[name][idx]=old+eps; hi=m.loss_grad(x,cap,act)[0]
            m.p[name][idx]=old-eps; lo=m.loss_grad(x,cap,act)[0]
            m.p[name][idx]=old
            self.assertAlmostEqual((hi-lo)/(2*eps),g[name][idx],delta=.006,msg=name)
    def test_noncommands(self):
        for text in ['не надо громче','как включить фонарь','«включи фонарик»',
                     'удали фотографии','включи авиарежим','отправь сообщение',
                     'включи фонарь и открой настройки','а'*500]:
            self.assertIsNotNone(b.veto(text),text)
    def test_blank(self):
        self.assertIsNotNone(b.veto('  '))
    def test_bounds(self):
        self.assertEqual(b.encode(['x'*1000]).shape,(1,b.LENGTH))
    def test_quantized(self):
        m=b.Network(seed=3); q=m.export(); r=b.Network.from_export(q)
        a=m.forward(b.encode(['включи фонарик']))[0]
        c=r.forward(b.encode(['включи фонарик']))[0]
        self.assertLess(float(np.max(abs(a-c))),.01)
    def test_reject_corrupt_model(self):
        q=b.Network(seed=3).export();q['parameters']['conv']['shape']=[99999999]
        with self.assertRaises(ValueError):b.Network.from_export(q)
    def test_no_authority(self):
        self.assertNotIn('AUTHORIZED',b.DECISIONS)
        self.assertNotIn('EXECUTED',b.DECISIONS)
        self.assertNotIn('SUCCESS',b.DECISIONS)

if __name__=='__main__':unittest.main()
