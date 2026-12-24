import json
from pathlib import Path
import tempfile
import unittest
import uuid

from schedule_files import capture, publish
from schedules import policy
from store import initialize, transaction, dispatch, Error


class ScheduleFiles(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.db = self.root / "db"
        initialize(self.db)
        self.space = str(uuid.uuid4())
        with transaction(self.db) as db:
            dispatch(db, "web", dict(action="space", id=self.space, title="test"))
        self.workspace = self.root / "workspaces" / self.space
        self.folder = self.workspace / "reports"
        self.folder.mkdir(parents=True)
        self.layout = self.folder / "layout.html"
        self.layout.write_text("layout")
        self.original = self.layout.stat().st_ino

    def prepare(self, access="edit"):
        self.policy = policy(dict(files=access, directories=["reports"]))
        self.stage = self.root / str(uuid.uuid4())
        self.stage.mkdir()
        capture(self.root, self.space, self.stage, self.policy)
        self.output = self.stage / "reports"
        self.output.mkdir()

    def publish(self):
        with transaction(self.db) as db:
            return publish(self.root, db, self.space, self.stage, self.policy)

    def test_linked_outputs_and_concurrent_edit(self):
        for n in ("1", "2", "3"):
            self.prepare()
            (self.output / "daily").mkdir()
            (self.output / "daily/report.html").write_text(n)
            (self.output / "layout.html").write_text("layout")
            (self.output / "index.html").write_text('<a href="daily/report.html">'+n+'</a>')
            (self.output / "history.json").write_text(json.dumps([n]))
            if n == "3":
                (self.folder / "daily/report.html").write_text("edited")
                with self.assertRaisesRegex(Error, "변경"):
                    self.publish()
                self.assertEqual((self.folder / "daily/report.html").read_text(), "edited")
                self.assertEqual((self.folder / "history.json").read_text(), '["2"]')
                break
            self.publish()
            link = (self.folder / "index.html").read_text().split('"')[1]
            self.assertEqual((self.folder / link).read_text(), n)
            self.assertEqual(json.loads((self.folder / "history.json").read_text()), [n])
            self.assertEqual(self.layout.stat().st_ino, self.original)
            self.assertEqual(len(list(self.folder.rglob("*"))), 5)

    def test_mid_publish_error_rolls_back_other_files(self):
        import os
        from unittest.mock import patch
        self.prepare()
        (self.output / "layout.html").write_text("new")
        (self.output / "index.html").write_text("new")
        link = os.link
        def fail_second(src, *args, **kwargs):
            if Path(src).parent == self.output:
                fail_second.count += 1
                if fail_second.count == 2:
                    raise OSError("fixture")
            return link(src, *args, **kwargs)
        fail_second.count = 0
        with patch("os.link", side_effect=fail_second), self.assertRaises(OSError):
            self.publish()
        self.assertEqual(self.layout.read_text(), "layout")
        self.assertFalse((self.folder / "index.html").exists())
        self.assertFalse(list(self.root.glob(".schedule-backup-*")))

    def test_forbidden_path_and_deletes(self):
        self.prepare()
        (self.stage / "reports2").write_text("no")
        with self.assertRaisesRegex(Error, "허용"):
            self.publish()
        for access in ("create", "edit", "full"):
            self.prepare(access)
            (self.stage / ".delete.json").write_text('["reports/layout.html"]')
            if access == "full":
                self.publish()
                self.assertFalse(self.layout.exists())
            else:
                with self.assertRaisesRegex(Error, "삭제"):
                    self.publish()
                self.assertTrue(self.layout.exists())

    def test_create_collision_rejects_batch_and_symlinks(self):
        self.prepare("create")
        (self.output / "layout.html").write_text("new")
        (self.output / "index.html").write_text("new")
        with self.assertRaisesRegex(Error, "경로가 겹"):
            self.publish()
        self.assertFalse((self.folder / "index.html").exists())
        self.prepare("full")
        (self.output / "link").symlink_to(self.layout)
        with self.assertRaises(Error):
            self.publish()
        self.assertEqual(self.layout.read_text(), "layout")
