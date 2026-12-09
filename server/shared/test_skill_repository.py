import importlib.util
import json
import secrets
import subprocess
import sys
import tempfile
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import skill_repository as repository
from store import Error, dispatch, initialize, transaction

project = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("catalog_server", project / "server/skills/server.py")
catalog = importlib.util.module_from_spec(spec)
spec.loader.exec_module(catalog)


class RepositoryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.db = self.root / "web.sqlite"
        initialize(self.db)
        self.space, self.turn, self.runner = self.chat()
        self.repo = str(uuid.uuid4())
        config = self.root / "reader"
        config.mkdir()
        token = secrets.token_hex(32)
        self.writer = "SkillPublisher " + secrets.token_hex(32)
        (config / "publish-token-sha256").write_text(catalog.digest(self.writer.split()[1]))
        self.auth = "SkillReader " + token
        (config / "token-sha256").write_text(catalog.digest(token))
        (config / "repository-id").write_text(self.repo)
        self.backend = catalog.Backend(self.root / "catalog", self.owner, config)
        self.addCleanup(self.backend.db.close)
        out = self.root / "package.json"
        subprocess.run([sys.executable, project / "skills/package.py", project / "skills/calendar-event-management", out],
                       check=True, capture_output=True)
        self.package = json.loads(out.read_text())
        self.package['files']['references/example.md'] = 'fixture reference'
        self.upload()

    def chat(self, space=None):
        chat, turn, runner = [str(uuid.uuid4()) for _ in range(3)]
        with transaction(self.db) as db:
            if space is None:
                space = str(uuid.uuid4())
                dispatch(db, "web", dict(action="space", id=space, title="space"), True)
            for action, args in [('chat', dict(space=space,id=chat,title='chat')),
                                 ('send', dict(chat=chat,id=turn,prompt='fixture')),
                                 ('claim', dict(chat=chat,id=turn,runner=runner))]:
                dispatch(db, "web", dict(action=action, **args), True)
        return space, turn, runner

    def owner(self, auth):
        self.assertEqual(auth, 'Bearer fixture-owner')
        return dict(ownerId=self.repo, scopes=['skills'])

    def upload(self, **update):
        content = json.dumps(self.package, ensure_ascii=False)
        return self.backend.handle('upload', 'Bearer fixture-owner',
                                   dict(repositoryId=self.repo, requestId=str(uuid.uuid4()), content=content,
                                        packageHash=catalog.digest(content), **({'expectedRevision':0} | update)))

    def remote(self, op, args):
        return self.backend.handle(op, self.auth, args)

    def selected(self):
        results = repository.call(self.db,self.turn,self.runner,'search_skills',{'query':'캘린더'},self.remote)
        self.assertEqual(len(results['skills']),1)
        return {k:results['skills'][0][k] for k in ('skillId','revision','packageHash')}

    def install(self, selected, *, turn=None, runner=None, remote=None):
        return repository.call(self.db,turn or self.turn,runner or self.runner,'install_skill',selected,remote or self.remote)

    def test_independent_copies_and_local_edits(self):
        selected = self.selected()
        base = self.root/'workspaces'/self.space
        self.assertFalse((base/'skills').exists())
        first = self.install(selected)
        self.assertEqual(first['status'],'installed')
        local = base/first['path']
        self.assertEqual(local.read_text(),self.package['files']['SKILL.md'])
        self.assertEqual((local.parent/'references/example.md').read_text(),'fixture reference')
        _,second_turn,second_runner = self.chat(self.space)
        self.assertEqual(self.install(selected,turn=second_turn,runner=second_runner)['status'],'already_present')
        local.write_text('local edit')
        with self.assertRaisesRegex(Error,'기존 사본'):
            self.install(selected)
        self.package['files']['SKILL.md'] += '\nupdated'
        self.upload(skillId=selected['skillId'],expectedRevision=1)
        other,turn,runner = self.chat()
        latest = self.selected()
        self.assertEqual(latest['revision'],2)
        new = self.install(latest,turn=turn,runner=runner)
        self.assertEqual((self.root/'workspaces'/other/new['path']).read_text(),self.package['files']['SKILL.md'])
        self.assertEqual(local.read_text(),'local edit')

    def test_requested_reinstall_preserves_local_tree(self):
        first = self.selected()
        local = self.root/'workspaces'/self.space/self.install(first)['path']
        local.write_text('user edit')
        (local.parent/'extra.txt').write_text('user file')
        self.package['files']['SKILL.md'] += '\nupdated'
        self.upload(skillId=first['skillId'],expectedRevision=1)
        selection = self.selected()
        with self.assertRaises(Error):
            self.install(selection)
        response = self.install(dict(selection,reinstall=True))
        self.assertEqual(response['status'],'reinstalled')
        backup = self.root/'workspaces'/self.space/response['backupPath']
        self.assertEqual((backup/'SKILL.md').read_text(),'user edit')
        self.assertEqual((backup/'extra.txt').read_text(),'user file')
        self.assertFalse((local.parent/'extra.txt').exists())
        self.assertEqual(local.read_text(),self.package['files']['SKILL.md'])
        self.assertEqual(self.install(dict(selection,reinstall=True))['status'],'already_present')
        self.assertEqual(list(backup.parent.iterdir()),[backup])

    def test_cancel_hash_and_symlinks(self):
        selected = self.selected()
        base = self.root/'workspaces'/self.space
        def corrupt(op, args):
            return dict(self.remote(op,args),content='{}')
        with self.assertRaisesRegex(Error,'변경'):
            self.install(selected,remote=corrupt)
        with self.assertRaises(Error):
            self.install(selected,runner=str(uuid.uuid4()))
        base.mkdir(parents=True,exist_ok=True)
        outside = self.root/'outside'
        outside.mkdir()
        (base/'skills').symlink_to(outside,target_is_directory=True)
        with self.assertRaises(OSError):
            self.install(selected)
        self.assertEqual(list(outside.iterdir()),[])
        (base/'skills').unlink()
        def stop(op, args):
            with transaction(self.db) as db:
                db.execute('UPDATE turns SET stop=1 WHERE id=?',(self.turn,))
            return self.remote(op,args)
        with self.assertRaisesRegex(Error,'활성 웹 턴'):
            self.install(selected,remote=stop)
        self.assertFalse((base/'skills').exists())

    def test_concurrent_install(self):
        selected = self.selected()
        data = self.remote('inspect',dict(skillId=selected['skillId'],revision=1))
        with ThreadPoolExecutor(max_workers=2) as pool:
            statuses = list(pool.map(lambda _:self.install(selected,remote=lambda *args:data)['status'], range(2)))
        self.assertEqual(sorted(statuses),['already_present','installed'])

    def write_remote(self, op, args):
        if op=="upload":
            return self.backend.handle(op,self.writer,dict(repositoryId=self.repo,**{k:v for k,v in args.items() if k!="repositoryId"}))
        return self.remote(op,args)

    def publish(self, directory, files=None, remote=None, **kwargs):
        return repository.call(self.db,self.turn,self.runner,"publish_skill",
                               dict(directory=directory,files=files or [],**kwargs),remote or self.write_remote)

    def test_publish_new_retry_and_install_elsewhere(self):
        source=self.root/"workspaces"/self.space/"skills"/"보고서"
        (source/"scripts").mkdir(parents=True)
        (source/"SKILL.md").write_text("보고서 사용법")
        (source/"scripts/report.js").write_text("return 1")
        (source/"private.txt").write_text("local only")
        def lost_reply(op,args):
            self.write_remote(op,args)
            raise TimeoutError()
        args=dict(directory="보고서",name="weekly-report",files=["scripts/report.js"],description="주간 보고서")
        with self.assertRaises(TimeoutError): self.publish(remote=lost_reply,**args)
        result=self.publish(**args)
        self.assertEqual((result["revision"],result["fileCount"]),(1,2))
        self.assertEqual(self.publish(**args)["status"],"already_published")
        other,t,r=self.chat()
        pin={k:result[k] for k in ("skillId","revision","packageHash")}
        installed=self.install(pin,turn=t,runner=r)
        copy=self.root/"workspaces"/other/installed["path"]
        self.assertEqual(copy.read_text(),"보고서 사용법")
        self.assertFalse((copy.parent/"private.txt").exists())
        self.assertTrue((copy.parent/"scripts/report.js").exists())
        self.assertEqual(len(self.remote("search",{"query":"weekly-report"})["skills"]),1)

    def test_publish_manifest_and_activity(self):
        from activity import step
        local=self.root/"workspaces"/self.space/"skills"/"script-demo"
        local.mkdir(parents=True)
        (local/"SKILL.md").write_text("run it")
        (local/"run.js").write_text("return 1")
        (local/"manifest.json").write_text(json.dumps(dict(name="script-demo",description="demo",tags=["demo"],
                                                           runtime="rhino-js",entrypoint="run.js",inputSchema={})))
        with self.assertRaisesRegex(Error,"entrypoint"): self.publish("script-demo")
        report=self.publish("script-demo",["run.js"])
        doc=json.loads(self.remote("inspect",{"skillId":report["skillId"]})["content"])
        self.assertEqual(doc["entrypoint"],"run.js")
        self.assertEqual(doc["tags"],["demo"])
        item=dict(type="mcpToolCall",server="paired_phone",tool="publish_skill",status="completed")
        ok=step(dict(item,result=dict(content=[dict(type="text",text=json.dumps(report))])),0)
        self.assertEqual(ok["label"],"script-demo · 버전 1 · 파일 2개 게시")
        failed=step(dict(item,result=dict(isError=True,content=[dict(type="text",text="충돌")])),0)
        self.assertEqual(failed["state"],"failed")

    def test_publish_existing_metadata_and_conflict(self):
        pin=self.selected()
        local=self.root/"workspaces"/self.space/self.install(pin)["path"]
        local.write_text("edited")
        report=self.publish(local.parent.name,["references/example.md"])
        self.assertEqual((report["skillId"],report["revision"]),(pin["skillId"],2))
        doc=json.loads(self.remote("inspect",{"skillId":pin["skillId"]})["content"])
        self.assertEqual({k:v for k,v in doc.items() if k!="files"},{k:v for k,v in self.package.items() if k!="files"})
        self.upload(skillId=pin["skillId"],expectedRevision=2)
        with self.assertRaisesRegex(Error,"변경"): self.publish(local.parent.name,["references/example.md"])
        local.write_text("other local edit")
        with self.assertRaisesRegex(ValueError,"현재 버전은 3"): self.publish(local.parent.name,["references/example.md"])

    def test_publish_legacy_binding_and_paths(self):
        pin=self.selected()
        name=self.package["name"]
        local=self.root/"workspaces"/self.space/"skills"/name
        local.mkdir(parents=True)
        (local/"SKILL.md").write_text("edited legacy copy")
        with self.assertRaises(catalog.Error) as error:self.publish(name)
        self.assertEqual(error.exception.code,"SKILL_NAME_EXISTS")
        explicit={"skillId":pin["skillId"],"expectedRevision":1}
        (local/"link.txt").symlink_to(self.db)
        for path in ("../outside","link.txt"):
            with self.assertRaises((Error,OSError)): self.publish(name,[path],**explicit)
        with self.assertRaises(Error): self.publish("../skills",[])
        self.assertEqual(self.publish(name,**explicit)["revision"],2)
        self.assertEqual(self.publish(name)["status"],"already_published")
        for op in ("remove","restore","inspect"):
            with self.assertRaises(catalog.Error) as error:self.backend.handle(op,self.writer,{})
            self.assertEqual(error.exception.status,403)

    def test_read_only_repository_binding(self):
        selected = self.selected()
        for action, args in [('upload',{}),('delete',{}),('search',{'includeDeleted':True}),('receipt',{})]:
            with self.assertRaises(catalog.Error) as error:
                self.remote(action,args)
            self.assertEqual(error.exception.status,403)
        with self.assertRaises(catalog.Error):
            self.backend.handle('search','SkillReader '+'0'*64,{})
        (self.root/'reader'/'repository-id').write_text(str(uuid.uuid4()))
        self.assertEqual(self.remote('search',{})['skills'],[])
        with self.assertRaises(catalog.Error):
            self.remote('inspect',dict(skillId=selected['skillId']))

    def test_stdio_tool_registration(self):
        message = dict(jsonrpc='2.0', id=1, method='tools/list')
        output = subprocess.check_output([sys.executable,Path(__file__).with_name('phone_tool.py'),self.db,self.turn,self.runner],
                                         input=json.dumps(message)+'\n', text=True)
        names = {tool['name'] for tool in json.loads(output)['result']['tools']}
        self.assertTrue({'search_skills','install_skill','publish_skill','credential_request','android_intent'} <= names)
