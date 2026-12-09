'use strict';
// Web-only export: capture this page's report, never read the system clipboard.
(() => {
  const report=document.getElementById('reportText');
  const reportButton=document.getElementById('report');
  const notice=document.createElement('p');notice.id='exportStatus';notice.className='muted';notice.setAttribute('role','status');
  const identity=document.createElement('p');identity.id='reportIdentity';identity.className='muted';
  const download=document.createElement('button');download.id='downloadReport';download.className='secondary';download.textContent='진단 JSON 파일 저장';download.disabled=true;
  reportButton.parentElement.append(download);reportButton.parentElement.after(identity,notice);
  const label=document.createElement('label');label.htmlFor='exportSnapshot';label.textContent='고정된 복사본 · 이 칸에서 Ctrl+A → Ctrl+C';
  const frozen=document.createElement('textarea');frozen.id='exportSnapshot';frozen.readOnly=true;frozen.rows=5;frozen.spellcheck=false;
  const manual=document.createElement('div');manual.hidden=true;manual.append(label,frozen);report.after(manual);
  function snapshot(){
    try{const value=JSON.parse(report.value);if(value.schema!==2||!['browser','android-browser','android-webview'].includes(value.environment))return null;return {value,text:JSON.stringify(value,null,2)};}catch(_){return null;}
  }
  function caption(value){return `${value.environment==='browser'?'PC/웹 브라우저':value.environment==='android-webview'?'Android 앱':'Android 브라우저'} · ${value.role?.startsWith('offer')?'시작측':value.role==='answer'?'응답측':'시작 전'} · ${value.at||''}`;}
  function update(){const s=snapshot();download.disabled=!s;identity.textContent=s?'이 화면의 기록: '+caption(s.value):'이 화면에서 시험을 시작하면 진단 파일을 저장할 수 있습니다.';}
  function legacyCopy(text){
    // Synchronous user gesture works on HTTP Chromium, where Clipboard API is absent.
    manual.hidden=false;frozen.value=text;frozen.focus();frozen.select();
    try{if(document.execCommand('copy')){manual.hidden=true;return true;}}catch(_){}
    return false;
  }
  async function copy(id){
    const s=id==='reportText'?snapshot():null;
    const text=s?s.text:document.getElementById(id).value;
    if(!text){notice.textContent='복사할 내용이 아직 없습니다.';return;}
    const done=()=>{notice.textContent='복사 완료'+(s?' · '+caption(s.value):' · 연결 코드');};
    if(legacyCopy(text)){done();return;}
    if(navigator.clipboard?.writeText){try{await navigator.clipboard.writeText(text);manual.hidden=true;done();return;}catch(_){}}
    notice.textContent='자동 복사가 되지 않았습니다. 아래 고정된 복사본을 Ctrl+C로 복사하거나 진단 JSON 파일 저장을 사용하세요.';
  }
  reportButton.onclick=()=>copy('reportText');
  document.getElementById('copy').onclick=()=>copy('outgoing');
  download.onclick=()=>{
    const s=snapshot();if(!s)return;
    const blob=new Blob([s.text+'\n'],{type:'application/json'}),url=URL.createObjectURL(blob),a=document.createElement('a');
    const trial=/^[a-f0-9]{32}$/.test(s.value.trialId||'')?s.value.trialId.slice(0,8):'unassigned';
    a.href=url;a.download=`agent-diagnostic-${s.value.environment}-${trial}-${Date.now()}.json`;
    document.body.append(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(url),30000);
    notice.textContent='진단 파일 다운로드 요청 · '+caption(s.value);
  };
  const timer=setInterval(update,500);window.addEventListener('pagehide',()=>clearInterval(timer));update();
})();
