"""Build the existing Android Agent text-package format; excludes local artifacts."""
import argparse
import hashlib
import json
from pathlib import Path

p = argparse.ArgumentParser()
p.add_argument('skill_dir', type=Path)
p.add_argument('output', type=Path)
a = p.parse_args()
manifest = json.loads((a.skill_dir / 'manifest.json').read_text())
# Explicit publication list: do not sweep credentials, test outputs or unrelated files.
paths = ['SKILL.md']
if 'entrypoint' in manifest:
    paths += [manifest['entrypoint'], 'references/operations.md']
manifest['files'] = {name: (a.skill_dir / name).read_text() for name in paths}
content = json.dumps(manifest, ensure_ascii=False, separators=(',', ':'))
a.output.parent.mkdir(parents=True, exist_ok=True)
a.output.write_text(content)
print(json.dumps({'name': manifest['name'], 'bytes': len(content.encode()),
                  'packageHash': hashlib.sha256(content.encode()).hexdigest()}))
