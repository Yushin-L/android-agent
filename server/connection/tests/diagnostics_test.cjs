const fs=require('fs'),vm=require('vm'),assert=require('assert');
const sandbox={window:{},performance,Date,Map};vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('/work/app/assets/connection-probe/diagnostics.js','utf8'),sandbox);
const D=sandbox.window.ProbeDiagnostics,d=new D('direct');
const secret='SECRET_MUST_NOT_LEAK';
const config={iceServers:[{urls:'turn:'+secret+'.example:3478',username:secret,credential:secret}]};
d.configure(config);d.serverError({url:config.iceServers[0].urls,errorCode:701,errorText:secret,address:'203.0.113.11',port:7777},config);
d.failure('apply',Object.assign(new Error(secret),{name:'OperationError'}));
d.candidate({type:'srflx',protocol:'udp',address:'203.0.113.11',candidate:secret});
d.remote('a=candidate:'+secret+' 1 udp 1 203.0.113.11 7777 typ srflx\r\na=ice-pwd:'+secret);
const pc={connectionState:'connecting',iceConnectionState:'checking',iceGatheringState:'complete',signalingState:'stable',localDescription:{sdp:secret},remoteDescription:{sdp:secret},sctp:{state:'connecting'}};
const stats=new Map([
 ['local-'+secret,{id:'local-'+secret,type:'local-candidate',candidateType:'srflx',protocol:'udp',address:'203.0.113.11',port:7777,url:config.iceServers[0].urls}],
 ['remote-'+secret,{id:'remote-'+secret,type:'remote-candidate',candidateType:'host',protocol:'udp',address:'2001:db8::111'}],
 ['pair-'+secret,{id:'pair-'+secret,type:'candidate-pair',localCandidateId:'local-'+secret,remoteCandidateId:'remote-'+secret,state:'in-progress',nominated:false,requestsSent:7,responsesReceived:0}],
]);
d.sample(pc,stats,null);
let report=d.export(pc,null,{verified:false});assert.equal(report.stats.pairs[0].responsesReceived,0);assert.equal(report.stats.pairs[0].bytesReceived,null);assert.equal(report.stats.pairs[0].selected,false);assert.equal(report.remoteDeclaredCandidates.srflx,1);assert.equal(report.stats.remoteDescriptionApplied,true);
pc.connectionState='failed';pc.iceConnectionState='failed';d.sample(pc,new Map(),null);
report=d.export(pc,null,{verified:false});assert.equal(report.stats.pairs.length,0);assert.equal(report.lastPairSnapshot.pairs[0].requestsSent,7);assert.equal(report.connectionState,'failed');
let serialized=JSON.stringify(report);for(const forbidden of [secret,'203.0.113.11','2001:db8::111','7777','ice-pwd','errorText'])assert(!serialized.includes(forbidden));
for(let i=0;i<250;i++)d.event('tick',{value:i});assert.equal(d.events.length,160);assert(d.droppedEvents>0);assert.equal(d.events[0].type,'ice_server_error');
console.log('PASS diagnostics: no selected path, last failed pair preserved, absent counters stay null, errors/candidates/stats/URL/secret redaction, bounded timeline. Synthetic stats fixture.');
