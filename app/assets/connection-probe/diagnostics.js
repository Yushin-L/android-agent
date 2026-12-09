'use strict';
// Build diagnostic DTOs from an allowlist; never serialize RTC objects, SDP or errors.
(() => {
  const pick=(v,allowed)=>allowed.includes(v)?v:null;
  const num=v=>typeof v==='number'&&Number.isFinite(v)&&v>=0?v:null;
  const kind=v=>pick(v,['host','srflx','prflx','relay']);
  const protocol=v=>pick(v,['udp','tcp','tls']);
  const exception=e=>pick(e?.name,['Error','TypeError','SyntaxError','InvalidStateError','OperationError','NotSupportedError','NotAllowedError','RTCError'])||'OtherError';
  class ProbeDiagnostics {
    constructor(mode) {
      this.startedAt=new Date().toISOString();this.start=performance.now();this.mode=mode;
      this.events=[];this.droppedEvents=0;this.ids=new Map();this.pairStates=new Map();
      this.localEvents={host:0,srflx:0,prflx:0,relay:0,unknown:0};
      this.remoteDeclared={host:0,srflx:0,prflx:0,relay:0,unknown:0};
      this.latest=null;this.lastSelected=null;this.lastPairSnapshot=null;this.ended=null;this.stage='starting';
      this.lastError=null;this.servers=[];this.trialId=null;
      this.transportState='';
    }
    id(raw) {
      if(!raw)return null;
      if(!this.ids.has(raw)&&this.ids.size<512)this.ids.set(raw,'item-'+(this.ids.size+1));
      return this.ids.get(raw)||'unlisted';
    }
    event(type,data={}) {
      this.events.push({ms:Math.round(performance.now()-this.start),type,...data});
      if(this.events.length>160){this.events.splice(40,1);this.droppedEvents++;}
    }
    step(stage) {this.stage=stage;this.event('stage',{stage});}
    failure(stage,e) {
      this.lastError={stage,exception:exception(e),detail:pick(e?.errorDetail,['data-channel-failure','dtls-failure','fingerprint-failure','sctp-failure','sdp-syntax-error','hardware-encoder-not-available','hardware-encoder-error']),receivedAlert:num(e?.receivedAlert),sentAlert:num(e?.sentAlert),sctpCauseCode:num(e?.sctpCauseCode)};
      this.event('failure',this.lastError);
    }
    configure(configuration) {
      for(const server of configuration.iceServers||[])for(const url of [].concat(server.urls||[])) {
        const scheme=/^(stun|stuns|turn|turns):/.exec(url)?.[1]||'unknown';
        this.servers.push({server:'server-'+(this.servers.length+1),scheme,transport:/[?&]transport=tcp(?:&|$)/.test(url)?'tcp':'default',authenticated:!!server.username});
      }
    }
    candidate(candidate) {
      if(!candidate){this.event('candidate_end');return;}
      const type=kind(candidate.type);this.localEvents[type||'unknown']++;
      this.event('local_candidate',{candidateType:type,protocol:protocol(candidate.protocol)});
    }
    remote(text) {
      // Count types only; text is discarded and never attached to an event/report.
      for(const line of text.split(/\r?\n/))if(line.startsWith('a=candidate:')) {
        const type=kind(/ typ (\w+)/.exec(line)?.[1]);this.remoteDeclared[type||'unknown']++;
      }
      this.event('remote_candidates',{counts:{...this.remoteDeclared}});
    }
    serverError(e,configuration) {
      const urls=(configuration?.iceServers||[]).flatMap(s=>[].concat(s.urls||[]));
      const index=urls.indexOf(e.url);
      this.event('ice_server_error',{server:index<0?null:'server-'+(index+1),code:num(e.errorCode),meaning:e.errorCode===701?'server_unreachable_on_some_local_candidates':'server_reported_error'});
      // errorText, URL, address and port can contain secrets/private addresses.
    }
    sample(pc,stats,channel) {
      const counts={local:{host:0,srflx:0,prflx:0,relay:0,unknown:0},remote:{host:0,srflx:0,prflx:0,relay:0,unknown:0}};
      const pairs=[],transports=[];let selected=null;
      for(const s of stats.values()) {
        if(s.type==='local-candidate'||s.type==='remote-candidate')counts[s.type==='local-candidate'?'local':'remote'][kind(s.candidateType)||'unknown']++;
        if(s.type==='transport'&&s.selectedCandidatePairId)selected=s.selectedCandidatePairId;
      }
      if(!selected)for(const s of stats.values())if(s.type==='candidate-pair'&&s.selected===true&&s.state==='succeeded')selected=s.id;
      const candidate=s=>s?{type:kind(s.candidateType),protocol:protocol(s.protocol),relayProtocol:protocol(s.relayProtocol),tcpType:pick(s.tcpType,['active','passive','so'])}:null;
      for(const s of stats.values()) {
        if(s.type==='transport'&&transports.length<4)transports.push({dtlsState:pick(s.dtlsState,['new','connecting','connected','closed','failed']),iceRole:pick(s.iceRole,['controlling','controlled','unknown'])});
        if(s.type!=='candidate-pair')continue;
        const p={id:this.id(s.id),state:pick(s.state,['frozen','waiting','in-progress','failed','succeeded']),selected:s.id===selected,nominated:s.nominated===true,local:candidate(stats.get(s.localCandidateId)),remote:candidate(stats.get(s.remoteCandidateId))};
        for(const field of ['requestsSent','responsesReceived','requestsReceived','responsesSent','consentRequestsSent','bytesSent','bytesReceived','packetsSent','packetsReceived','currentRoundTripTime'])p[field]=num(s[field]);
        const marker=p.state+':'+p.selected;
        if(this.pairStates.get(p.id)!==marker){if(this.pairStates.size<512)this.pairStates.set(p.id,marker);this.event('pair_state',{...p});}
        pairs.push(p);
      }
      pairs.sort((a,b)=>Number(b.selected)-Number(a.selected));
      const sample={at:new Date().toISOString(),connectionState:pc.connectionState,iceConnectionState:pc.iceConnectionState,iceGatheringState:pc.iceGatheringState,signalingState:pc.signalingState,localDescriptionApplied:!!pc.localDescription,remoteDescriptionApplied:!!pc.remoteDescription,channelState:channel?.readyState||'absent',sctpState:pick(pc.sctp?.state,['connecting','connected','closed']),candidateCounts:counts,pairs:pairs.slice(0,24),omittedPairs:Math.max(0,pairs.length-24),transports};
      const chosen=pairs.find(p=>p.selected);if(chosen)this.lastSelected={at:sample.at,pair:chosen};
      if(pairs.length)this.lastPairSnapshot={at:sample.at,pairs:sample.pairs};
      const transportState=JSON.stringify(transports);
      if(transportState!==this.transportState){this.transportState=transportState;this.event('transport_state',{transports});}
      this.latest=sample;return sample;
    }
    export(pc,channel,extra) {
      return {schema:2,build:'0.27.2',startedAt:this.startedAt,at:new Date().toISOString(),trialId:this.trialId,mode:this.mode,stage:this.stage,ended:this.ended,connectionState:pc?.connectionState||this.latest?.connectionState||'not_created',iceConnectionState:pc?.iceConnectionState||this.latest?.iceConnectionState||'new',iceGatheringState:pc?.iceGatheringState||this.latest?.iceGatheringState||'new',signalingState:pc?.signalingState||this.latest?.signalingState||'stable',channelState:channel?.readyState||this.latest?.channelState||'absent',localDescriptionApplied:!!pc?.localDescription||!!this.latest?.localDescriptionApplied,remoteDescriptionApplied:!!pc?.remoteDescription||!!this.latest?.remoteDescriptionApplied,servers:this.servers,localCandidateEvents:this.localEvents,remoteDeclaredCandidates:this.remoteDeclared,stats:this.latest,lastSelected:this.lastSelected,lastPairSnapshot:this.lastPairSnapshot,lastError:this.lastError,events:this.events,droppedEvents:this.droppedEvents,scope:'test_data_only_no_agent_commands',...extra};
    }
  }
  window.ProbeDiagnostics=ProbeDiagnostics;
})();
