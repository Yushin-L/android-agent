import unittest,sys,base64,hmac,hashlib
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from turn_credentials import mint
class Credentials(unittest.TestCase):
 def test_rest_and_expiry(self):
  c=mint('a'*64,'turn.example.com',900,1000)
  self.assertTrue(c['username'].startswith('1900:'))
  self.assertEqual(c['credential'],base64.b64encode(hmac.new(b'a'*64,c['username'].encode(),hashlib.sha1).digest()).decode())
  self.assertNotEqual(c['username'],mint('a'*64,'turn.example.com',900,1000)['username'])
  self.assertNotIn('secret',c)
 def test_bounds(self):
  for seconds in (0,59,3601):
   with self.assertRaises(ValueError):mint('a'*64,'turn.example.com',seconds)
  for host in ('evil/x','name@host','name\nother',''):
   with self.assertRaises(ValueError):mint('a'*64,host)
  with self.assertRaises(ValueError):mint('short','turn.example.com')
if __name__=='__main__':unittest.main()
