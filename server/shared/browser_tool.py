"""Stdio MCP. Each server instance is bound to one active Ubuntu turn."""
import json
import sys
import time
from http.client import HTTPConnection, HTTPException
from contextlib import closing
from urllib.parse import urlsplit

ACTIONS=['tabs','frame','navigate','new','select','closeTab','move','click','drag','scroll','text','key','downloads','download','upload','openFile','read_page','find']
STEP_FIELDS={
    'op':{'enum':ACTIONS},'url':{'type':'string'},'target':{'type':'string','description':'Tab ID for select or closeTab'},
    'downloadId':{'type':'string'},'id':{'type':'string','description':'Workspace file version UUID'},
    'path':{'type':'string','description':'Current workspace relative path'},
    'field':{'type':'integer','minimum':1,'maximum':100,'description':'File input number starting at 1'},
    'text':{'type':'string'},'key':{'type':'string'},
    'expectedOrigin':{'type':'string','description':'For text, check the active tab HTTPS origin before typing. Required for upload.'},
    **{k:{'type':'integer'} for k in ('x','y','toX','toY','dy')},
    'clip':{'type':'object','required':['x','y','width','height'],'additionalProperties':False,
            'properties':{k:{'type':'integer'} for k in ('x','y','width','height')}},
    'query':{'type':'string','maxLength':256,'description':'Text or accessible name to find (substring).'},
    'role':{'type':'string','description':'Optional ARIA role, such as button or textbox.'},
    'limit':{'type':'integer','minimum':1,'maximum':20},
    'max_chars':{'type':'integer','minimum':100,'maximum':24000},
    'wait_ms':{'type':'integer','minimum':0,'maximum':5000,'description':'For find, wait up to this long for a match.'},
    'ref':{'type':'string','description':'Click a ref from find, or $match for the unique preceding find result in this batch.'},
}
STEP={'type':'object','required':['op'],'additionalProperties':False,'properties':STEP_FIELDS}
TOOL={'name':'browser','description':(
    'Control the tabs shared in this conversation. read_page returns accessibility text without an image; '
    'use find with a query and/or role to get element refs, then click with ref. Use frame for screenshots, '
    'selected regions and viewport pixel coordinates (optional clip). Use text for Unicode; use downloads to list IDs and states and download with downloadId to save a ready item. '
    'openFile opens a workspace path or version id. upload (path or id, expectedOrigin, optional field) proposes '
    'an attachment to the owner. Never claim it was attached or submitted. Wait for manual approval. '
    'batch runs 1–8 steps in order in one call. Example: find(role=textbox,query=Search), click(ref=$match), '
    'text, key(Enter), find(query=Results,wait_ms=3000). An error stops the batch; inspect completed steps before any retry.'),
    'inputSchema':{**STEP,'properties':{**STEP_FIELDS,'op':{'enum':ACTIONS+['batch']},
        'actions':{'type':'array','minItems':1,'maxItems':8,'items':STEP}}}}
FIELDS_BY_OP={'download':{'downloadId'},'openFile':{'path','id'},'upload':{'path','id','expectedOrigin','field'},'navigate':{'url'},'select':{'target'},'closeTab':{'target'},'frame':{'clip'},
    'move':{'x','y'},'click':{'x','y','ref'},'drag':{'x','y','toX','toY'},'scroll':{'x','y','dy'},
    'text':{'text'},'key':{'key'},'find':{'query','role','limit','wait_ms'},'read_page':{'max_chars'}}

def validate(step):
    op=step.get('op') if isinstance(step,dict) else None
    if op not in ACTIONS:
        raise ValueError('브라우저 도구 인자 오류')
    allowed={'op'}|FIELDS_BY_OP.get(op,set())
    if op=='text':allowed.add('expectedOrigin')
    if set(step)-allowed:
        raise ValueError('브라우저 도구 인자 오류')
    required=FIELDS_BY_OP.get(op,set()) if op in ('navigate','select','closeTab','move','drag','scroll','text','key') else set()
    if required-step.keys():
        raise ValueError('필수 인자가 누락됐습니다.')
    for key,value in step.items():
        spec=STEP_FIELDS[key]
        if spec.get('type')=='string' and not isinstance(value,str):
            raise ValueError('문자열 인자 오류')
        if spec.get('type')=='integer' and (type(value) is not int or
                ('minimum' in spec and not spec['minimum']<=value<=spec['maximum'])):
            raise ValueError('숫자 인자 오류')
    if op in ('openFile','upload') and (bool(step.get('path'))==bool(step.get('id')) or
            (op=='upload' and not step.get('expectedOrigin'))):
        raise ValueError('파일 경로 또는 버전 ID와 첨부 대상 사이트를 확인하세요.')
    if op=='find' and (not (step.get('query','').strip() or step.get('role')) or len(step.get('query',''))>256):
        raise ValueError('검색할 텍스트나 역할을 지정하세요.')
    if op=='click' and ('ref' in step and set(step)!={'op','ref'} or 'ref' not in step and set(step)!={'op','x','y'}):
        raise ValueError('좌표 또는 요소 참조를 지정하세요.')


def invoke(turn,runner,fields):
    with closing(HTTPConnection('127.0.0.1',8781,timeout=180 if fields['op']=='download' else 14)) as conn:
        conn.request('POST','/internal/browser',json.dumps(dict(fields,turn=turn,runner=runner)),{'Content-Type':'application/json'})
        resp=conn.getresponse()
        result=json.load(resp)
        if resp.status!=200:
            raise ValueError(result.get('error','브라우저 요청 실패'))
        return result


def run_tool(turn,runner,scope,args):
    batch=isinstance(args,dict) and args.get('op')=='batch'
    steps=args.get('actions') if batch else [args]
    if batch and (set(args)!={'op','actions'} or not isinstance(steps,list) or not 1<=len(steps)<=8):
        raise ValueError('묶음은 1~8개 단계여야 합니다.')
    for step in steps:
        validate(step)
    if batch and sum(s['op']=='frame' for s in steps)>1:
        raise ValueError('묶음에는 스크린샷을 한 번만 넣을 수 있습니다.')
    results=[]
    images=[]
    match=None
    deadline=time.monotonic()+40
    for index,original in enumerate(steps):
        fields=dict(original)
        op=fields['op']
        try:
            if time.monotonic()>=deadline:
                raise ValueError('묶음 실행 시간 초과')
            if fields.get('ref')=='$match':
                if not batch or not match:
                    raise ValueError('이전 검색에서 요소 하나를 확인해야 합니다.')
                fields['ref']=match
            if not scope or (not batch and op in ('frame','read_page','find')):
                claim=invoke(turn,runner,{'op':'claim'})
                scope.update({k:claim[k] for k in ('lease','tab')})
            if 'expectedOrigin' in fields and op=='text':
                expected=fields['expectedOrigin']
                state=invoke(turn,runner,dict(op='tabs',**scope))
                url=next((t.get('url','') for t in state.get('tabs',[]) if t.get('id')==scope['tab']),'')
                page=urlsplit(url)
                if (state.get('tab')!=scope['tab'] or page.scheme!='https' or not page.hostname
                        or page.netloc!=page.hostname or expected.lower()!='https://'+page.hostname):
                    raise ValueError('현재 탭의 HTTPS 주소가 요청한 서버와 달라 입력하지 않았습니다.')
            wait=fields.pop('wait_ms',0)
            until=min(deadline,time.monotonic()+wait/1000)
            while True:
                data=invoke(turn,runner,dict(fields,**scope))
                scope.update({k:data.pop(k) for k in ('lease','tab')})
                if not wait or data['matches']:
                    break
                if time.monotonic()>=until:
                    raise ValueError('지정한 시간 안에 요소를 찾지 못했습니다.')
                time.sleep(min(0.2,max(0,until-time.monotonic())))
            data['activeTab']=scope['tab']
            if op=='find':
                matches=data['matches']
                match=matches[0]['ref'] if len(matches)==1 and not data['truncated'] else None
            if op in ('select','new','closeTab','navigate','openFile'):
                match=None
            image=data.pop('image',None)
            if image:
                images.append({'type':'image','mimeType':'image/jpeg','data':image})
            if batch and op!='tabs':
                data.pop('tabs',None)
            results.append(dict(op=op,**data) if batch else data)
        except (HTTPException,OSError,ValueError) as exc:
            if not batch:
                raise
            report={'completed':results,'failedStep':index+1,'error':str(exc)}
            return {'isError':True,'content':[{'type':'text','text':json.dumps(report,ensure_ascii=False)},*images]}
    output={'completed':results} if batch else results[0]
    return {'content':[{'type':'text','text':json.dumps(output,ensure_ascii=False)},*images]}


def main():
    turn,runner=sys.argv[1:]
    scope={}
    for line in sys.stdin:
        msg=json.loads(line)
        if 'id' not in msg: continue
        method=msg.get('method')
        params=msg.get('params',{})
        reply={'id':msg['id'],'jsonrpc':'2.0'}
        if method=='initialize':
            result={'protocolVersion':params['protocolVersion'],'capabilities':{'tools':{}},'serverInfo':{'name':'shared_browser','version':'1'}}
        elif method=='tools/list': result={'tools':[TOOL]}
        elif method=='ping': result={}
        elif method=='tools/call' and params.get('name')=='browser':
            try:
                result=run_tool(turn,runner,scope,params.get('arguments',{}))
            except (HTTPException,OSError,ValueError) as exc:
                result={'isError':True,'content':[{'type':'text','text':str(exc)}]}
        else:
            reply['error']={'code':-32601,'message':'Unsupported method'}
            result=None
        if result is not None: reply['result']=result
        print(json.dumps(reply),flush=True)


if __name__=='__main__': main()
