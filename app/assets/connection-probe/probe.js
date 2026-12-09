'use strict';
(() => {
  if(new URLSearchParams(location.search).get('theme')==='dark')document.documentElement.dataset.theme='dark';
  const $ = id => document.getElementById(id);
  const ttl = 10 * 60 * 1000;
  let peer = null, channel = null, envelope = null, role = '', offerSDP = '', answerSDP = '';
  let generation = 0, timers = [], busy = false, pending = new Map(), rtt = null, roundtrips = 0, route = null;
  let signal = null;
  let remembered=false;
  const remote = window.AgentRemote;
  const previousAttempts=[];
  let lastInterruption=null;
  let report = null, protocolErrors = 0, diagnostics = null, inspecting = false;
  const freshId = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, '0')).join('');
  const status = text => { $('status').textContent = text; };
  const error = text => { $('error').textContent = text; };
  function fail(message) { const e=new Error(message);e.safe=true;throw e; }
  function renderReport() {
    if(!diagnostics)return;
    const live=peer?.connectionState==='connected'&&channel?.readyState==='open';
    report=diagnostics.export(peer,channel,{scope:remote?'remote_transport_only_no_chat_contents':'test_data_only_no_agent_commands',role:diagnostics.role||role,route,roundtrips,lastRoundtripMs:rtt,verified:!diagnostics.ended&&live&&route?.kind===diagnostics.mode&&roundtrips>0,protocolErrors,environment:/; wv\)/.test(navigator.userAgent)?'android-webview':/Android/.test(navigator.userAgent)?'android-browser':'browser',browserMajor:/Chrom(?:e|ium)\/(\d+)/.exec(navigator.userAgent)?.[1]||null,deviceAndNetworkClaim:'not_inferred_from_ice'});
    if(remote?.health)report.remoteHealth=remote.health();
    report.previousAttempts=previousAttempts;report.lastInterruption=lastInterruption;
    $('reportText').value=JSON.stringify(report,null,2);buttons();
  }
  function step(name){diagnostics?.step(name);renderReport();}
  function config(mode, input) {
    if (!input || typeof input !== 'object' || Array.isArray(input)) fail('서버 연결 설정을 가져오지 못했습니다. 다시 시도해 주세요.');
    const urls = (value, scheme) => {
      if (!Array.isArray(value) || value.length > 4 || value.some(s => typeof s !== 'string' || s.length > 300 || !scheme.test(s) || /[\s#@]/.test(s))) fail('서버 주소 형식을 확인해 주세요.');
      return value;
    };
    const stun = urls(input.stunUrls ?? ['stun:168.107.63.17:3478'], /^stuns?:[^/]+$/);
    const servers = stun.length ? [{urls: stun}] : [];
    if (mode === 'relay') {
      const turn = urls(input.turnUrls ?? [], /^turns?:[^/]+$/);
      if (!turn.length || typeof input.username !== 'string' || !input.username || input.username.length > 256 || typeof input.credential !== 'string' || !input.credential || input.credential.length > 256) fail('중계 시험에는 TURN 주소와 인증 정보를 가져오지 못했습니다. 다시 시도해 주세요.');
      servers.push({urls: turn, username: input.username, credential: input.credential});
    }
    return {iceServers: servers, iceTransportPolicy: mode === 'relay' ? 'relay' : 'all'};
  }
  function encode(value) { return 'AA1.' + btoa(unescape(encodeURIComponent(JSON.stringify(value)))).replace(/\+/g,'-').replace(/\//g,'_').replace(/=+$/,''); }
  function decode(text) {
    text = text.trim();
    if (text.length > 150000 || !/^AA1\.[A-Za-z0-9_-]+$/.test(text)) fail('연결 코드 형식을 확인해 주세요.');
    let value;
    try { value = JSON.parse(decodeURIComponent(escape(atob(text.slice(4).replace(/-/g,'+').replace(/_/g,'/'))))); } catch (_) { fail('연결 코드를 읽지 못했습니다. 전체 코드를 복사해 주세요.'); }
    if (!value || value.v !== 1 || !['offer','answer'].includes(value.type) || !['direct','relay'].includes(value.mode) || !/^[a-f0-9]{32}$/.test(value.session) || !Number.isSafeInteger(value.created) || !Number.isSafeInteger(value.expires) || value.created > Date.now()+30000 || value.expires <= Date.now() || value.expires-value.created !== ttl || typeof value.sdp !== 'string' || value.sdp.length > 100000) fail('만료되었거나 지원하지 않는 연결 코드입니다. 새로 시작해 주세요.');
    const media = value.sdp.match(/^m=.*$/gm) || [];
    if (media.length !== 1 || !media[0].startsWith('m=application ') || !/^a=fingerprint:sha-256 /m.test(value.sdp)) fail('데이터 연결 시험용 코드만 사용할 수 있습니다.');
    if (value.mode === 'direct' && / typ relay(?: |\r?$)/m.test(value.sdp)) fail('직접 연결 코드에 중계 경로가 들어 있습니다.');
    return value;
  }
  function buttons() {
    $('create').disabled = busy || !!peer;
    $('apply').disabled = busy || !!peer;
    $('copy').disabled = !$('outgoing').value;
    $('ping').disabled = !channel || channel.readyState !== 'open';
    $('report').disabled = !report;
    $('mode').disabled = !!peer || busy;
  }
  function reset(reason='user_reset') {
    if(typeof reason!=='string')reason='user_reset';
    // Capture before close() clears authorization/heartbeat and before closing ICE.
    if(diagnostics&&!diagnostics.ended){
      renderReport();
      const snapshot=JSON.parse(JSON.stringify({...report,previousAttempts:undefined,lastInterruption:undefined}));
      snapshot.ended=reason;snapshot.capturedAt=new Date().toISOString();
      snapshot.events=snapshot.events.slice(-40);
      previousAttempts.push(snapshot);while(previousAttempts.length>3)previousAttempts.shift();
      if(reason==='heartbeat_timeout')lastInterruption=snapshot;
    }
    remote?.closed();
    if(diagnostics){diagnostics.ended=reason;diagnostics.event('ended',{reason});}
    generation++; remembered=false;signal?.close();signal=null; inspecting=false; timers.forEach(clearInterval); timers=[];
    for (const p of pending.values()) clearTimeout(p.timer);
    pending.clear();
    if(channel) channel.close(); if(peer) peer.close();
    route=null;renderReport();
    peer=null; channel=null; envelope=null; role=''; offerSDP=''; answerSDP='';
    busy=false; rtt=null; roundtrips=0; route=null; protocolErrors=0;
    for (const id of ['outgoing','incoming']) $(id).value='';
    $('route').textContent='확인 전'; $('roundtrip').textContent='확인 전'; $('verification').textContent='확인 전';
    status('연결 전'); error(''); buttons();
  }
  async function gather(pc, gen) {
    if(pc.iceGatheringState==='complete') return;
    await new Promise((resolve,reject) => {
      const cleanup=()=>{clearTimeout(timer);pc.removeEventListener('icegatheringstatechange',change);};
      const change=()=>{if(pc.iceGatheringState==='complete'){cleanup();resolve();}};
      const timer=setTimeout(()=>{cleanup();if(gen===generation)step('gather_timeout');const e=new Error('경로 수집 시간이 초과되었습니다. 서버 설정과 네트워크를 확인해 주세요.');e.safe=true;reject(e);},20000);
      pc.addEventListener('icegatheringstatechange',change);
    });
    if(gen!==generation) fail('종료된 연결입니다.');
  }
  function wireChannel(dc, gen) {
    if(channel || dc.label!==(remote?'android-agent-remote-v1':'agent-connectivity-v1')){dc.close();return;}
    channel=dc;
    dc.onopen=()=>{if(gen!==generation)return;step('channel_open');status('데이터 채널 열림 · 왕복 확인 중');buttons();ping();remote?.open({session:envelope.session,expires:envelope.expires,verification:verification(),binding:binding(),send:value=>{if(gen!==generation||dc.readyState!=='open'||dc.bufferedAmount>262144)return false;try{dc.send(value);return true;}catch(_){return false;}},end:()=>reset('remote_closed')});};
    dc.onclose=()=>{if(gen!==generation)return;for(const p of pending.values())clearTimeout(p.timer);pending.clear();remote?.closed();step('channel_closed');status('연결 종료됨');buttons();};
    dc.onerror=e=>{if(gen===generation){diagnostics?.failure('channel',e.error||new Error());renderReport();error('데이터 채널 오류가 발생했습니다. 초기화 후 다시 시험해 주세요.');}};
    dc.onmessage=event=>{
      if(gen!==generation)return;
      if(remote&&remote.receive(event.data))return;
      if(typeof event.data!=='string'||event.data.length>1024){protocolErrors++;return;}
      let m;try{m=JSON.parse(event.data);}catch(_){protocolErrors++;return;}
      if(!m||m.session!==envelope.session||!['ping','pong'].includes(m.type)||typeof m.id!=='string'||!/^[a-f0-9]{32}$/.test(m.id)||m.payload!=='android-agent-probe-v1'){protocolErrors++;return;}
      if(m.type==='ping'){
        if(dc.bufferedAmount<65536)dc.send(JSON.stringify({...m,type:'pong'}));
      }else if(pending.has(m.id)){
        const p=pending.get(m.id);clearTimeout(p.timer);pending.delete(m.id);rtt=Math.round((performance.now()-p.time)*10)/10;roundtrips++;diagnostics?.event('pong',{roundtrips,rtt});
        if($('error').textContent==='데이터 왕복 시간이 초과되었습니다.')error('');$('roundtrip').textContent=`${roundtrips}회 성공 · ${rtt} ms`;inspect(gen);
      }
    };
  }
  function begin(mode, identity, side, settings) {
    if(!window.RTCPeerConnection)fail('이 브라우저/WebView는 WebRTC를 지원하지 않습니다. 최신 브라우저로 열어 주세요.');
    const configuration=config(mode,settings);diagnostics.configure(configuration);
    const pc=new RTCPeerConnection(configuration);peer=pc;envelope=identity;role=side;diagnostics.trialId=identity.session;diagnostics.role=side;step('peer_created');
    $('mode').value=mode;modeHelp();
    const gen=generation;
    pc.ondatachannel=e=>{if(gen===generation)wireChannel(e.channel,gen);};
    pc.onicecandidate=e=>{if(gen===generation){diagnostics.candidate(e.candidate);renderReport();}};
    pc.onicecandidateerror=e=>{if(gen===generation){diagnostics.serverError(e,configuration);renderReport();}};
    for(const name of ['iceconnectionstatechange','icegatheringstatechange','signalingstatechange'])pc.addEventListener(name,()=>{if(gen===generation){diagnostics.event(name,{ice:pc.iceConnectionState,gathering:pc.iceGatheringState,signaling:pc.signalingState});renderReport();inspect(gen);}});
    pc.onconnectionstatechange=()=>{
      if(gen!==generation)return;
      diagnostics.event('connection_state',{state:pc.connectionState});renderReport();inspect(gen);
      if(pc.connectionState==='failed'){remote?.closed();step('connection_failed');status('연결 실패');error('경로를 연결하지 못했습니다. 직접 모드라면 양쪽을 초기화하고 TURN 중계로 다시 시험해 주세요.');}
      else if(pc.connectionState==='disconnected'){remote?.closed();status(remote?'연결 끊김 · 새 코드로 다시 연결하세요':'연결 끊김 · 재연결 확인 중');}
      else if(pc.connectionState==='connecting')status('기기 연결 중');
      buttons();
    };
    timers.push(setInterval(()=>inspect(gen),1000));
    timers.push(setTimeout(()=>{if(gen!==generation)return;reset('expired');status('연결 시간이 만료되어 종료했습니다. 새 코드로 다시 연결하세요.');},Math.max(1,identity.expires-Date.now())));
    buttons();return pc;
  }
  function ping() {
    if(!channel||channel.readyState!=='open'||pending.size>=4||channel.bufferedAmount>65536)return;
    const id=freshId(),gen=generation;
    const timer=setTimeout(()=>{pending.delete(id);if(gen===generation){diagnostics?.event('ping_timeout');renderReport();error('데이터 왕복 시간이 초과되었습니다.');buttons();}},5000);
    pending.set(id,{time:performance.now(),timer});
    channel.send(JSON.stringify({type:'ping',session:envelope.session,id,payload:'android-agent-probe-v1'}));
  }
  async function inspect(gen) {
    const pc=peer;if(!pc||gen!==generation||inspecting)return;
    inspecting=true;
    try {
      const stats=await pc.getStats();if(gen!==generation)return;
      const snapshot=diagnostics.sample(pc,stats,channel);
      const selected=snapshot.pairs.find(p=>p.selected);
      route=null;
      if(selected?.local&&selected?.remote){
        const local=selected.local,remote=selected.remote;
        route={kind:local.type==='relay'||remote.type==='relay'?'relay':'direct',localType:local.type,remoteType:remote.type,protocol:local.protocol,relayProtocol:local.relayProtocol};
        $('route').textContent=`${route.kind==='relay'?'TURN 중계':'직접 연결'} · ${route.localType} ↔ ${route.remoteType} · ${route.protocol}`;
      }else $('route').textContent=pc.connectionState==='failed'?'선택된 경로 없음 · 진단 기록 확인':'선택 경로 확인 중';
      renderReport();
      const live=pc.connectionState==='connected'&&channel?.readyState==='open';
      if(live)status(report.verified?'선택한 경로로 연결·데이터 왕복 확인 완료':'경로 연결됨 · 데이터 왕복 확인 필요');
      if(route&&envelope.mode!==route.kind)error('요청한 모드와 실제 경로가 다릅니다. 검증 성공으로 처리하지 않습니다.');
    }catch(e){if(gen===generation){diagnostics.failure('get_stats',e);renderReport();error('연결 통계를 읽지 못했습니다.');}}
    finally{if(gen===generation)inspecting=false;}
  }
  function binding(){
    const a=offerSDP.match(/^a=fingerprint:sha-256 (.+)$/m),b=answerSDP.match(/^a=fingerprint:sha-256 (.+)$/m);
    return a&&b?a[1].trim().replace(/:/g,'').toUpperCase()+' / '+b[1].trim().replace(/:/g,'').toUpperCase():'';
  }
  function verification() {
    const a=offerSDP.match(/^a=fingerprint:sha-256 ([A-Fa-f0-9:]+)/m),b=answerSDP.match(/^a=fingerprint:sha-256 ([A-Fa-f0-9:]+)/m);
    if(a&&b)$('verification').textContent=a[1].replace(/:/g,'').slice(0,12).toUpperCase()+' / '+b[1].replace(/:/g,'').slice(0,12).toUpperCase();
    return a&&b?$('verification').textContent:'';
  }
  async function output(pc, gen, type) {
    step('gathering');await gather(pc,gen);if(gen!==generation)return;step('gather_complete');
    const sdp=pc.localDescription.sdp;
    if(!/^a=candidate:/m.test(sdp))fail('연결 후보를 찾지 못했습니다. TURN 인증값·만료·포트와 네트워크를 확인해 주세요.');
    if(type==='offer')offerSDP=sdp;else answerSDP=sdp;
    const wire={...envelope,type,sdp};decode(encode(wire));
    if(remembered){verification();await window.RemotePair.exchange(type,wire,gen);return;}
    if(type==='offer'){
      const room=signal,code=await room.create(wire);if(gen!==generation)return;
      $('outgoing').value=code;step('offer_code_ready');status('6자리 코드 준비됨 · 다른 기기에서 입력해 주세요 (2분 이내)');
      pollAnswer(room,gen);
    }else{
      await signal.request('answer',{answer:wire});if(gen!==generation)return;
      step('answer_sent');status('응답 자동 전송됨 · 기기 연결 중');
    }
    verification();
  }
  async function pollAnswer(room,gen){
    try{
      while(gen===generation&&!room.closed){
        const result=await room.request('poll');if(gen!==generation)return;
        if(result.answer){await applyAnswer(decode(encode(result.answer)),gen);room.close();return;}
        await new Promise(resolve=>setTimeout(resolve,500));
      }
    }catch(e){if(gen===generation){diagnostics.failure('signal_poll',e);step('signaling_failed');error(e.safe?e.message:'코드 교환 서버에 연결하지 못했습니다. 초기화 후 다시 시도해 주세요.');status('코드 교환 중단');}}
  }
  async function create() {
    if(peer)fail('새 시험 전에 연결을 초기화해 주세요.');
    const gen=generation,created=Date.now();signal=new SignalRoom();
    status('서버 연결 준비 중');step('server_config_loading');
    const settings=await signal.request('config',{mode:$('mode').value});if(gen!==generation)return;
    const pc=begin($('mode').value,{v:1,session:freshId(),mode:$('mode').value,created,expires:created+ttl},'offer',settings);
    wireChannel(pc.createDataChannel(remote?'android-agent-remote-v1':'agent-connectivity-v1',{ordered:true}),gen);
    status('연결 경로 수집 중');await pc.setLocalDescription(await pc.createOffer());if(gen!==generation)return;step('local_offer_applied');await output(pc,gen,'offer');
  }
  async function apply() {
    const code=$('incoming').value.trim(),gen=generation;
    if(!/^[0-9]{6}$/.test(code))fail('6자리 숫자 코드를 입력해 주세요.');
    if(peer)fail('새 시험 전에 연결을 초기화해 주세요.');
    const room=new SignalRoom();signal=room;
    status('상대 연결 정보를 가져오는 중');
    const received=await room.join(code,$('mode').value);if(gen!==generation)return;
    const wire=decode(encode(received));
    if(wire.type!=='offer')fail('시작 코드가 아닙니다. 새 코드를 만들어 주세요.');
    status('서버 연결 준비 중');step('server_config_loading');
    const settings=await room.request('config',{mode:wire.mode});if(gen!==generation)return;
    const {sdp,type,...identity}=wire,pc=begin(wire.mode,identity,'answer',settings);offerSDP=sdp;
    status('상대 연결 정보 적용·경로 수집 중');await pc.setRemoteDescription({type,sdp});if(gen!==generation)return;
    diagnostics.remote(sdp);step('remote_offer_applied');
    await pc.setLocalDescription(await pc.createAnswer());if(gen!==generation)return;
    step('local_answer_applied');await output(pc,gen,'answer');
    if(gen===generation)$('incoming').value='';
  }
  async function applyAnswer(wire,gen){
    if(!peer||role!=='offer'||wire.type!=='answer'||peer.signalingState!=='have-local-offer'||wire.session!==envelope.session||wire.mode!==envelope.mode||wire.created!==envelope.created||wire.expires!==envelope.expires)fail('현재 시험에 해당하는 응답이 아닙니다.');
    await peer.setRemoteDescription({type:'answer',sdp:wire.sdp});if(gen!==generation)return;
    diagnostics.remote(wire.sdp);step('remote_answer_applied');answerSDP=wire.sdp;verification();
    $('outgoing').value='';role='offer-connected';diagnostics.role=role;renderReport();status('응답 자동 적용됨 · 기기 연결 중');
  }
  async function pairedOffer(){
    reset('renew');const gen=generation,created=Date.now();diagnostics=new ProbeDiagnostics('relay');remembered=true;
    const settings=await window.RemotePair.config();if(gen!==generation)return;
    const pc=begin('relay',{v:1,session:freshId(),mode:'relay',created,expires:created+ttl},'offer',settings);
    wireChannel(pc.createDataChannel('android-agent-remote-v1',{ordered:true}),gen);
    await pc.setLocalDescription(await pc.createOffer());await output(pc,gen,'offer');
  }
  async function pairedAnswer(value){
    reset('renew');const gen=generation;diagnostics=new ProbeDiagnostics('relay');remembered=true;
    const wire=decode(encode(value)),settings=await window.RemotePair.config();if(gen!==generation)return;
    const {sdp,type,...identity}=wire,pc=begin('relay',identity,'answer',settings);offerSDP=sdp;
    await pc.setRemoteDescription({type,sdp});if(gen!==generation)return;diagnostics.remote(sdp);
    await pc.setLocalDescription(await pc.createAnswer());await output(pc,gen,'answer');
  }
  window.RemoteTransport={offer:pairedOffer,answer:pairedAnswer,applyAnswer:wire=>applyAnswer(decode(encode(wire)),generation),reset:reason=>reset(reason==='heartbeat_timeout'?'heartbeat_timeout':'renew'),verification};
  async function action(fn) {
    if(busy)return;if(!peer){diagnostics=new ProbeDiagnostics($('mode').value);report=null;route=null;roundtrips=0;rtt=null;protocolErrors=0;}
    busy=true;error('');diagnostics.event('action',{operation:fn.name});renderReport();buttons();const gen=generation;
    try{await fn();}catch(e){if(gen===generation){signal?.close();diagnostics.failure(diagnostics.stage,e);renderReport();error(e.safe?e.message:'연결 처리에 실패했습니다. 초기화 후 다시 시도하거나 진단 기록을 복사해 주세요.');}}
    finally{if(gen===generation){busy=false;buttons();}}
  }
  async function copy(id) {
    const input=$(id);try{await navigator.clipboard.writeText(input.value);error('');}catch(_){input.focus();input.select();error('선택된 내용을 직접 복사해 주세요.');}
  }
  function modeHelp(){ $('modeHelp').textContent=$('mode').value==='relay'?'우리 서버를 통해 기기를 연결합니다. 중계 인증 정보는 자동으로 가져옵니다.':'STUN으로 직접 경로를 찾습니다. 직접 연결이 막혀도 중계로 바꾸지 않습니다.'; }
  $('create').onclick=()=>action(create);$('apply').onclick=()=>action(apply);$('reset').onclick=reset;
  $('incoming').addEventListener('keydown',e=>{if(e.key==='Enter'&&!$('apply').disabled)action(apply);});
  $('copy').onclick=()=>copy('outgoing');$('report').onclick=()=>copy('reportText');$('ping').onclick=ping;$('mode').onchange=modeHelp;
  document.addEventListener('visibilitychange',()=>{if(diagnostics&&!diagnostics.ended){diagnostics.event('visibility',{state:document.visibilityState});renderReport();}});
  window.addEventListener('pagehide',()=>reset('page_hidden'));
  modeHelp();buttons();
})();
