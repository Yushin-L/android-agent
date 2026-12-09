import importlib.util
import json
import tempfile
import time
import unittest
from pathlib import Path

def load(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
    return module

skills=load('skills_auth_test',Path(__file__).with_name('server.py'))
feedback=load('feedback_auth_test',Path(__file__).parent.parent/'feedback/server.py')


class SharedAuthTest(unittest.TestCase):
    def test_existing_token_recovery_revoke_owner_isolation(self):
        with tempfile.TemporaryDirectory() as d:
            state=Path(d)/'feedback';f=feedback.Backend(state)
            def pair(code,device=None):
                data={'hash':feedback.digest(code),'expires':time.time()+60}
                if device:data['device']=device
                (state/'pair.json').write_text(json.dumps(data))
                return f.handle(feedback.PREFIX+'/pair','',{'code':code})['token']
            token=pair('first');auth='Bearer '+token
            f.handle(feedback.PREFIX+'/submit',auth,{'requestId':'before-upgrade','title':'fixture','body':'private feedback must stay separate','category':'bug','appVersion':'0.21.3','androidVersion':'16'})
            # Simulate an installation that existed before stable owner mappings were introduced.
            f.db.execute('DROP TABLE device_owners');f.db.commit();f.db.close();f=feedback.Backend(state)
            owner=f.handle(feedback.PREFIX+'/identity',auth,{})['ownerId']
            def identity(value):
                try:return f.handle(feedback.PREFIX+'/identity',value,{})
                except feedback.Error:raise skills.Error('UNAUTHORIZED',401)
            s=skills.Backend(Path(d)/'skills',identity)
            repo=s.handle('status',auth,{})['repositoryId'];self.assertEqual(owner,repo)
            content=json.dumps({'schemaVersion':1,'name':'shared-auth','description':'fixture','tags':[],'files':{'SKILL.md':'reusable source'}})
            result=s.handle('upload',auth,{'repositoryId':repo,'requestId':'shared-auth-001','expectedRevision':0,'content':content,'packageHash':skills.digest(content)})
            with self.assertRaises(skills.Error):s.handle('pair','',{'code':'unused'})
            with self.assertRaises(skills.Error):s.handle('revoke',auth,{})
            other='Bearer '+pair('second')
            self.assertNotEqual(repo,s.handle('status',other,{})['repositoryId'])
            self.assertEqual([],s.handle('search',other,{})['skills'])
            with self.assertRaises(skills.Error):s.handle('inspect',other,{'skillId':result['skillId']})
            f.handle(feedback.PREFIX+'/revoke',auth,{})
            with self.assertRaises(skills.Error):s.handle('search',auth,{})
            renewed='Bearer '+pair('recover',feedback.digest(token))
            self.assertEqual(repo,s.handle('status',renewed,{})['repositoryId'])
            self.assertEqual(content,s.handle('inspect',renewed,{'skillId':result['skillId'],'revision':1})['content'])
            self.assertEqual(1,len(f.handle(feedback.PREFIX+'/list',renewed,{})['feedback']))
            with self.assertRaises(skills.Error):s.handle('status',auth,{})
            s.db.close();f.db.close();f=feedback.Backend(state);s=skills.Backend(Path(d)/'skills',identity)
            self.assertEqual(repo,s.handle('status',renewed,{})['repositoryId'])
            s.identity=lambda _: {'ownerId':repo,'scopes':['feedback']}
            with self.assertRaises(skills.Error):s.handle('search',renewed,{})
            s.db.close();f.db.close()

if __name__=='__main__':unittest.main()
