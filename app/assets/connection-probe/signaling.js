'use strict';
// Only ephemeral test SDP is exchanged; no agent commands or account credentials.
class SignalRoom {
  constructor(){this.code='';this.token='';this.closed=false;}
  async request(action, fields={}){
    const body=JSON.stringify({action,code:this.code,token:this.token,...fields});
    const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),10000);
    try{
      const native=location.hostname==='appassets.androidplatform.net';
      const response=await fetch(native?'/connection-probe/signal?payload='+encodeURIComponent(body):'/android-agent/connection-api',native?{signal:controller.signal,cache:'no-store'}:{method:'POST',headers:{'Content-Type':'application/json'},body,signal:controller.signal,cache:'no-store'});
      const result=await response.json();
      if(!response.ok){const e=new Error(result.error||'코드 교환에 실패했습니다. 초기화 후 다시 시도해 주세요.');e.safe=true;e.status=response.status;throw e;}
      return result;
    }finally{clearTimeout(timer);}
  }
  async create(offer){
    const result=await this.request('create',{offer});this.code=result.code;this.token=result.token;
    if(this.closed){await this.request('cancel').catch(()=>{});return null;}
    return result.code;
  }
  async join(code,mode){
    this.code=code;this.token=Array.from(crypto.getRandomValues(new Uint8Array(32)),n=>n.toString(16).padStart(2,'0')).join('');
    const result=await this.request('join',{mode});
    if(this.closed){await this.request('cancel').catch(()=>{});return null;}
    return result.offer;
  }
  close(){this.closed=true;if(this.code&&this.token)this.request('cancel').catch(()=>{});}
}
