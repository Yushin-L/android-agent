"""Use synthetic profiles only, without contacting GitHub or reading the host's login."""

import os
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch
import uuid

from freehand_host.commands import run_command
from github_cli import prepare
from store import initialize, transaction
from terminal import Shell, dimensions


class GitHubCli(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        path = self.root / "shared.sqlite"
        initialize(path)
        self.db = self.enterContext(transaction(path))

    def workspace(self, user=None, modified=1, removed=False):
        space = str(uuid.uuid4())
        self.db.execute("INSERT INTO spaces VALUES (?, 'demo')", (space,))
        if removed:
            self.db.execute("INSERT INTO removed_spaces VALUES (?)", (space,))
        folder = self.root / "workspaces" / space
        folder.mkdir(parents=True)
        if user:
            config = folder / ".config" / "gh"
            config.mkdir(parents=True)
            (config / "config.yml").write_text("aliases: {}")
            hosts = config / "hosts.yml"
            hosts.write_text(f"github.com:\n  user: {user}\n  oauth_token: fixture-{modified}\n"
                             f"  users:\n    {user}:\n      oauth_token: fixture-{modified}\n")
            os.utime(hosts, (modified, modified))
        return folder

    def test_only_newest_active_profile_once(self):
        self.workspace("demo")
        latest = self.workspace("demo", 2)
        self.workspace("different", 3, removed=True)
        link = self.workspace()
        (link / ".config").symlink_to(latest / ".config")
        shared = prepare(self.root, self.db)
        self.assertEqual(shared.stat().st_mode & 0o777, 0o700)
        self.assertEqual(os.listdir(shared), ["hosts.yml"])
        hosts = shared / "hosts.yml"
        self.assertEqual(hosts.stat().st_mode & 0o777, 0o600)
        self.assertEqual(hosts.read_bytes(), (latest / ".config/gh/hosts.yml").read_bytes())
        hosts.unlink()
        self.assertEqual(os.listdir(prepare(self.root, self.db)), [])

    def test_account_conflict_requires_new_login(self):
        self.workspace("demo")
        self.workspace("another", 2)
        self.assertEqual(os.listdir(prepare(self.root, self.db)), [])

    def test_cannot_import_multiple_accounts(self):
        folder = self.workspace("demo")
        with (folder / ".config/gh/hosts.yml").open("a") as file:
            file.write("    another: {}\n")
        self.assertEqual(os.listdir(prepare(self.root, self.db)), [])

    def test_malformed_profile_does_not_prevent_startup_or_overwrite_original(self):
        folder = self.workspace("demo")
        hosts = folder / ".config/gh/hosts.yml"
        hosts.write_bytes(b"github.com: [")
        self.assertEqual(os.listdir(prepare(self.root, self.db)), [])
        self.assertEqual(hosts.read_bytes(), b"github.com: [")

    def test_ignores_symlinked_login(self):
        folder = self.workspace("demo")
        hosts = folder / ".config/gh/hosts.yml"
        target = self.root / "outside"
        hosts.rename(target)
        hosts.symlink_to(target)
        self.assertEqual(os.listdir(prepare(self.root, self.db)), [])

    def test_scheduled_internet_and_offline_shell_cannot_use_shared_config(self):
        folder = self.workspace()
        shared = prepare(self.root, self.db)
        stage = ".schedule-" + uuid.uuid4().hex
        (self.root / stage).mkdir()
        with patch.dict(os.environ, FREEHAND_GH_CONFIG_DIR=str(shared)):
            for options in (dict(network=True, output=stage), dict(network=False)):
                code, output = run_command(folder, 'test ! -e /run/gh && test -z "$GIT_CONFIG_COUNT" && '
                                           'test "$GH_CONFIG_DIR" = "$PWD/.config/gh"', 5, **options)
                self.assertEqual(code, 0, output)

    @unittest.skipUnless(shutil.which("gh"), "requires GitHub CLI")
    def test_terminal_and_other_workspace_share_gh_and_git_https(self):
        first = self.workspace("demo")
        shared = prepare(self.root, self.db)
        second = self.workspace()
        with patch.dict(os.environ, FREEHAND_GH_CONFIG_DIR=str(shared)):
            shell = Shell(first, dimensions(dict(rows=24, cols=80)))
            self.addCleanup(shell.close)
            shell.exchange("write", dict(seq=1, input=(
                "gh config set git_protocol https -h github.com </dev/null >/dev/null 2>&1 && "
                "git config --global user.name first && touch ready; exit\r")))
            shell.process.wait(timeout=10)
            self.assertTrue((first / "ready").exists())
            code, output = run_command(second, """
                set -eo pipefail
                test "$(gh config get git_protocol -h github.com)" = https
                test "$(gh auth token -h github.com)" = fixture-1
                test -z "$(git config --global --get user.name)"
                printf 'protocol=https\\nhost=github.com\\n\\n' |
                    GIT_TERMINAL_PROMPT=0 git credential fill | grep -qx password=fixture-1
                gh auth logout -h github.com -u demo
            """, 10, network=True)
            self.assertEqual(code, 0, output)
            prepare(self.root, self.db)
            code, output = run_command(first, "! gh auth token -h github.com >/dev/null", 5, network=True)
            self.assertEqual(code, 0, output)
