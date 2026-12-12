'use strict';
(()=>{
 const fields=new URLSearchParams(location.hash.slice(1));
 history.replaceState(null,'',location.pathname);
 const key='freehand.web.login';
 window.addEventListener('DOMContentLoaded',()=>{
  const status=document.getElementById('progress'),approve=document.getElementById('approve');
  const retry='웹 설정에서 연결을 취소한 뒤 PC 도우미를 다시 실행하세요.';
  async function call(action,data={}){
   const response=await fetch('api',{method:'POST',headers:{'Content-Type':'application/json'},
    credentials:'same-origin',redirect:'error',body:JSON.stringify({action,...data})});
   if(response.status===401)throw Error('공유 웹에 로그인한 브라우저에서 도우미를 실행하세요.');
   if(!response.ok)throw Error((await response.json()).error||retry);
   return response.json();
  }
  function fail(error){
   status.textContent='연결하지 못했습니다. '+(error instanceof TypeError?retry:error.message);
  }
  async function begin(port,listener){
   approve.hidden=true;
   const result=await call('model_login',{port,listener});
   if(result.state==='connected'){status.textContent='웹 계정이 이미 연결되어 있습니다.';return;}
   const url=new URL(result.url),state=url.searchParams.get('state');
   if(url.origin!=='https://auth.openai.com'||url.pathname!=='/api/accounts/authorize'||
      url.searchParams.get('redirect_uri')!=='http://127.0.0.1:'+port+'/auth/callback'||
      !state?.startsWith(listener+'.'))throw Error(retry);
   sessionStorage.setItem(key,state);
   location.replace(url.href);
  }
  async function finish(){
   const state=sessionStorage.getItem(key);
   if(!state||state!==fields.get('state'))throw Error(retry);
   sessionStorage.removeItem(key);
   const callback=Object.fromEntries(fields);
   for(const name of [...fields.keys()])fields.delete(name);
   await call('model_login_complete',{callback});
   if(callback.error){status.textContent='승인이 취소되었습니다. 이 창을 닫으세요.';return;}
   status.textContent='Ubuntu에서 계정 연결을 확인하고 있습니다.';
   for(let i=0;i<75;i++){
    await new Promise(resolve=>setTimeout(resolve,1000));
    const result=await call('model_login_status');
    if(result.state==='connected'){status.textContent='Ubuntu에 ChatGPT 계정이 연결되었습니다. 이 창을 닫으세요.';return;}
    if(result.state!=='exchanging')break;
   }
   throw Error(retry);
  }
  const port=Number(fields.get('port')),listener=fields.get('listener');
  if(fields.has('state'))finish().catch(fail);
  else if(Number.isInteger(port)&&port>=1024&&port<=65535&&/^[a-zA-Z0-9_-]{22}$/.test(listener||'')){
   status.textContent='이 PC에서 로그인 도우미를 직접 실행한 경우에만 승인하세요. 연결한 계정은 '+location.host+'의 Ubuntu에서 웹 대화에 사용됩니다.';
   approve.hidden=false;
   approve.onclick=()=>begin(port,listener).catch(fail);
  }else status.textContent=retry;
 });
})();
