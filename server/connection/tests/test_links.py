import json
import os
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from links import Links, LinkError, WEEK

class DeviceLinks(unittest.TestCase):
    def setUp(self):
        self.now=1000
        self.links=Links(clock=lambda:self.now)
        self.reg={'action':'link_register','link':'a'*32,'phone':'b'*64,'web':'c'*64,'expires':1000+WEEK}
        self.call(self.reg)
    def call(self,data):return self.links.handle(data,lambda v,k:v,lambda m:{'mode':m})
    def cmd(self,action,role='web',**kw):return dict(action=action,link='a'*32,role=role,token=('b' if role=='phone' else 'c')*64,**kw)
    def test_roles_and_revoke(self):
        with self.assertRaises(LinkError):self.call(self.cmd('link_config',token_bad='x')|{'token':'f'*64})
        with self.assertRaises(LinkError):self.call(self.cmd('link_offer','phone',offer={}))
        with self.assertRaises(LinkError):self.call(self.cmd('link_answer','web',answer={}))
        self.assertEqual(self.call(self.cmd('link_config')),{'mode':'relay'})
        self.call(self.cmd('link_revoke','phone'))
        with self.assertRaises(LinkError):self.call(self.cmd('link_poll'))
    def test_expiry_and_no_extension(self):
        with self.assertRaises(LinkError):self.call(self.reg|{'expires':1001+WEEK})
        self.now+=WEEK-1;self.call(self.cmd('link_poll'))
        self.now+=1
        with self.assertRaises(LinkError):self.call(self.cmd('link_poll'))
    def test_mailbox_and_stale_answer(self):
        offer={'session':'s','mode':'relay','created':1,'expires':600001}
        self.call(self.cmd('link_offer',offer=offer))
        self.assertEqual(self.call(self.cmd('link_poll','phone'))['offer'],offer)
        with self.assertRaises(LinkError):self.call(self.cmd('link_answer','phone',answer=offer|{'session':'old'}))
        self.call(self.cmd('link_answer','phone',answer=offer))
        self.assertEqual(self.call(self.cmd('link_poll'))['answer'],offer)
        self.now+=121;self.assertIsNone(self.call(self.cmd('link_poll'))['answer'])
    def test_persistent_hashes_only(self):
        with tempfile.TemporaryDirectory() as folder:
            path=folder+'/links.sqlite';self.links=Links(path,clock=lambda:self.now);self.call(self.reg)
            self.links.db.close();self.links=Links(path,clock=lambda:self.now);self.call(self.cmd('link_poll'))
            data=Path(path).read_bytes();self.assertNotIn(b'b'*64,data);self.assertNotIn(b'c'*64,data)
            with self.assertRaises(LinkError):self.call(self.reg|{'web':'d'*64})
