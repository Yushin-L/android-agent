'use strict';
const assert=require('node:assert/strict');
const {mkdtempSync}=require('node:fs');
const {randomUUID}=require('node:crypto');
const {Room}=require('../room.cjs');

module.exports=async function tabCapacity(context){
 const chat=randomUUID(),viewer=randomUUID();
 const room=new Room(context,mkdtempSync('/tmp/tab-limit-'),null,async()=>new Response('test',{headers:{'content-type':'text/html'}}));
 const scope={chat,viewer};
 async function run(op,fields={}){
  const result=await room.run({...scope,op,...fields});
  Object.assign(scope,{lease:result.lease,tab:result.tab});
  return result;
 }
 const first=await run('open');
 const group=room.chats[chat];
 group.tabs[0].visited=true; // A tab with prior navigation must retain its history.
 // Restored background tabs do not need twenty live renderer processes.
 while(group.tabs.length<20)room.add(group);
 group.selected=first.tab;
 const doc={id:randomUUID(),name:'샘플.html',path:'qa/샘플.html'};
 for(const [op,fields] of [['new',{}],['openFile',{document:doc}]]){
  await assert.rejects(run(op,fields),e=>e.status===429);
  assert.equal(room.current.lease,first.lease);assert.equal(group.selected,first.tab);
 }
 assert.ok((await run('frame')).image);
 await run('closeTab',{target:group.tabs.at(-1).id});
 const opened=await run('openFile',{document:doc});
 assert.equal((await run('openFile',{document:doc})).tab,opened.tab);
 await run('select',{target:first.tab});
 const replacement=await run('openFile',{document:{...doc,id:randomUUID(),name:'다음.html'}});
 assert.equal(replacement.retiredFile,true);
 assert.equal(group.tabs.length,20);
 assert.ok(group.tabs.some(t=>t.id===first.tab));assert.ok(!group.tabs.some(t=>t.id===opened.tab));
 await room.run({op:'prune',removed:[chat]});
};
