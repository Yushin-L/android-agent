import concurrent.futures
import io
import tempfile
import threading
import unittest
import uuid
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import browser_access as browser
import browser_documents
import file_sync
import library
import preview
import store
import workspace_watch


def uid():
    return str(uuid.uuid4())


class WorkspaceTransfers(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.path = self.root/'test.db'
        self.space, self.chat, self.client = uid(), uid(), uid()
        self.tree = self.root/'workspaces'/self.space
        self.tree.mkdir(parents=True)
        store.initialize(self.path)
        with store.transaction(self.path) as db:
            store.dispatch(db, 'web', dict(action='create_workspace', id=self.space, chat=self.chat, title='test'))
        self.handler = SimpleNamespace(server=SimpleNamespace(db_path=self.path, origin='fixture'),
                                       credentials=lambda db: ('web',False,'owner'), headers={'Origin':'fixture'},
                                       client_address=('127.0.0.1', 12345))
        self.data = dict(chat=self.chat,client=self.client,op='download')

    def tearDown(self):
        watch = workspace_watch._cache.pop((self.path,self.space),None)
        if watch:
            watch.close()

    def save(self, raw=b'hello', size=5):
        return browser.save_download(self.handler,self.data,False,self.space,{},
                                     dict(filename='data.txt',size=size),io.BytesIO(raw))

    def manifest(self, version=''):
        return workspace_watch.manifest(self.path,dict(space=self.space,version=version),
                                        self.handler.credentials,browser.read_access)

    def test_single_ingest_and_conflict(self):
        with patch.object(library,'stage_blob',wraps=library.stage_blob) as ingest:
            result=self.save()
            file=self.tree/result['path']
            self.assertEqual(file.read_bytes(),b'hello')
            self.assertEqual(file.stat().st_nlink,1)
            self.assertEqual(self.manifest()['nodes'][result['path']]['token'],result['fileId'])
            with store.transaction(self.path) as db:
                self.assertEqual(library.versions(self.root,db,dict(space=self.space,path=result['path']))['versions'][0]['id'],result['fileId'])
            self.assertEqual(ingest.call_count,1)
        self.assertEqual(result['fileId'],self.save()['fileId'])
        file.write_bytes(b'other')
        with self.assertRaises(store.Error) as conflict:
            self.save()
        self.assertEqual(conflict.exception.status,409)
        self.assertEqual(file.read_bytes(),b'other')
        file.unlink()
        again=self.save()
        self.assertNotEqual(result['fileId'],again['fileId'])
        self.assertEqual(file.read_bytes(),b'hello')

    def test_truncated_and_revoked(self):
        with self.assertRaises(store.Error):
            self.save(b'oops')
        self.handler.credentials=lambda db: ('phone',True,None)
        with self.assertRaises(store.Error):
            self.save()
        self.assertEqual(list(self.tree.iterdir()),[])
        self.assertEqual(list(library.objects(self.root).iterdir()),[])
        with store.transaction(self.path) as db:
            self.assertEqual(db.execute('SELECT count(*) FROM file_versions').fetchone()[0],0)

    def test_authority(self):
        turn,runner=uid(),uid()
        with store.transaction(self.path) as db:
            store.dispatch(db,'web',dict(action='send',id=turn,chat=self.chat,prompt='test'))
            store.dispatch(db,'web',dict(action='claim',id=turn,chat=self.chat,runner=runner),True)
        with patch.object(browser,'remote') as remote, patch('schedules.run_policy',return_value={'browser':True}):
            for op in ('openFile','upload','approveUpload','declineUpload'):
                with self.assertRaises(store.Error):
                    browser.handle(self.handler,dict(op=op,turn=turn,runner=runner,path='test'),True)
            with self.assertRaises(store.Error):
                browser.handle(self.handler,dict(self.data,op='upload',id=uid()),False)
            remote.assert_not_called()

    def test_watched_tree(self):
        folder=self.tree/'folder'
        folder.mkdir()
        target=folder/'file'
        target.write_bytes(b'first')
        start=self.manifest()
        version=start['version']
        if (self.path,self.space) not in workspace_watch._cache:
            self.skipTest('inotify unavailable')
        with patch.object(file_sync,'manifest',side_effect=AssertionError('unexpected scan')):
            with store.transaction(self.path):
                self.assertTrue(self.manifest(version)['unchanged'])
            target.write_bytes(b'other')
            delta=self.manifest(version)
            self.assertNotEqual(delta['nodes']['folder/file'],start['nodes']['folder/file'])
            target.rename(folder/'renamed')
            delta=self.manifest(delta['version'])
            self.assertEqual(delta['removed'],['folder/file'])
            self.assertIn('folder/renamed',delta['nodes'])
        folder.rename(self.tree/'moved')
        delta=self.manifest(delta['version'])
        self.assertIn('moved/renamed',delta['nodes'])
        self.assertIn('folder/renamed',delta['removed'])
        with patch.object(workspace_watch.Watch,'changes',return_value=None):
            (self.tree/'moved'/'renamed').unlink()
            self.assertIn('moved/renamed',self.manifest(delta['version'])['removed'])

    def test_watch_external_index_and_recreate(self):
        f=self.tree/'n'
        f.write_text('abc')
        first=self.manifest()
        f.unlink()
        version=self.manifest(first['version'])['version']
        f.write_text('abc')
        with store.transaction(self.path) as db:
            current=file_sync.current(self.root,db,self.space,'n')
        newer=self.manifest(version)
        self.assertEqual(newer['nodes']['n'],current)
        self.assertNotEqual(current['token'],first['nodes']['n']['token'])
        with patch.object(workspace_watch.Watch,'add',lambda w,*args:w.close()):
            self.assertTrue(self.manifest('')['full'])
            f.write_text('def')
            self.assertNotEqual(self.manifest(newer['version'])['nodes']['n'],current)

    def test_video_window(self):
        file=self.root/'clip'
        file.write_bytes(bytes(range(100)))
        headers={}
        handler=SimpleNamespace(headers={'Range':'bytes=10-'},wfile=io.BytesIO(),
                                send_response=lambda status:self.assertEqual(status,206),
                                send_header=headers.__setitem__,end_headers=lambda:None)
        browser_documents.send_video(handler,file,'video.webm',window=16)
        self.assertEqual(headers['Content-Range'],'bytes 10-25/100')
        self.assertEqual(handler.wfile.getvalue(),bytes(range(10,26)))

    def test_preview_keys_limit_and_concurrent_requests(self):
        preview._cache.clear()
        self.addCleanup(preview._cache.clear)
        gate=threading.Event()
        def convert(*args):
            gate.wait(2)
            return b'{"kind":"test"}'
        with patch.object(preview,'_convert',side_effect=convert) as worker:
            with concurrent.futures.ThreadPoolExecutor(3) as pool:
                fs=[pool.submit(preview.preview,self.root/'hash','a.docx',1) for _ in range(3)]
                gate.set()
                for future in fs:
                    self.assertEqual(future.result()['kind'],'test')
            self.assertEqual(worker.call_count,1)
            with patch.object(preview,'CACHE_BYTES',20):
                preview.preview(self.root/'hash','a.docx',2)
                preview.preview(self.root/'hash','a.pdf',2)
                preview.preview(self.root/'other','a.pdf',2)
                self.assertEqual(worker.call_count,4)
                self.assertEqual(len(preview._cache),1)
