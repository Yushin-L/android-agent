'use strict';
const {randomUUID} = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');

function check(ok, message, status = 409) {
  if (!ok) throw Object.assign(new Error(message), {status});
}
function webUrl(value) {
  let url;
  try { url = new URL(value); } catch {}
  check(url?.protocol === 'https:' && !url.username && !url.password && (!url.port || url.port === '443'), 'HTTPS 주소를 입력하세요.', 400);
  return url.href;
}
const width = 1280, height = 720;

class Room {
  constructor(context, dir) {
    this.context = context;
    this.file = path.join(dir, 'browser-tabs.json');
    this.chats = fs.existsSync(this.file) ? JSON.parse(fs.readFileSync(this.file)) : {};
    this.pages = new Map();
    this.downloads = new Map();
    this.current = null;
    this.deniedTurns = new Set();
    this.queue = Promise.resolve();
  }
  run(request) {
    return this.enqueue(() => this.handle(request));
  }
  enqueue(operation) {
    const job = this.queue.then(operation);
    this.queue = job.catch(() => {});
    return job;
  }
  persist() {
    fs.writeFileSync(this.file + '.tmp', JSON.stringify(this.chats), {mode: 0o600});
    fs.renameSync(this.file + '.tmp', this.file);
  }
  add(group) {
    check(group.tabs.length < 20, '이 대화의 탭 20개가 모두 열려 있습니다.');
    const tab = {id: randomUUID(), url:'about:blank'};
    group.tabs.push(tab);
    group.selected = tab.id;
    this.persist();
    return tab;
  }
  async page(tab) {
    let page = this.pages.get(tab.id);
    if (page && !page.isClosed()) return page;
    page = await this.context.newPage();
    this.track(tab,page);
    if (tab.url !== 'about:blank') await page.goto(tab.url, {waitUntil:'commit', timeout:5000}).catch(()=>{});
    return page;
  }
  track(tab,page) {
    this.pages.set(tab.id,page);
    // Keep window.opener and postMessage intact for site sign-in dialogs.
    page.on('popup', popup => this.enqueue(() => {
      const group = Object.values(this.chats).find(g => g.tabs.includes(tab));
      if (!group || group.tabs.length>=20) return popup.close();
      if (popup.isClosed()) return;
      const selected = group.selected;
      const child = this.add(group);
      child.opener=tab.id;
      if (popup.url().startsWith('https:')) child.url=popup.url();
      if (selected!==tab.id) group.selected=selected;
      this.track(child,popup);
      this.persist();
    }).catch(()=>{}));
    page.on('close', () => this.enqueue(() => {
      if (this.pages.get(tab.id)!==page || !tab.opener || !this.context.browser()?.isConnected()) return;
      this.pages.delete(tab.id);
      const group=Object.values(this.chats).find(g=>g.tabs.includes(tab));
      if (!group) return;
      group.tabs=group.tabs.filter(t=>t!==tab);
      if (!group.tabs.length) this.add(group);
      else if (group.selected===tab.id) group.selected=(group.tabs.find(t=>t.id===tab.opener)||group.tabs.at(-1)).id;
      this.persist();
    }).catch(()=>{}));
    page.on('download', async download => {
      try {
        if (await download.failure() || !this.pages.has(tab.id)) return;
      } catch { return; }
      const previous = this.downloads.get(tab.id);
      if (previous) previous.delete().catch(()=>{});
      this.downloads.set(tab.id, download);
    });
    page.on('framenavigated', frame => {
      if (frame !== page.mainFrame() || !frame.url().startsWith('https:')) return;
      tab.url = frame.url();
      this.persist();
    });
  }
  async drop(tab) {
    const download = this.downloads.get(tab.id);
    this.downloads.delete(tab.id);
    this.pages.get(tab.id)?.close().catch(()=>{});
    this.pages.delete(tab.id);
    if (download) await download.delete().catch(()=>{});
  }
  revoke() {
    if (this.current?.turn) this.deniedTurns.add(this.current.turn);
    this.current = null;
  }
  async handle(r) {
    if (r.op === 'finish') {
      if (this.current?.turn === r.turn) {
        if (this.current.viewer) { this.current.turn = null; this.current.mode = 'view'; }
        else this.revoke();
      }
      this.deniedTurns.delete(r.turn);
      return {};
    }
    if (r.op === 'prune') {
      for (const id of Object.keys(this.chats)) {
        if (!r.removed.includes(id)) continue;
        if (this.current?.chat === id) this.current = null;
        for (const tab of this.chats[id].tabs) await this.drop(tab);
        delete this.chats[id];
        this.persist();
      }
      return {};
    }
    let group = this.chats[r.chat];
    if (this.current?.viewer && this.current.until < Date.now()) this.revoke();
    // A new web turn can open an idle browser. A disconnected or superseded
    // turn cannot use claim as a way to get its old authority back.
    if (r.op === 'claim' && !this.current && !this.deniedTurns.has(r.turn)) {
      if (!group) { group = this.chats[r.chat] = {tabs:[]}; this.add(group); }
      this.current = {chat:r.chat,viewer:null,lease:randomUUID(),mode:'agent',turn:r.turn};
    }
    if (r.op === 'open' && !r.turn) {
      if (!group) { group = this.chats[r.chat] = {tabs:[]}; this.add(group); }
      if (this.current?.chat === r.chat && this.current.mode === 'agent') {
        this.current.viewer = r.viewer;
      } else {
        this.revoke();
        this.current = {chat:r.chat, viewer:r.viewer, lease:randomUUID(), mode:'view', turn:null};
      }
      this.current.until = Date.now()+30000;
    }
    const current = this.current;
    check(group && current?.chat === r.chat, '대화의 브라우저를 다시 열어 주세요.');
    if (r.turn) {
      check(current.mode === 'agent' && (!current.turn || current.turn === r.turn), '사용자가 이 대화의 조작권을 Codex에 넘겨야 합니다.', 403);
      if (r.op === 'claim') {
        current.turn = r.turn;
        return {lease:current.lease,tab:group.selected};
      }
      check(current.turn === r.turn, '이 턴의 조작권이 만료됐습니다.', 403);
    } else check(current.viewer === r.viewer, '다른 창에서 브라우저를 열었습니다.', 403);
    check(r.op === 'open' || (!r.turn && ['frame','release'].includes(r.op)) || r.lease === current.lease, '조작권이 바뀌었습니다. 화면을 다시 확인하세요.');
    if (!r.turn) current.until = Date.now()+30000;
    if (r.op === 'release' && !r.turn) { this.revoke(); return {}; }
    if (r.op === 'mode' && !r.turn) {
      check(['view','human','agent'].includes(r.mode), '잘못된 조작 모드입니다.', 400);
      if (current.turn) this.deniedTurns.add(current.turn);
      current.mode = r.mode; current.turn = null; current.lease = randomUUID();
    }
    if (!['open','mode','frame'].includes(r.op)) {
      check(r.tab === group.selected, '활성 탭이 변경되었습니다.');
      check(r.turn ? current.mode === 'agent' : current.mode === 'human', '먼저 조작권을 가져오세요.', 403);
    }
    if (['new','select','closeTab'].includes(r.op)) { current.lease = randomUUID(); current.region=null; current.pointer=null; }
    if (r.op === 'new') this.add(group);
    if (r.op === 'select' || r.op === 'closeTab') {
      const index = group.tabs.findIndex(t => t.id === r.target);
      check(index >= 0, '탭을 찾을 수 없습니다.', 404);
      if (r.op === 'select') group.selected = r.target;
      else {
        const [tab] = group.tabs.splice(index,1);
        await this.drop(tab);
        if (!group.tabs.length) this.add(group);
        else if (group.selected === tab.id) group.selected = group.tabs[Math.min(index, group.tabs.length-1)].id;
      }
      this.persist();
    }
    const tab = group.tabs.find(t => t.id === group.selected);
    const page = await this.page(tab);
    const point = (x,y) => check(Number.isInteger(x) && x>=0 && x<width && Number.isInteger(y) && y>=0 && y<height,'화면 좌표가 범위를 벗어났습니다.',400);
    let extra = {};
    switch (r.op) {
      case 'open': case 'mode': case 'new': case 'select': case 'closeTab': break;
      case 'navigate': current.region=null; await page.goto(webUrl(r.url),{waitUntil:'commit',timeout:6000}); break;
      case 'click': case 'move': case 'drag':
        point(r.x,r.y);
        if (r.op === 'drag') point(r.toX,r.toY);
        await page.mouse.move(r.x,r.y);
        current.pointer = {x:r.x,y:r.y};
        if (r.op === 'click') await page.mouse.click(r.x,r.y);
        if (r.op === 'drag') {
          await page.mouse.down();
          try { await page.mouse.move(r.toX,r.toY,{steps:12}); } finally { await page.mouse.up(); }
          current.pointer = {x:r.toX,y:r.toY};
        }
        break;
      case 'scroll':
        point(r.x,r.y);
        check(Number.isFinite(r.dy) && Math.abs(r.dy)<=3000,'스크롤 범위 오류',400);
        await page.mouse.move(r.x,r.y); await page.mouse.wheel(0,r.dy); break;
      case 'text':
        check(typeof r.text==='string' && r.text.length<=8000,'입력 길이 오류',400);
        await page.keyboard.insertText(r.text); break;
      case 'key':
        check(/^(?:(?:Control|Shift|Alt)\+){0,2}(?:[a-zA-Z0-9]|Enter|Backspace|Tab|Escape|Delete|Home|End|Arrow(?:Up|Down|Left|Right)|Page(?:Up|Down)|Space)$/.test(r.key),'지원하지 않는 키입니다.',400);
        await page.keyboard.press(r.key); break;
      case 'region': {
        const b=r.clip;
        check(b && Number.isInteger(b.width)&&b.width>0&&Number.isInteger(b.height)&&b.height>0,'영역 크기 오류',400);
        point(b.x,b.y); point(b.x+b.width-1,b.y+b.height-1);
        current.region=b;break;
      }
      case 'frame': {
        let clip;
        if (r.clip) {
          const {x,y,width:w,height:h} = r.clip;
          point(x,y); point(x+w-1,y+h-1);
          check(Number.isInteger(w)&&w>0&&Number.isInteger(h)&&h>0,'영역 크기 오류',400);
          clip = {x,y,width:w,height:h};
        }
        extra.image = (await page.screenshot({type:'jpeg',quality:65,clip,timeout:4000})).toString('base64');
        if (r.turn) extra.elements = (await page.locator('body').ariaSnapshot({timeout:1000}).catch(()=> '')).slice(0,4500);
        break;
      }
      case 'download': {
        const download = this.downloads.get(tab.id);
        check(download,'이 탭에서 완료된 다운로드가 없습니다.',404);
        const file = await download.path();
        check(file && fs.statSync(file).size<=8*1024*1024,'8 MB 이하의 다운로드를 저장할 수 있습니다.',413);
        extra = {filename:path.basename(download.suggestedFilename()),bytes:fs.readFileSync(file).toString('base64')};
        break;
      }
      default: check(false,'지원하지 않는 작업입니다.',400);
    }
    return {...extra,lease:current.lease,mode:current.mode,tab:tab.id,url:tab.url,width,height,region:current.region,pointer:current.pointer,
      tabs:group.tabs.map(t=>({id:t.id,url:t.url})),download:this.downloads.get(tab.id)?.suggestedFilename()};
  }
}
module.exports = {Room, check};
