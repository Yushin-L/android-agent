#!/usr/bin/env python3
"""Mint short-lived coturn credentials; shared by the CLI and rate-limited configuration API."""
import argparse, base64, hashlib, hmac, json, os, re, secrets, time
from pathlib import Path

def mint(secret, host, lifetime=900, now=None, transport='udp'):
    if len(secret)<32 or not re.fullmatch(r'[A-Za-z0-9.-]{1,253}',host) or not 60<=lifetime<=3600 or transport not in ('udp','tcp'):
        raise ValueError('invalid secret, host, lifetime or transport')
    expires=int(time.time() if now is None else now)+lifetime
    username=f'{expires}:aa-probe-{secrets.token_hex(8)}'
    credential=base64.b64encode(hmac.new(secret.encode(),username.encode(),hashlib.sha1).digest()).decode()
    return {'stunUrls':[f'stun:{host}:3478'],'turnUrls':[f'turn:{host}:3478?transport={transport}'],'username':username,'credential':credential}

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--secret-file',required=True,type=Path);p.add_argument('--host',required=True);p.add_argument('--seconds',type=int,default=900);p.add_argument('--transport',choices=['udp','tcp'],default='udp');p.add_argument('--output',required=True,type=Path);a=p.parse_args()
    config=mint(a.secret_file.read_text().strip(),a.host,a.seconds,transport=a.transport)
    fd=os.open(a.output,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
    with os.fdopen(fd,'w') as f:json.dump(config,f,indent=2);f.write('\n')
    print('Wrote temporary TURN settings to the requested private file; expires in',a.seconds,'seconds.')
