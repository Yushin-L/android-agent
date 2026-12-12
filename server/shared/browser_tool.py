"""Stdio MCP. Each server instance is bound to one active Ubuntu turn."""
import json
import sys
from http.client import HTTPConnection
from contextlib import closing

ACTIONS=['tabs','frame','navigate','new','select','closeTab','move','click','drag','scroll','text','key','download']
TOOL={'name':'browser','description':(
    'Use tabs to list every tab shared in this conversation and select a tab by its ID. Other conversations have separate tabs. Use frame before and after input to inspect the visible page, '
    'accessible elements, active tab, and any feedback region selected by the owner. Coordinates are viewport pixels. '
    'Use the optional clip to inspect a region in detail. move shows the pointer, drag moves from x,y to toX,toY. '
    'Use text for Unicode. download saves the latest completed download in the shared workspace.'),
    'inputSchema':{'type':'object','required':['op'],'additionalProperties':False,'properties':{
        'op':{'enum':ACTIONS},'url':{'type':'string'},'target':{'type':'string','description':'Tab ID for select or closeTab'},
        'text':{'type':'string'},'key':{'type':'string'},
        **{k:{'type':'integer'} for k in ('x','y','toX','toY','dy')},
        'clip':{'type':'object','required':['x','y','width','height'],'additionalProperties':False,
                'properties':{k:{'type':'integer'} for k in ('x','y','width','height')}}}}}


def invoke(turn,runner,fields):
    with closing(HTTPConnection('127.0.0.1',8781,timeout=14)) as conn:
        conn.request('POST','/internal/browser',json.dumps(dict(fields,turn=turn,runner=runner)),{'Content-Type':'application/json'})
        resp=conn.getresponse()
        result=json.load(resp)
        if resp.status!=200:
            raise ValueError(result.get('error','브라우저 요청 실패'))
        return result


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
                args=params.get('arguments',{})
                if not isinstance(args,dict) or args.get('op') not in ACTIONS or set(args)-TOOL['inputSchema']['properties'].keys():
                    raise ValueError('브라우저 도구 인자 오류')
                # A fresh observation may acquire an explicitly re-granted lease.
                # Never re-claim and replay a rejected input.
                if not scope or args['op']=='frame': scope=invoke(turn,runner,{'op':'claim'})
                data=invoke(turn,runner,dict(args,**scope))
                scope={k:data.pop(k) for k in ('lease','tab')}
                data['activeTab']=scope['tab']
                image=data.pop('image',None)
                content=[{'type':'text','text':json.dumps(data,ensure_ascii=False)}]
                if image: content.append({'type':'image','mimeType':'image/jpeg','data':image})
                result={'content':content}
            except (OSError,ValueError) as exc:
                result={'isError':True,'content':[{'type':'text','text':str(exc)}]}
        else:
            reply['error']={'code':-32601,'message':'Unsupported method'}
            result=None
        if result is not None: reply['result']=result
        print(json.dumps(reply),flush=True)


if __name__=='__main__': main()
