import importlib.util
import concurrent.futures
from pathlib import Path
import time
import sys
import os
import tempfile
from unittest.mock import patch
import unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
spec=importlib.util.spec_from_file_location('signaling',Path(__file__).resolve().parents[1]/'signaling.py')
s=importlib.util.module_from_spec(spec);spec.loader.exec_module(s)

class SignalingTest(unittest.TestCase):
    def setUp(self):
        self.now=0;self.rooms=s.Rooms(lambda:self.now)
        n=int(time.time()*1000)
        self.offer=dict(v=1,type='offer',mode='direct',session='a'*32,created=n,expires=n+600000,sdp='m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\na=fingerprint:sha-256 AA:BB\r\n')
    def call(self,action,**fields):return self.rooms.handle(dict(action=action,**fields),'client')
    def test_automatic_config(self):
        with tempfile.TemporaryDirectory() as folder:
            secret=Path(folder)/'secret';secret.write_text('x'*48)
            with patch.dict(os.environ,{'TURN_SECRET_FILE':str(secret),'TURN_HOST':'turn.example.test'}):
                direct=self.call('config',mode='direct')
                self.assertEqual(direct,{'stunUrls':['stun:turn.example.test:3478']})
                first=self.call('config',mode='relay');second=self.call('config',mode='relay')
                self.assertEqual(len(first['turnUrls']),2)
                self.assertNotEqual(first['username'],second['username'])
                self.assertTrue(890 <= int(first['username'].split(':')[0])-time.time() <= 900)
                self.assertNotIn('x'*48,str(first))
                secret.unlink()
                with self.assertRaises(s.Rejected) as error:self.call('config',mode='relay')
                self.assertEqual(error.exception.status,503)
                self.assertNotIn('credential',self.call('config',mode='direct'))
                with self.assertRaises(s.Rejected):self.call('config',mode='other')
    def test_exchange_one_time_and_delete(self):
        owner=self.call('create',offer=self.offer);code=owner['code'];self.assertRegex(code,r'^\d{6}$')
        self.assertEqual(self.call('poll',code=code,token=owner['token']),{'answer':None})
        self.assertEqual(self.call('join',code=code,token='b'*64,mode='direct')['offer'],self.offer)
        # Network retry is idempotent; another peer cannot take a claimed code.
        self.call('join',code=code,token='b'*64,mode='direct')
        with self.assertRaises(s.Rejected):self.call('join',code=code,token='c'*64,mode='direct')
        with self.assertRaises(s.Rejected):self.call('poll',code=code,token='b'*64)
        with self.assertRaises(s.Rejected):self.call('cancel',code=code,token='c'*64)
        answer={**self.offer,'type':'answer'}
        with self.assertRaises(s.Rejected):self.call('answer',code=code,token='b'*64,answer={**answer,'session':'d'*32})
        self.call('answer',code=code,token='b'*64,answer=answer)
        self.assertEqual(self.call('poll',code=code,token=owner['token'])['answer'],answer)
        self.call('cancel',code=code,token=owner['token']);self.assertEqual(self.rooms.rooms,{})
        with self.assertRaises(s.Rejected):self.call('join',code=code,token='b'*64,mode='direct')
    def test_expiry_rate_and_validation(self):
        owner=self.call('create',offer=self.offer);self.now=121
        with self.assertRaises(s.Rejected):self.call('poll',code=owner['code'],token=owner['token'])
        self.assertFalse(self.rooms.rooms)
        for _ in range(20):
            with self.assertRaises(s.Rejected):self.call('join',code='999999',token='b'*64,mode='direct')
        with self.assertRaises(s.Rejected) as caught:self.call('join',code='999999',token='b'*64,mode='direct')
        self.assertEqual(caught.exception.status,429)
        self.now+=61
        for invalid in ({**self.offer,'type':'answer'},{**self.offer,'sdp':'m=audio 9 UDP\r\n'}, {**self.offer,'sdp':'x'*100001}):
            with self.assertRaises(s.Rejected):self.call('create',offer=invalid)
    def test_atomic_claim_and_mode_mismatch(self):
        owner=self.call('create',offer=self.offer)
        with self.assertRaises(s.Rejected):self.call('join',code=owner['code'],token='b'*64,mode='relay')
        def claim(token):
            try:self.call('join',code=owner['code'],token=token,mode='direct');return True
            except s.Rejected:return False
        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            self.assertEqual(sum(pool.map(claim,['b'*64,'c'*64])),1)
        self.call('cancel',code=owner['code'],token=self.rooms.rooms[owner['code']]['guest'])
        self.assertFalse(self.rooms.rooms)

if __name__=='__main__':unittest.main()
