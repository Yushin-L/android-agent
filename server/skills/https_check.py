"""Isolated TLS integration check. Run in a network-none container, never against production."""
import http.client
import importlib.util
import json
import os
import socket
import ssl
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from server import Backend, digest

root=Path(tempfile.mkdtemp(prefix='skills-https-'))
feedback_path=Path(__file__).parent.parent/'feedback/server.py'
spec=importlib.util.spec_from_file_location('feedback_fixture',feedback_path)
feedback=importlib.util.module_from_spec(spec);spec.loader.exec_module(feedback)
feedback_root=root/'feedback';f=feedback.Backend(feedback_root)
code='isolated-shared-auth-code'
(feedback_root/'pair.json').write_text(json.dumps({'hash':feedback.digest(code),'expires':time.time()+120}))
f.db.close()
host='skills.android-agent.140.245.79.96.sslip.io'
feedback_process=subprocess.Popen([sys.executable,str(feedback_path)],env=dict(os.environ,STATE_DIR=str(feedback_root),PORT='8081'))
env=dict(os.environ,STATE_DIR=str(root/'skills'),FEEDBACK_IDENTITY_URL='https://'+host+':8081/android-agent-feedback/identity',FEEDBACK_CA='/secrets/tls.crt',FEEDBACK_CONNECT_HOST='127.0.0.1')
process=subprocess.Popen([sys.executable,str(Path(__file__).with_name('server.py'))],env=env)
context=ssl.create_default_context(cafile='/secrets/tls.crt')


def post(action,body,token='',feedback_call=False):
    port=8081 if feedback_call else 8080
    connection=http.client.HTTPConnection(host,port,timeout=5)
    connection.sock=context.wrap_socket(socket.create_connection(('127.0.0.1',port),timeout=5),server_hostname=host)
    try:
        connection.request('POST',('/android-agent-feedback/' if feedback_call else '/android-agent-skills/')+action,json.dumps(body,ensure_ascii=False).encode(),{'Content-Type':'application/json','Authorization':'Bearer '+token})
        response=connection.getresponse()
        return response.status,json.loads(response.read())
    finally:connection.close()


try:
    for _ in range(600):
        if process.poll() is not None:raise AssertionError('server exited')
        try:
            status,_=post('identity',{},feedback_call=True)
            break
        except OSError as error:last_error=str(error);time.sleep(.05)
    else:raise AssertionError('server not ready: '+last_error)
    assert status==401
    status,identity=post('pair',{'code':code},feedback_call=True);assert status==200
    token=identity['token']
    status,repository=post('status',{},token);assert status==200
    repo=repository['repositoryId']
    assert post('pair',{'code':'no-second-login'})[0]==400
    content=json.dumps({'schemaVersion':1,'name':'tls-fixture','description':'TLS 한글 왕복','tags':['검색'],'files':{'SKILL.md':'fixture only'}},ensure_ascii=False)
    body={'repositoryId':repo,'requestId':'https-write-0001','expectedRevision':0,'content':content,'packageHash':digest(content)}
    status,result=post('upload',body,token);assert status==200
    assert post('upload',body,token)[1]==result
    status,read=post('inspect',{'skillId':result['skillId'],'revision':1},token)
    assert status==200 and read['content']==content and read['packageHash']==digest(content)
    assert post('search',{'query':'한글 검색'},token)[1]['skills'][0]['skillId']==result['skillId']
    try:
        with socket.create_connection(('127.0.0.1',8080),timeout=5) as sock:
            context.wrap_socket(sock,server_hostname='wrong.invalid')
        raise AssertionError('hostname accepted')
    except ssl.SSLCertVerificationError:pass
    assert post('revoke',{},token,feedback_call=True)[0]==200
    assert post('status',{},token)[0]==401
    print('PASS isolated real HTTPS: pinned CA/hostname, shared feedback auth, UTF-8 package upload/replay/inspect/search, revoke; no production or Android claim')
finally:
    process.terminate();process.wait(timeout=5)
    feedback_process.terminate();feedback_process.wait(timeout=5)
