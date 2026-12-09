'use strict';
// Seven-day authorization is separate from short-lived ICE/TURN sessions. No command replay.
(() => {
 const host=new URLSearchParams(location.search).get('host')==='1',key='android-agent.remote.v1';
 let pair=null,context=null,api=null,inFlight=false,lastOffer='',next=0,opened=0,epoch=0,stopped=false,owned=host;
 const valid=p=>p&&/^[a-f0-9]{32}$/.test(p.link)&&/^[a-f0-9]{64}$/.test(p.web)&&Number.isSafeInteger(p.expires)&&p.expires*1000>Date.now()&&(!host||/^[a-f0-9]{64}$/.test(p.phone));
 function persist(){if(!host)try{if(pair)localStorage.setItem(key,JSON.stringify(pair));else localStorage.removeItem(key);}catch(_){api?.state('이 브라우저에서는 기기를 저장하지 못했습니다.');}}
 async function request(action,fields={},value=pair){if(!value)throw new Error('No device grant');return new SignalRoom().request(action,{link:value.link,role:host?'phone':'web',token:host?value.phone:value.web,...fields});}
 async function proof(role,c=context){const k=await crypto.subtle.importKey('raw',new TextEncoder().encode(pair.web),{name:'HMAC',hash:'SHA-256'},false,['sign']);const bytes=await crypto.subtle.sign('HMAC',k,new TextEncoder().encode(role+'|'+c.session+'|'+c.binding));return Array.from(new Uint8Array(bytes),x=>x.toString(16).padStart(2,'0')).join('');}
 async function forget(notify=true){const old=pair;pair=null;stopped=true;epoch++;context=null;lastOffer='';persist();if(notify)api?.native({type:'forget'});if(old)request('link_revoke',{},old).catch(()=>{});}
 function renew(reason='renew'){context=null;window.RemoteTransport.reset(reason);next=0;}
 async function tick(){
  if(!api||!owned||!valid(pair)||stopped||inFlight)return;
  if(context){if(!host&&Date.now()-opened>8*60000){renew();}else return;}
  if(Date.now()<next)return;inFlight=true;const turn=epoch;
  try{
   if(host){const reply=await request('link_poll');if(turn!==epoch)return;if(reply.offer&&reply.offer.session!==lastOffer){lastOffer=reply.offer.session;await RemoteTransport.answer(reply.offer);}}
   else{await RemoteTransport.offer();}
   next=Date.now()+3000;
  }catch(e){next=Date.now()+5000;if(e.status===403){await forget();api.state('연결 권한이 만료되었거나 해제되었습니다. 새 코드로 연결하세요.');}else api.state('폰과 다시 연결하는 중입니다. 요청은 자동 재전송하지 않습니다.');}
  finally{inFlight=false;}
 }
 window.RemotePair={
  bind(value){api=value;},hasPair:()=>valid(pair),
  async register(value){if(!valid(value))return;pair=value;stopped=false;epoch++;try{await request('link_register',{phone:pair.phone,web:pair.web,expires:pair.expires});api.send({type:'remember',pair:{link:pair.link,web:pair.web,expires:pair.expires}});}catch(_){api.state('PC 기억에 실패했습니다. 새 코드로 다시 연결해 주세요.');}},
  restore(value){if(!valid(value))return;pair=value;stopped=false;epoch++;next=0;tick();},
  remember(value){if(host||!valid(value))return;pair=value;stopped=false;persist();},
  async open(value){context=value;opened=Date.now();if(!host&&valid(pair)){try{api.send({type:'hello',link:pair.link,proof:await proof('web',value)});}catch(_){api.state('기기 확인에 실패했습니다. 다시 연결해 주세요.');}}},
  closed(){context=null;next=Date.now()+3000;},
  async authorized(message){if(!pair||host)return true;if(!context||message.proof!==await proof('phone')){await forget();RemoteTransport.reset();api.state('기기 확인에 실패했습니다. 새 코드로 연결하세요.');return false;}return true;},
  receiveHello(message){if(host&&valid(pair)&&context&&message.link===pair.link)api.native({type:'resume',connection:context.session,binding:context.binding,expires:context.expires,proof:message.proof});},
  reconnect:renew,
  config:()=>request('link_config'),
  async exchange(type,wire){
   const turn=epoch;if(type==='answer'){await request('link_answer',{answer:wire});return;}
   await request('link_offer',{offer:wire});const until=Date.now()+35000;
   while(turn===epoch&&Date.now()<until){const reply=await request('link_poll');if(turn!==epoch)return;if(reply.answer&&reply.answer.session===wire.session){await RemoteTransport.applyAnswer(reply.answer);return;}await new Promise(r=>setTimeout(r,750));}
   throw new Error('Pairing unavailable');
  },forget,
 };
 document.addEventListener('DOMContentLoaded',()=>{
  if(!host)try{const value=JSON.parse(localStorage.getItem(key));if(valid(value)){pair=value;next=0;}else localStorage.removeItem(key);}catch(_){}
  document.getElementById('reset').addEventListener('click',()=>forget(),{capture:true});
  document.getElementById('create').addEventListener('click',()=>{if(pair)forget();},{capture:true});
  if(!host){
   // Only one controller tab may own this browser's device key and rendezvous mailbox.
   document.getElementById('create').disabled=true;
   if(navigator.locks)navigator.locks.request('android-agent-remote-controller',{ifAvailable:true},async lock=>{
    if(!lock){api.state('다른 탭에서 폰을 사용 중입니다. 그 탭을 닫고 새로고침하세요.');return;}
    owned=true;document.getElementById('create').disabled=false;tick();await new Promise(()=>{});
   });else api.state('이 브라우저는 연결 기억을 지원하지 않습니다. 최신 브라우저로 열어 주세요.');
  }else tick();
 });
 setInterval(()=>{if(pair&&!valid(pair)){forget();api?.state('7일 연결 권한이 만료되었습니다. 새 코드로 연결하세요.');RemoteTransport.reset();}else tick();},1500);
})();
