'use strict';
const fs = require('node:fs');
const path = require('node:path');
const {randomUUID} = require('node:crypto');
const {pipeline} = require('node:stream/promises');
const {Readable} = require('node:stream');

function requireState(ok,message,status=409) {
  if (!ok) throw Object.assign(new Error(message),{status});
}

// Keep Playwright handles private. Only the controller's HTTP writer consumes the stream.
class Transfers {
  constructor(changed) {
    this.changed=changed;
    this.downloads=new Map();
    this.uploads=new Map();
    this.staged=new Map();
  }
  list(tab) {
    return (this.downloads.get(tab)||[]).map(({id,name,state,size})=>({id,name,state,size}));
  }
  async track(tab,download) {
    const list=this.downloads.get(tab)||[];
    this.downloads.set(tab,list);
    if (list.length>=32) {
      const index=list.findIndex(item=>item.state!=='pending');
      if (index<0) { await download.cancel().catch(()=>{});return; }
      list.splice(index,1)[0].download.delete().catch(()=>{});
    }
    const item={id:randomUUID(),download,name:path.basename(download.suggestedFilename()),state:'pending'};
    list.push(item);
    this.changed();
    try {
      if (await download.failure()) throw Error();
      item.file=await download.path();
      item.size=(await fs.promises.stat(item.file)).size;
      item.state='ready';
    } catch {
      item.state='failed';
    }
    this.changed();
  }
  async open(tab,id) {
    const list=this.downloads.get(tab)||[];
    requireState(id!==undefined || list.length<=1,'목록에서 저장할 다운로드를 선택하세요.');
    const item=id===undefined ? list[0] : list.find(d=>d.id===id);
    requireState(item,'이 탭에서 다운로드를 찾을 수 없습니다.',404);
    requireState(item.state==='ready',item.state==='pending'?'아직 다운로드 중입니다.':'다운로드에 실패했습니다.');
    const file=await fs.promises.open(item.file,'r');
    return {stream:file.createReadStream(),filename:item.name,downloadId:item.id,size:item.size};
  }
  clearPage(tab) {
    const proposal=this.uploads.get(tab);
    this.uploads.delete(tab);
    if (proposal) proposal.field.dispose().catch(()=>{});
    for (const folder of this.staged.get(tab)||[]) fs.promises.rm(folder,{recursive:true,force:true}).catch(()=>{});
    this.staged.delete(tab);
  }
  async drop(tab) {
    this.clearPage(tab);
    const list=this.downloads.get(tab)||[];
    this.downloads.delete(tab);
    await Promise.all(list.map(async item=>{
      if (item.state==='pending') await item.download.cancel().catch(()=>{});
      await item.download.delete().catch(()=>{});
    }));
  }
  async propose(tab,page,request) {
    const origin=new URL(page.url()).origin;
    const doc=request.document;
    requireState(origin.startsWith('https://') && !origin.endsWith('.workspace.invalid') &&
      origin!=='https://accounts.google.com' && doc?.id && doc.name===path.basename(doc.name) &&
      !doc.name.startsWith('.') && (!request.turn || request.expectedOrigin===origin),
      '현재 HTTPS 사이트와 파일을 확인하세요.',403);
    const old=this.uploads.get(tab);
    requireState(!old || !request.turn || old.expires<Date.now(),'이미 확인을 기다리는 첨부 요청이 있습니다.');
    const fields=await page.$$('input[type=file]:not(:disabled):not([webkitdirectory])');
    const index=request.field ?? 1;
    const field=fields[index-1];
    for (const other of fields) if (other!==field) await other.dispose();
    requireState(field && Number.isInteger(index),'파일 입력란을 찾을 수 없습니다.');
    if (new URL(page.url()).origin!==origin) { await field.dispose();throw Error('navigation'); }
    if (old) await old.field.dispose().catch(()=>{});
    const review={requestId:randomUUID(),origin,field:index,fields:fields.length,...doc};
    const item={review,field,expires:Date.now()+300000};
    this.uploads.set(tab,item);
    setTimeout(()=>{
      if (this.uploads.get(tab)!==item) return;
      this.uploads.delete(tab);
      field.dispose().catch(()=>{});
      this.changed();
    },300000).unref();
    return review;
  }
  async decide(tab,page,r,read) {
    const item=this.uploads.get(tab);
    requireState(r.viewer && !r.turn && item && item.review.requestId===r.requestId,'첨부 요청이 변경되었습니다.',403);
    const {review,field}=item;
    this.uploads.delete(tab);
    this.changed();
    let folder;
    try {
      if (r.op==='declineUpload') return;
      const valid=async()=>requireState(Date.now()<item.expires && new URL(page.url()).origin===review.origin &&
        await field.evaluate((el,origin)=>el.isConnected && el.type==='file' && !el.disabled && !el.webkitdirectory &&
          (!el.form || new URL(el.form.action,document.baseURI).origin===origin),review.origin),
        '사이트나 입력란이 바뀌었습니다. 다시 확인하세요.');
      await valid();
      const free=await fs.promises.statfs('/tmp');
      requireState(review.size+8*1024*1024<=free.bavail*free.bsize,'임시 저장 공간이 부족합니다.',507);
      folder=await fs.promises.mkdtemp('/tmp/attachment-');
      const file=path.join(folder,review.name);
      const response=await read(r.chat,review.id,{attachment:'1'});
      requireState(response.ok && Number(response.headers.get('content-length'))===review.size,'파일 버전을 읽을 수 없습니다.');
      await pipeline(Readable.fromWeb(response.body),fs.createWriteStream(file,{flags:'wx',mode:0o600}));
      requireState((await fs.promises.stat(file)).size===review.size,'파일 전송이 중단되었습니다.');
      await valid();
      await field.setInputFiles(file,{timeout:5000});
      // Chrome can defer reading the file until the user submits the form.
      if (!page.isClosed() && new URL(page.url()).origin===review.origin) {
        const folders=this.staged.get(tab)||[];
        folders.push(folder);this.staged.set(tab,folders);folder=null;
      }
      return review.name;
    } finally {
      await field.dispose().catch(()=>{});
      if (folder) await fs.promises.rm(folder,{recursive:true,force:true}).catch(()=>{});
    }
  }
}

// A bounded JSON line followed by raw bytes. Never expose a local file path.
async function sendResult(res,result) {
  if (!result.stream) {
    res.writeHead(200,{'Content-Type':'application/json','Cache-Control':'no-store'});
    res.end(JSON.stringify(result));return;
  }
  const {stream,...metadata}=result;
  if (res.destroyed) {stream.destroy();return;}
  const head=Buffer.from(JSON.stringify(metadata)+'\n');
  res.writeHead(200,{'Content-Type':'application/octet-stream','Content-Length':head.length+result.size,'Cache-Control':'no-store'});
  res.write(head);
  await pipeline(stream,res).catch(()=>res.destroy());
}
module.exports={Transfers,sendResult};
