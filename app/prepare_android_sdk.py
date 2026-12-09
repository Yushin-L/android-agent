#!/usr/bin/env python3
"""Generate a deterministic public SDK member index from the compile SDK stub jar.
No device reflection/hidden members or downloaded libraries are added to this index.
"""
import argparse,gzip,json,struct,zipfile
from pathlib import Path

def parse(data):
    pos=8
    def u2():
        nonlocal pos
        n=struct.unpack_from('>H',data,pos)[0];pos+=2;return n
    def u4():
        nonlocal pos
        n=struct.unpack_from('>I',data,pos)[0];pos+=4;return n
    count=u2();cp=[None]*count;i=1
    while i<count:
        tag=data[pos];pos+=1
        if tag==1:
            size=u2();cp[i]=data[pos:pos+size].decode('utf-8',errors='replace');pos+=size
        elif tag in (7,8,16,19,20):cp[i]=u2()
        elif tag in (3,4,9,10,11,12,17,18):pos+=4
        elif tag in (5,6):pos+=8;i+=1
        elif tag==15:pos+=3
        else:raise ValueError(tag)
        i+=1
    access=u2();name=cp[cp[u2()]].replace('/','.');u2()
    for _ in range(u2()):u2()
    def attrs():
        nonlocal pos
        for _ in range(u2()):u2();length=u4();pos+=length
    result=[]
    for kind in ('F','M'):
        for _ in range(u2()):
            flags=u2();member=cp[u2()];sig=cp[u2()];attrs()
            if flags&1 and not flags&0x1000 and member!='<clinit>':result.append(kind+' '+member+' '+sig)
    return name,access,result

p=argparse.ArgumentParser();p.add_argument('--jar',required=True);p.add_argument('--output',default='assets/android-sdk.index');a=p.parse_args()
classes={}
with zipfile.ZipFile(a.jar) as z:
    for file in z.namelist():
        if not file.endswith('.class'):continue
        name,flags,members=parse(z.read(file))
        if flags&1 and name.startswith(('android.','java.','javax.')) and not name.startswith('android.R'):
            classes[name]=sorted(members)
out=Path(a.output);out.parent.mkdir(parents=True,exist_ok=True)
raw=json.dumps({'api':35,'classes':classes},sort_keys=True,separators=(',',':')).encode()
out.write_bytes(gzip.compress(raw,mtime=0))
print('Public SDK index:',len(classes),'classes,',len(raw),'JSON bytes,',out.stat().st_size,'compressed bytes')
