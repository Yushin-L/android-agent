import importlib.util
import json
import shutil
import tempfile
import unittest
from pathlib import Path

spec=importlib.util.spec_from_file_location('skills_server',Path(__file__).with_name('server.py'))
server=importlib.util.module_from_spec(spec);spec.loader.exec_module(server)


class RepositoryTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.root=Path(self.temp.name)/'state'
        self.b=server.Backend(self.root)
        pair=self.b.pair_code();self.repo=pair['repositoryId']
        self.token=self.b.handle('pair','',{'code':pair['code']})['token']
        self.auth='Bearer '+self.token
        self.package={'schemaVersion':1,'name':'map-search','description':'지도 검색 search','tags':['지도','Maps'],'files':{'SKILL.md':'공식 문서로 서울 지도 검색을 조사한다.'}}
    def tearDown(self):
        self.b.db.close();self.temp.cleanup()
    def upload(self,request='request-0001',**extra):
        content=json.dumps(self.package,ensure_ascii=False)
        a={'requestId':request,'repositoryId':self.repo,'expectedRevision':0,'content':content,'packageHash':server.digest(content)}
        a.update(extra)
        return self.b.handle('upload',self.auth,a)
    def test_owner_pair_revoke_reconnect(self):
        r=self.upload()
        other=self.b.pair_code();auth='Bearer '+self.b.handle('pair','',{'code':other['code']})['token']
        with self.assertRaises(server.Error):self.b.handle('inspect',auth,{'skillId':r['skillId']})
        self.assertEqual([],self.b.handle('search',auth,{})['skills'])
        self.b.handle('revoke',self.auth,{})
        with self.assertRaises(server.Error):self.b.handle('status',self.auth,{})
        code=self.b.pair_code(self.repo)
        auth='Bearer '+self.b.handle('pair','',{'code':code['code']})['token']
        self.assertEqual(r['packageHash'],self.b.handle('inspect',auth,{'skillId':r['skillId']})['packageHash'])
        with self.assertRaises(server.Error):self.b.handle('pair','',{'code':code['code']})
    def test_replay_conflict_restart_receipt(self):
        first=self.upload();self.assertEqual(first,self.upload())
        self.package['description']='changed'
        with self.assertRaises(server.Error):self.upload()
        second=self.upload('request-0002',skillId=first['skillId'],expectedRevision=1)
        self.assertEqual(2,second['revision'])
        conflict=self.upload('request-0003',skillId=first['skillId'],expectedRevision=1)
        self.assertEqual('conflict',conflict['status'])
        self.b.db.close();self.b=server.Backend(self.root)
        self.assertEqual(second,self.b.handle('receipt',self.auth,{'requestId':'request-0002'}))
        self.assertEqual(conflict,self.upload('request-0003',skillId=first['skillId'],expectedRevision=1))
    def test_search_korean_english_pages_delete_restore(self):
        first=self.upload()
        self.package['name']='another-map';self.upload('request-0002')
        for q in ['서울','지도 검색','MAPS','공식 문','search']:
            self.assertEqual(2,len(self.b.handle('search',self.auth,{'query':q})['skills']))
        page=self.b.handle('search',self.auth,{'limit':1})
        nextpage=self.b.handle('search',self.auth,{'limit':1,'cursor':page['nextCursor']})
        self.assertNotEqual(page['skills'][0]['skillId'],nextpage['skills'][0]['skillId'])
        args={'repositoryId':self.repo,'skillId':first['skillId'],'expectedRevision':1,'requestId':'remove-0001'}
        self.b.handle('remove',self.auth,args)
        self.assertEqual(1,len(self.b.handle('search',self.auth,{})['skills']))
        self.assertEqual(2,len(self.b.handle('search',self.auth,{'includeDeleted':True})['skills']))
        args.update(expectedRevision=2,requestId='restore-0001',revision=1)
        r=self.b.handle('restore',self.auth,args)
        self.assertEqual(first['packageHash'],r['packageHash']);self.assertEqual(3,r['revision'])
        self.assertEqual(2,len(self.b.handle('search',self.auth,{'query':'서울'})['skills']))
    def test_package_validation_and_repository_pin(self):
        for path in ['../secret','/absolute','a/../b','a\\b','a//b']:
            self.package['files'][path]='bad'
            with self.assertRaises(server.Error):self.upload()
            del self.package['files'][path]
        self.package['files']['huge.txt']='x'*131073
        with self.assertRaises(server.Error):self.upload()
        del self.package['files']['huge.txt']
        with self.assertRaises(server.Error):self.upload(packageHash='incorrect')
        with self.assertRaises(server.Error):self.upload(repositoryId='different')
        self.package['token']='secret'
        with self.assertRaises(server.Error):self.upload()
    def test_transaction_failure_is_atomic(self):
        original=self.b.index
        def fail(*args):raise RuntimeError('simulated index failure')
        self.b.index=fail
        with self.assertRaises(RuntimeError):self.upload()
        self.assertEqual([],self.b.handle('search',self.auth,{})['skills'])
        self.assertEqual('not_found',self.b.handle('receipt',self.auth,{'requestId':'request-0001'})['status'])
        self.b.index=original
        self.assertEqual(1,self.upload()['revision'])
    def test_backup_restore_exact_history_hash_search(self):
        first=self.upload()
        self.package['files']['SKILL.md']='수정된 문서'
        self.upload('request-0002',skillId=first['skillId'],expectedRevision=1)
        self.b.handle('remove',self.auth,{'repositoryId':self.repo,'skillId':first['skillId'],'expectedRevision':2,'requestId':'remove-0001'})
        target=Path(self.temp.name)/'backup.sqlite'
        self.assertEqual(self.b.backup(target),server.digest_file(target))
        recovery=Path(self.temp.name)/'recovery';recovery.mkdir();shutil.copyfile(target,recovery/'skills.sqlite')
        restored=server.Backend(recovery)
        try:
            self.assertEqual(self.b.verify(),restored.verify())
            self.assertEqual(self.b.handle('versions',self.auth,{'skillId':first['skillId']}),restored.handle('versions',self.auth,{'skillId':first['skillId']}))
            self.assertEqual(self.b.handle('search',self.auth,{'query':'수정','includeDeleted':True}),restored.handle('search',self.auth,{'query':'수정','includeDeleted':True}))
            self.assertEqual(first['packageHash'],restored.handle('inspect',self.auth,{'skillId':first['skillId'],'revision':1})['packageHash'])
            self.assertEqual([],restored.handle('search',self.auth,{})['skills'])
        finally:restored.db.close()


if __name__=='__main__':unittest.main()
