#!/usr/bin/env python3
"""Publish the packaged connection probe into the existing static web root."""
import argparse
import os
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def publish(web_root):
    assets = ROOT / 'app/assets'
    files = {
        'web-service/index.html': assets / 'connection-probe/index.html',
        'web-service/style.css': assets / 'connection-probe/style.css',
        'web-service/signaling.js': assets / 'connection-probe/signaling.js',
        'web-service/probe.js': assets / 'connection-probe/probe.js',
        'web-service/diagnostics.js': assets / 'connection-probe/diagnostics.js',
        'web-service/export.js': ROOT / 'server/connection/web/export.js',
        'web-service/PRETENDARD-LICENSE': assets / 'PRETENDARD-LICENSE',
        'fonts/Pretendard-Regular.otf': assets / 'fonts/Pretendard-Regular.otf',
    }
    for name in ('index.html', 'remote.js', 'remote.css', 'pairing.js'):
        files['remote/' + name] = assets / 'remote-agent' / name
    for name in ('style.css', 'signaling.js', 'probe.js', 'diagnostics.js'):
        files['connection-probe/' + name] = assets / 'connection-probe' / name
    # Explicit asset allowlist: no deployment config, TURN credentials or APK keys.
    # Publish dependencies before the page that references them.
    for relative, source in sorted(files.items(), key=lambda item: item[0].endswith('/index.html')):
        target = web_root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        data = source.read_bytes()
        if relative == 'web-service/index.html':
            data = data.replace(b'</head>', b'<script src="export.js?v=1" defer></script></head>')
        with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as output:
            temporary = Path(output.name)
            output.write(data)
            output.flush()
            os.fsync(output.fileno())
        temporary.chmod(0o644)
        temporary.replace(target)
    print('Published connection probe at /android-agent/web-service/')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--web-root', type=Path,
                        default=ROOT / 'deploy/apk-download/public/android-agent')
    publish(parser.parse_args().web_root)
