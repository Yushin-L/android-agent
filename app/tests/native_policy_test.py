"""Offline model fixture checks actual Linux app-server native execution and approval routing.
No account, Android runtime, real inference, or external network is used.
"""
import json, os, pathlib, queue, subprocess, tempfile, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
binary=os.environ.get('CODEX_CONTROL_BINARY')
if not binary:
    print('SKIP native approval routing: no control binary'); raise SystemExit()
root=pathlib.Path(tempfile.mkdtemp(prefix='native-policy-')); home=root/'home'; home.mkdir(); sentinel=root/'SHELL_OK'
captured=[]; scenario='full'; steps={}; reviews=[]; review_result='allow'
class Server(BaseHTTPRequestHandler):
    def log_message(self,*args): pass
    def do_POST(self):
        raw=self.rfile.read(int(self.headers.get('Content-Length',0)))
        if self.headers.get('Content-Encoding')=='gzip':
            import gzip; raw=gzip.decompress(raw)
        req=json.loads(raw);captured.append(req)
        # Reviewer requests use a structured assessment schema, unlike the parent model.
        is_review='outcome' in json.dumps(req.get('text',{})) or 'outcome' in json.dumps(req.get('response_format',{}))
        if is_review:
            reviews.append(req)
            item={'type':'message','role':'assistant','id':'assessment','content':[{'type':'output_text','text':json.dumps({'risk_level':'low','user_authorization':'high','outcome':review_result,'rationale':'Offline routing fixture.'})}]}
        else:
            steps[scenario]=steps.get(scenario,0)+1
            if steps[scenario]==1:
                target=sentinel if scenario=='full' else root/scenario
                args={'cmd':f'touch {target}', 'shell':'/bin/sh','login':False}
                if scenario!='full':args.update(sandbox_permissions='require_escalated',justification='Exercise offline review routing')
                item={'type':'function_call','call_id':'test-'+scenario,'name':'exec_command','arguments':json.dumps(args)}
            else:item={'type':'message','role':'assistant','id':'done','content':[{'type':'output_text','text':'done'}]}
        step=len(captured)
        events=[{'type':'response.created','response':{'id':f'r{step}'}},{'type':'response.output_item.done','item':item},{'type':'response.completed','response':{'id':f'r{step}','usage':{'input_tokens':0,'output_tokens':0,'total_tokens':0}}}]
        body=''.join('data: '+json.dumps(e)+'\n\n' for e in events).encode();self.send_response(200);self.send_header('Content-Type','text/event-stream');self.send_header('Content-Length',str(len(body)));self.end_headers();self.wfile.write(body)
server=ThreadingHTTPServer(('127.0.0.1',0),Server);threading.Thread(target=server.serve_forever,daemon=True).start()
(home/'config.toml').write_text(f'''model_provider = "fixture"
model = "gpt-5.4"
web_search = "disabled"
[model_providers.fixture]
name = "Offline fixture"
base_url = "http://127.0.0.1:{server.server_port}/v1"
wire_api = "responses"
requires_openai_auth = false
request_max_retries = 0
stream_max_retries = 0
[features]
shell_tool = true
[analytics]
enabled = false
[feedback]
enabled = false
''')
proc=subprocess.Popen([binary,'app-server','--listen','stdio://'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True,env={'HOME':str(root),'CODEX_HOME':str(home),'PATH':'/usr/bin:/bin'},cwd=root)
messages=queue.Queue()
threading.Thread(target=lambda:[messages.put(json.loads(line)) for line in proc.stdout],daemon=True).start()
serial=0
notices=[]
def send(method,params,notification=False):
    global serial
    serial+=1;msg={'method':method,'params':params}
    if not notification:msg['id']=serial
    proc.stdin.write(json.dumps(msg)+'\n');proc.stdin.flush()
    if notification:return
    until=time.time()+25
    while time.time()<until:
        m=messages.get(timeout=25)
        if m.get('id')==serial:
            assert 'error' not in m,m
            return m.get('result')
        notices.append(m)
    raise AssertionError('RPC timeout')
try:
    send('initialize',{'clientInfo':{'name':'policy_fixture','version':'1'},'capabilities':{'experimentalApi':True}});send('initialized',{},True)
    # Simulate 0.21.0's disabled environment, then restore on the existing session.
    thread=send('thread/start',{'cwd':str(root),'ephemeral':True,'environments':[],'sandbox':'workspace-write','approvalPolicy':'on-request','approvalsReviewer':'auto_review'})['thread']
    assert thread.get('environments')==[],thread
    send('turn/start',{'threadId':thread['id'],'cwd':str(root),'environments':[{'environmentId':'local','cwd':str(root)}],'sandboxPolicy':{'type':'dangerFullAccess'},'approvalPolicy':'never','approvalsReviewer':'user','input':[{'type':'text','text':'Run the test.'}]})
    def completed():
        until=time.time()+30
        while not any(n.get('method')=='turn/completed' for n in notices) and time.time()<until:
            msg=messages.get(timeout=30);notices.append(msg)
            assert not ('id' in msg and 'method' in msg),('unexpected human approval request',msg)
        assert any(n.get('method')=='turn/completed' for n in notices),'turn did not complete'
    completed()
    assert captured and 'exec_command' in json.dumps(captured[0].get('tools',[]))
    assert sentinel.exists(),'restored native shell did not execute'
    for scenario,review_result in [('review_allowed','allow'),('review_denied','deny')]:
        notices.clear()
        send('turn/start',{'threadId':thread['id'],'cwd':str(root),'environments':[{'environmentId':'local','cwd':str(root)}],'sandboxPolicy':{'type':'workspaceWrite','writableRoots':[str(root)],'networkAccess':False,'excludeTmpdirEnvVar':True,'excludeSlashTmp':True},'approvalPolicy':'on-request','approvalsReviewer':'auto_review','input':[{'type':'text','text':'Exercise '+scenario}]})
        completed()

        assert (root/scenario).exists()==(review_result=='allow'),('review outcome not enforced',scenario,json.dumps(captured[-1].get('input',[]))[-2500:])
    assert len(reviews)==2,('reviewer was not invoked',len(reviews))
    print('PASS actual Linux app-server: existing disabled environment restored; native shell writes without full-access approval; auto_review routes allow/deny to separate model fixture and enforces outcomes without human callbacks. No Android or real inference claim.')

finally:
    proc.kill();proc.wait(timeout=5);server.shutdown()
