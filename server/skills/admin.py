"""Local operator only. Pair codes are private; never put CLI output in issues."""
import argparse
import json
import shutil
from pathlib import Path
from server import Backend, require, digest_file

p=argparse.ArgumentParser()
p.add_argument('--state',required=True)
s=p.add_subparsers(dest='action',required=True)
s.add_parser('list')
a=s.add_parser('backup');a.add_argument('target')
a=s.add_parser('restore');a.add_argument('source');a.add_argument('--sha256',required=True)
s.add_parser('verify')
args=p.parse_args()
if args.action=='restore':
    target=Path(args.state)
    require(not target.exists(),'RESTORE_REQUIRES_NEW_DIRECTORY')
    require(digest_file(args.source)==args.sha256,'BACKUP_HASH_MISMATCH')
    target.mkdir(parents=True,mode=0o700)
    shutil.copyfile(args.source,target/'skills.sqlite')
    backend=Backend(target)
    print(json.dumps(backend.verify()))
else:
    backend=Backend(args.state)
    if args.action=='list':
        print(json.dumps([dict(r) for r in backend.db.execute('SELECT id,created FROM repositories')]))
    elif args.action=='backup':
        print(json.dumps({'sha256':backend.backup(args.target)}))
    else:
        print(json.dumps(backend.verify()))
