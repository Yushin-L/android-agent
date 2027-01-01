'use strict';
const {randomUUID} = require('node:crypto');
const {installDocument, documentURL} = require('./document-tab.cjs');
const {ElementRefs,readPage} = require('./page-tools.cjs');
const fs = require('node:fs');
const path = require('node:path');

const {Transfers}=require('./transfers.cjs');
const MINUTE = 60_000;
function memoryPressure(dir='/sys/fs/cgroup') {
  try {
    const limit=Number(fs.readFileSync(path.join(dir,'memory.max'),'utf8'));
    return limit>0 && Number(fs.readFileSync(path.join(dir,'memory.current'),'utf8'))>=limit*0.75;
  } catch { return false; } // No cgroup v2 limit on some development hosts.
}

function check(ok, message, status = 409) {
  if (!ok) throw Object.assign(new Error(message), {status});
}
function webUrl(value) {
  let url;
  try { url = new URL(value); } catch {}
  check(url?.protocol === 'https:' && !url.username && !url.password && (!url.port || url.port === '443'), 'HTTPS 주소를 입력하세요.', 400);
  return url.href;
}

function displayURL(value) {
  if (value.startsWith('https://accounts.google.com/')) return 'https://accounts.google.com/';
  const url=new URL(value);
  // Authorization codes belong to the live redirect, not to a restored tab or tool result.
  const fields=[...url.searchParams.keys(), ...new URLSearchParams(url.hash.slice(1)).keys()];
  if (fields.some(k=>['code','access_token','id_token','refresh_token','SAMLResponse'].includes(k))){
    url.search='';url.hash='';
  }
  return url.href;
}

// Follow the focused iframe, including cross-origin frames, just as keyboard input does.
async function selectedText(page) {
  let frame = page.mainFrame();
  while (frame) {
    const focus = await frame.evaluateHandle(() => {
      let element = document.activeElement;
      while (element?.shadowRoot?.activeElement) element = element.shadowRoot.activeElement;
      return element;
    });
    try {
      const child = await focus.asElement()?.contentFrame();
      if (child) { frame = child; continue; }
      const result = await focus.evaluate(element => {
        if (element?.matches('input[type=password i]')) return {};
        let text;
        if (typeof element?.selectionStart === 'number') {
          text = element.value.slice(element.selectionStart, element.selectionEnd);
        } else {
          const root = element?.getRootNode();
          text = (root?.getSelection?.() || window.getSelection())?.toString() || '';
        }
        return text.length > 262144 ? {tooLong:true} : {text};
      });
      check(!result.tooLong,'한 번에 262,144자까지 복사할 수 있습니다.',413);
      return result.text || '';
    } finally { await focus.dispose(); }
  }
}

// Chrome creates middle-click tabs without an opener. Capture a link's default
// action in its source frame so the new tab belongs to the correct conversation.
async function captureMiddleLink(page) {
  let frame=page.mainFrame();
  while (frame) {
    const hovered=await frame.locator('iframe:hover,frame:hover').first().elementHandles();
    if (!hovered.length) break;
    let child;
    try {
      if (await hovered[0].evaluate(el=>el.hasAttribute('sandbox')&&!el.sandbox.contains('allow-popups'))) return null;
      child=await hovered[0].contentFrame();
    } finally {await hovered[0].dispose();}
    if (!child) break;
    frame=child;
    if (await frame.evaluate(()=>self.origin==='null')) return null;
  }
  const links=await frame.locator('a[href]:hover,area[href]:hover').last().elementHandles();
  if (!links.length) return null;
  try {
    return await links[0].evaluateHandle(link=>{
      let resolve;
      const result=new Promise(done=>{resolve=done;});
      const listen=event=>{
        if (!event.isTrusted || event.button!==1 || !event.composedPath().includes(link)) return;
        if (!event.defaultPrevented && !link.hasAttribute('download')) {
          const url=new URL(link.getAttribute('href'),link.baseURI);
          if ((url.protocol==='https:' && !url.username && !url.password && !url.port) || url.href==='about:blank') {
            event.preventDefault();
            resolve(url.href);
          }
        }
      };
      window.addEventListener('auxclick',listen);
      return {result,close(){window.removeEventListener('auxclick',listen);resolve(null);}};
    });
  } finally {await links[0].dispose();}
}

class Room {
  constructor(context, dir, nativeInput=null, readDocument=null) {
    this.readDocument=readDocument;
    this.nativeInput=nativeInput;
    this.context = context;
    this.file = path.join(dir, 'browser-tabs.json');
    this.chats = fs.existsSync(this.file) ? JSON.parse(fs.readFileSync(this.file)) : {};
    this.pages = new Map();
    this.activity = new WeakMap();
    this.lastVisible = new WeakMap();
    this.crashes = new WeakMap();
    this.files = new Transfers(()=>this.changed());
    // One human desktop and screencast. Each chat can independently own a
    // running turn, including when there is no viewer attached to that chat.
    this.current = null;
    this.agents = new Map();
    // Page lifetime follows the web turn, independently of who controls input.
    this.running = new Map(); // turn -> chat
    this.deniedTurns = new Set();
    this.queues = new Map();
    this.barrier = Promise.resolve();
    this.desktop = Promise.resolve();
    this.version = 0;
    this.waiters = new Set();
    this.cast = null;
  }
  setCursor(cursor) {
    this.cursor=cursor;
    if(this.current?.hoverLease && this.current.hoverLease===this.current.lease && !this.current.turn && !this.current.parked){
      this.changed();this.cursorAt=this.version;
    }
  }
  async run(request) {
    if (request.op==='protect') {
      check(request.turn && !request.viewer && request.chat,'웹 턴 권한 필요',403);
      this.running.set(request.turn,request.chat);
      return {};
    }
    if (request.op==='inputs') {
      check(request.viewer && !request.turn,'뷰어 권한 필요',403);
      const events=request.events;
      const allowed=['down','pointerMove','up','scroll','text','key'];
      check(Array.isArray(events) && events.length>0 && events.length<=32 && events.every(e=>
        e && allowed.includes(e.op) && Object.keys(e).every(k=>['op','x','y','dy','text','key','button','cancel'].includes(k))
      ),'입력 묶음 오류',400);
      let last;
      for (const event of events) {
        // Re-enter the queue so a popup, tab switch or takeover can invalidate the remaining inputs.
        last=await this.run({...event,viewer:request.viewer,connection:request.connection,chat:request.chat,tab:request.tab,lease:request.lease});
      }
      return last;
    }
    if (request.op==='prune' && !request.removed.some(chat=>this.chats[chat])
        && !Array.from(this.running.values()).some(chat=>request.removed.includes(chat))) return this.trackedTurns();
    const chat=request.op==='finish' ? this.running.get(request.turn) : request.chat;
    const dispatch=()=>request.viewer ? this.onDesktop(()=>this.handle(request)) : this.handle(request);
    if (request.op !== 'watch') {
      return this.enqueue(async () => {
        const mode=this.current?.mode;
        const result = await dispatch();
        const plainInput=['down','pointerMove','up','scroll','text','key'].includes(request.op);
        if ((!plainInput || mode!==this.current?.mode) && !['frame','tabs','read_page','find','prune','hover','downloads'].includes(request.op)) this.changed();
        return {...result,revision:this.version};
      },chat);
    }
    // No input lock is held while waiting for Chromium to paint.
    let view = await this.enqueue(dispatch,chat);
    if (view.after !== request.after || view.image) return view;
    await new Promise(resolve => {
      const done = () => { clearTimeout(timer); this.waiters.delete(done); resolve(); };
      const timer = setTimeout(done, 3500);
      this.waiters.add(done);
      if (this.version !== view.after) done();
    });
    return this.enqueue(dispatch,chat);
  }
  changed() {
    this.version++;
    for (const wake of this.waiters) wake();
  }
  stopCast() {
    const cast = this.cast;
    this.cast = null;
    if (cast) cast.cdp.detach().catch(()=>{});
  }
  async startCast(page) {
    if (this.cast?.page === page) return this.cast;
    this.stopCast();
    await page.bringToFront();
    const cdp = await this.context.newCDPSession(page);
    const cast = this.cast = {page,cdp,id:0,image:null,acks:[]};
    cdp.on('Page.screencastFrame', frame => {
      if (this.cast !== cast) return;
      if (!this.current?.viewer || this.current.until<Date.now()) {this.stopCast();return;}
      cast.acks.push(frame.sessionId);
      cast.image=frame.data;
      this.changed();
      cast.id=this.version;
    });
    try { await cdp.send('Page.startScreencast',{format:'jpeg',quality:72}); }
    catch (err) {this.stopCast();throw err;}
    return cast;
  }
  onDesktop(operation) {
    const job=this.desktop.then(operation);
    this.desktop=job.catch(()=>{});
    return job;
  }
  enqueue(operation,chat) {
    // Keep input and takeover ordered within a chat. A slow page load must
    // not hold other chats. Maintenance across all chats waits for each tail.
    const ready=chat ? this.queues.get(chat) || this.barrier :
      Promise.all([this.barrier,...this.queues.values()]);
    const job = ready.then(async () => {
      this.touch();
      try { return await operation(); }
      finally { this.touch(); }
    });
    const tail=job.catch(()=>{});
    if(chat){
      this.queues.set(chat,tail);
      tail.then(()=>{if(this.queues.get(chat)===tail)this.queues.delete(chat);});
    }else{
      this.barrier=tail;
      this.queues.clear();
    }
    return job;
  }
  foreground(now) {
    const c=this.current;
    if (c && !c.parked && c.until>=now) return this.chats[c.chat];
  }
  touch() {
    const now=Date.now();
    const touchGroup=group=>{
      if (!group) return;
      this.lastVisible.set(group,now);
      const activity=this.activity.get(this.pages.get(group.selected));
      if (activity) activity.used=now;
    };
    touchGroup(this.foreground(now));
    for(const chat of this.agents.keys())touchGroup(this.chats[chat]);
  }
  // Keep the logical tab, download and profile. Only the renderer is disposable.
  unload(tab) {
    const page=this.pages.get(tab.id);
    if (!page) return;
    this.files.clearPage(tab.id);
    this.pages.delete(tab.id);
    if (this.cast?.page===page) this.stopCast();
    page.close().catch(()=>{});
  }
  sweep(pressure=memoryPressure()) {
    // Active agent groups are excluded, so maintenance need not wait for a
    // network response from any of those pages. Serialize with desktop input.
    return this.enqueue(()=>this.onDesktop(async () => {
      const now=Date.now(), active=this.foreground(now);
      if (!active && this.pressed) await this.endPointer();
      const protectedChats=new Set(this.running.values());
      const candidates=[];
      for (const [chat,group] of Object.entries(this.chats)) {
        if (protectedChats.has(chat)) continue;
        const away=group!==active && now-this.lastVisible.get(group)>=5*MINUTE;
        for (const tab of group.tabs) {
          if (group===active && tab.id===group.selected) continue;
          const page=this.pages.get(tab.id), state=this.activity.get(page);
          if (!state || state.transfers.size || this.pressed?.page===page) continue;
          // A sign-in popup can still need its opener for postMessage.
          if (group===active && group.tabs.some(t=>t.opener===tab.id && this.pages.has(t.id))) continue;
          candidates.push({tab,used:state.used,idle:away || now-state.used>=15*MINUTE});
        }
      }
      candidates.sort((a,b)=>a.used-b.used);
      // Let Chrome release memory before selecting another tab under pressure.
      for (const [i,item] of candidates.entries()) {
        if (item.idle || (pressure && i===0)) this.unload(item.tab);
      }
    }),'sweep');
  }
  persist() {
    fs.writeFileSync(this.file + '.tmp', JSON.stringify(this.chats,(key,value)=>key==='url'?displayURL(value):value), {mode: 0o600});
    fs.renameSync(this.file + '.tmp', this.file);
  }
  add(group, document, backgroundURL) {
    check(group.tabs.length < 20, '탭이 20개라 더 열 수 없어요. 탭 하나를 닫아 주세요.', 429);
    const tab = {id: randomUUID(), url:backgroundURL || 'about:blank'};
    if (document) {tab.document=document;tab.title=document.name;tab.url=documentURL(tab);}
    group.tabs.push(tab);
    if (!backgroundURL) group.selected = tab.id;
    this.persist();
    return tab;
  }
  async restoreViewer(chat) {
    if (!this.current || this.current.chat===chat || !this.foreground(Date.now())) return;
    const visible=this.pages.get(this.chats[this.current.chat].selected);
    if (visible && !visible.isClosed()) await visible.bringToFront();
  }
  async page(tab,{op,chat,turn}) {
    let page = this.pages.get(tab.id);
    if (page && !page.isClosed()) return page;
    const crash=this.crashes.get(tab);
    if (crash?.repeated && Date.now()-crash.at<MINUTE) {
      check(['open','resume','select','reload','navigate'].includes(op),'탭이 반복해서 종료되었습니다. 이 창에서 다시 열어 주세요.');
    }
    if (turn) {
      // New Chrome tabs can take desktop focus. Restore the viewed tab before
      // accepting native mouse input, then load the background URL independently.
      page=await this.onDesktop(async()=>{
        const created=await this.context.newPage();
        await this.restoreViewer(chat);
        return created;
      });
    } else page = await this.context.newPage();
    if (tab.document) await installDocument(page, tab, this.readDocument);
    this.track(chat,tab,page);
    if (tab.url !== 'about:blank') await page.goto(displayURL(tab.url), {waitUntil:'commit', timeout:5000}).catch(()=>{});
    return page;
  }
  track(chat,tab,page) {
    this.pages.set(tab.id,page);
    const transfers=new Set();
    this.activity.set(page,{used:Date.now(),transfers});
    page.on('request',request=>{
      if (!['GET','HEAD','OPTIONS'].includes(request.method())) transfers.add(request);
    });
    for (const event of ['requestfinished','requestfailed']) page.on(event,request=>transfers.delete(request));
    page.on('crash',()=>{
      if (this.pages.get(tab.id)!==page) return;
      const at=Date.now(), previous=this.crashes.get(tab);
      this.crashes.set(tab,{at,repeated:!!previous && at-previous.at<MINUTE});
      // Close immediately to unblock pending CDP calls. The next watch or
      // selection restores this same tab without replaying the last input.
      this.unload(tab);
      const control=this.selectedControl(chat,tab);
      if (control) {
        control.refs.clear();
        Object.assign(control,{lease:randomUUID(),region:null,pointer:null,hoverLease:null});
      }
      if (this.pressed?.page===page) this.enqueue(()=>this.endPointer());
      this.changed();
    });
    // Keep window.opener and postMessage intact for site sign-in dialogs.
    page.on('popup', popup => this.enqueue(() => {
      const group=this.chats[chat];
      if (this.pages.get(tab.id)!==page || !group || group.tabs.length>=20) return popup.close();
      if (popup.isClosed()) return;
      const selected=group.selected;
      const child = this.add(group);
      child.opener=tab.id;
      if (popup.url().startsWith('https:')) child.url=popup.url();
      if (selected!==tab.id) group.selected=selected;
      this.track(chat,child,popup);
      this.persist();this.changed();
      return this.onDesktop(()=>this.restoreViewer(chat));
    },chat).catch(()=>{}));
    page.on('close', () => this.enqueue(() => {
      if (this.pages.get(tab.id)!==page || !tab.opener || !this.context.browser()?.isConnected()) return;
      this.pages.delete(tab.id);
      this.files.drop(tab.id).catch(()=>{});
      const group=this.chats[chat];
      if (!group) return;
      group.tabs=group.tabs.filter(t=>t!==tab);
      if (!group.tabs.length) this.add(group);
      else if (group.selected===tab.id) group.selected=(group.tabs.find(t=>t.id===tab.opener)||group.tabs.at(-1)).id;
      this.persist();this.changed();
    },chat).catch(()=>{}));
    page.on('download', async download => {
      if (this.pages.get(tab.id)!==page) return;
      transfers.add(download);
      try { await this.files.track(tab.id,download); }
      finally { transfers.delete(download); }
    });
    page.on('framenavigated', frame => {
      if (frame === page.mainFrame() && this.pages.get(tab.id)===page) {
        this.selectedControl(chat,tab)?.refs.clear();
        this.files.clearPage(tab.id);
      }
      if (frame !== page.mainFrame() || !(frame.url().startsWith('https:') || frame.url()==='about:blank')) return;
      if (this.cast?.page===page) this.cast.history=null;
      if(this.pages.get(tab.id)!==page)return;
      tab.url = frame.url();
      if(tab.url!=='about:blank')tab.visited=true;
      this.persist();
    });
  }
  async drop(tab) {
    this.unload(tab);
    await this.files.drop(tab.id);
  }
  async endPointer(group) {
    if (!this.pressed) return;
    const {page,button,link}=this.pressed;
    this.pressed=null;
    try {
      await (this.nativeInput ? this.nativeInput.up(button) : page.mouse.up({button})).catch(()=>{});
      if (link && group) {
        const url=await link.evaluate(capture=>Promise.race([
          capture.result,new Promise(done=>setTimeout(()=>done(null),150))
        ])).catch(()=>null);
        if (url) {this.add(group,null,url==='about:blank'?url:webUrl(url));this.changed();}
      }
    } finally {
      if (link) {
        await link.evaluate(capture=>capture.close()).catch(()=>{});
        await link.dispose();
      }
    }
  }
  selectedControl(chat,tab) {
    if(this.chats[chat]?.selected===tab.id)
      return this.current?.chat===chat ? this.current : this.agents.get(chat);
  }
  trackedTurns() {
    // The authenticated broker can reconcile a lost finish after a restart.
    return {trackedTurns:[...this.running.keys()]};
  }
  detachViewer() {
    if (this.current) {
      Object.assign(this.current,{viewer:null,connection:null,hoverLease:null});
    }
    this.current = null; this.stopCast();
  }
  endControl(control, takeover=false) {
    if (control.turn && takeover) this.deniedTurns.add(control.turn);
    this.agents.delete(control.chat);
    control.refs.clear();
    control.turn=null;
    control.mode=takeover?'human':'view';
  }
  control(chat) {
    return {chat,viewer:null,lease:randomUUID(),mode:'view',turn:null,refs:new ElementRefs()};
  }
  async handle(r) {
    if (['read_page','find'].includes(r.op) || r.ref!==undefined) check(r.turn && !r.viewer,'웹 턴 권한 필요',403);
    if (r.ref!==undefined) check(r.op==='click' && typeof r.ref==='string' && r.x===undefined && r.y===undefined,'요소 참조 입력 오류',400);
    if (r.op === 'copySelection') check(r.viewer && !r.turn,'웹 소유자 권한 필요',403);
    if (r.op === 'finish') {
      const chat=this.running.get(r.turn),control=this.agents.get(chat);
      if (control && control.turn===r.turn) this.endControl(control);
      this.running.delete(r.turn);
      this.deniedTurns.delete(r.turn);
      // Time spent waiting for a model or another tool is not page idle time.
      const group=this.chats[chat],now=Date.now();
      if(group){
        this.lastVisible.set(group,now);
        for(const tab of group.tabs){
          const state=this.activity.get(this.pages.get(tab.id));
          if(state)state.used=now;
        }
      }
      return {};
    }
    if (r.op === 'prune') {
      for(const [turn,chat] of this.running){
        if(r.removed.includes(chat)){this.running.delete(turn);this.deniedTurns.delete(turn);}
      }
      for (const id of Object.keys(this.chats)) {
        if (!r.removed.includes(id)) continue;
        if (this.current?.chat===id) { await this.endPointer();this.detachViewer(); }
        if (this.agents.has(id)) this.endControl(this.agents.get(id));
        for (const tab of this.chats[id].tabs) await this.drop(tab);
        delete this.chats[id];
        this.persist();
      }
      return this.trackedTurns();
    }
    if (!r.turn && ['release','park'].includes(r.op) &&
        (!this.current || this.current.chat!==r.chat || this.current.viewer!==r.viewer ||
         this.current.connection!==r.connection)) return {};
    if (this.pressed && !r.turn && (r.op==='open' ||
        (r.viewer===this.pressed.viewer && r.chat===this.current?.chat && r.connection===this.current.connection &&
         ['release','park','select','new','openFile','closeTab','navigate','back','forward','reload'].includes(r.op)))) {
      await this.endPointer();
    }
    let group = this.chats[r.chat];
    if (!r.turn && this.current?.until < Date.now()) {
      await this.endPointer();this.current.parked = true;
      this.stopCast();
    }
    if (r.op==='resume' && this.current && !(this.current.parked && this.current.until<Date.now()) &&
        (this.current.viewer!==r.viewer || this.current.chat!==r.chat)) {
      check(false,'다른 창에서 브라우저를 사용 중입니다.',409);
    }
    if (['open','resume'].includes(r.op) && !r.turn) {
      if (!group) { group = this.chats[r.chat] = {tabs:[]}; this.add(group); }
      if (this.current?.chat!==r.chat || this.current.viewer!==r.viewer) {
        this.detachViewer();
        this.current=this.agents.get(r.chat) || this.control(r.chat);
      }
      Object.assign(this.current,{viewer:r.viewer,connection:r.connection,parked:false,until:Date.now()+30000});
    }
    let current=this.current?.chat===r.chat ? this.current : null;
    if (r.turn) {
      check(!this.deniedTurns.has(r.turn),'사용자가 화면을 조작했습니다. 다음 요청을 기다리세요.',403);
      current=this.agents.get(r.chat) || current;
      if (r.op === 'claim') {
        check(!current?.turn || current.turn===r.turn,'이 대화에서 다른 작업이 브라우저를 사용 중입니다.',403);
        check(!this.pressed || current!==this.current,'사용자가 화면을 조작하고 있습니다.',409);
        if (!group) { group = this.chats[r.chat] = {tabs:[]}; this.add(group); }
        current ||= this.control(r.chat);
        current.hoverLease=null;current.mode='agent';current.turn=r.turn;
        this.running.set(r.turn,r.chat);
        this.agents.set(r.chat,current);
        return {lease:current.lease,tab:group.selected};
      }
      check(current?.turn===r.turn, '이 턴의 조작권이 만료됐습니다.', 403);
    } else {
      check(group && current,'대화의 브라우저를 다시 열어 주세요.');
      check(current.viewer===r.viewer && current.connection===r.connection, '다른 창에서 브라우저를 열었습니다.', 403);
    }
    if(r.op==='hover'){
      check(!r.turn && r.viewer,'뷰어 권한 필요',403);
      if(current.turn || current.parked || this.pressed || r.tab!==group.selected || r.lease!==current.lease)return {};
      const page=this.pages.get(group.selected);
      if(!page||page.isClosed())return {};
      if(r.x===undefined && r.y===undefined){
        if(current.hoverLease===current.lease)await page.mouse.move(-1,-1);
        current.hoverLease=null;return {};
      }
      const {width,height}=current.size||{width:1280,height:720};
      check(Number.isInteger(r.x)&&r.x>=0&&r.x<width&&Number.isInteger(r.y)&&r.y>=0&&r.y<height,'화면 좌표가 범위를 벗어났습니다.',400);
      if(this.nativeInput)await this.nativeInput.move(r.x,r.y);else await page.mouse.move(r.x,r.y);
      if(current.hoverLease!==current.lease){
        current.hoverLease=current.lease;this.changed();this.cursorAt=this.version;
      }
      return {};
    }
    // A resize can land between claim and observation. The authenticated
    // owner can refresh the same tab, never replay input at stale coordinates.
    const observe=r.turn && r.tab===group.selected && ['frame','read_page','find','tabs'].includes(r.op);
    check(observe || ['open','resume'].includes(r.op) || (!r.turn && ['frame','watch','park','release'].includes(r.op)) || r.lease === current.lease, '조작권이 바뀌었습니다. 화면을 다시 확인하세요.');
    if (r.op==='park' && !r.turn) { current.parked=true;this.stopCast();return {}; }
    if (!r.turn && !['open','resume','release'].includes(r.op)) check(!current.parked,'브라우저 연결을 다시 엽니다.',409);
    if (!r.turn) current.until = Date.now()+30000;
    if (r.op === 'release' && !r.turn) { this.detachViewer(); return {}; }
    if (!['open','resume','frame','tabs','watch','resize'].includes(r.op)) {
      check(r.tab === group.selected, '활성 탭이 변경되었습니다.');
      if (!r.turn && r.op!=='downloads') this.endControl(current,true);
    }
    if (!r.turn && ['open','resume','resize'].includes(r.op) && r.width!==undefined) {
      check(Number.isInteger(r.width)&&Number.isInteger(r.height)&&r.width>=160&&r.width<=2560&&r.height>=120&&r.height<=2160,'화면 크기 오류',400);
      current.size={width:r.width,height:r.height};
    }
    let retiredFile=false;
    if (r.op === 'openFile') {
      check((r.viewer || r.turn) && this.readDocument && r.document?.id && r.document.name,'문서 열기 권한 필요',403);
      const existing = group.tabs.find(t => t.document?.id===r.document.id && t.url.split('#')[0]===documentURL(t));
      const selected=group.tabs.find(t=>t.id===group.selected);
      if (existing) {
        existing.document.path=r.document.path;group.selected=existing.id;this.persist();
      } else if (selected?.url==='about:blank' && !selected.opener && !selected.document && !selected.visited) {
        await this.drop(selected);
        selected.document={...r.document,chat:r.chat};selected.title=r.document.name;
        selected.url=documentURL(selected);this.persist();
      } else {
        if (group.tabs.length>=20) {
          // Keep interactive web pages and the currently visible tab.
          const older=group.tabs.find(t=>t.id!==group.selected && t.document && t.url.split('#')[0]===documentURL(t));
          if (older) {retiredFile=true;group.tabs.splice(group.tabs.indexOf(older),1);await this.drop(older);}
        }
        this.add(group,{chat:r.chat,id:r.document.id,name:r.document.name,path:r.document.path,size:r.document.size});
      }
    }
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
    if (['new','openFile','select','closeTab'].includes(r.op)) { current.refs.clear(); current.lease = randomUUID(); current.region=null; current.pointer=null; }
    const tab = group.tabs.find(t => t.id === group.selected);
    const describe=t=>{
      if(r.turn && t.url.startsWith('https://accounts.google.com/'))return {id:t.id,url:'https://accounts.google.com/',title:'Google 계정'};
      const doc=t.document && t.url.split('#')[0]===documentURL(t) ? t.document : null;
      return {id:t.id,url:r.turn?displayURL(t.url):t.url,title:t.title,
        fileId:doc?.id,filePath:doc?.path,legacyFile:doc&&!doc.path?doc.id:undefined};
    };
    if(r.op==='tabs')return {lease:current.lease,tab:tab.id,tabs:group.tabs.map(describe)};
    const page = await this.page(tab,r);
    if(r.turn && !['select','new','closeTab'].includes(r.op) && page.url().startsWith('https://accounts.google.com/')) check(false,'Google 계정 로그인은 우측 패널에서 직접 완료해 주세요.',403);
    const {width,height}=current.size || {width:1280,height:720};
    const viewport=page.viewportSize();
    if (viewport?.width!==width || viewport.height!==height) {
      if(current===this.current){await this.endPointer();this.stopCast();}
      current.region=null;
      if (r.op==='resize' || (current.turn && ['open','resume'].includes(r.op))) {
        current.refs.clear();
        current.lease=randomUUID();
      }
      await page.setViewportSize({width,height});
    }
    const point = (x,y) => check(Number.isInteger(x) && x>=0 && x<width && Number.isInteger(y) && y>=0 && y<height,'화면 좌표가 범위를 벗어났습니다.',400);
    const refScope=r.turn+'|'+current.lease+'|'+tab.id;
    const native = !r.turn && this.nativeInput;
    if (native && ['open','resume','select','new','openFile','closeTab','down','key','text','scroll'].includes(r.op)) await native.focus(page);
    let extra = {};
    switch (r.op) {
      case 'open': case 'resume': case 'resize': case 'take': case 'new': case 'openFile': case 'select': case 'closeTab': break;
      case 'watch': {
        check(!r.turn,'뷰어 권한 필요',403);
        const cast=await this.startCast(page);
        // Chrome has a small in-flight frame window. Free it when the last image
        // was consumed, so a slow viewer doesn't continually encode discarded JPEGs.
        if(r.frameId===cast.id){
          for(const sessionId of cast.acks.splice(0))cast.cdp.send('Page.screencastFrameAck',{sessionId}).catch(()=>{});
        }
        if (!cast.history) {
          const h=await cast.cdp.send('Page.getNavigationHistory');
          cast.history={canBack:h.currentIndex>0,canForward:h.currentIndex<h.entries.length-1};
        }
        extra={...cast.history,after:this.version,frameId:cast.id};
        if(!current.turn && current.hoverLease===current.lease && this.cursorAt>r.after)extra.cursor=this.cursor||null;
        if (cast.id!==r.frameId && cast.image) extra.image=cast.image;
        break;
      }
      case 'back': await page.goBack({waitUntil:'commit',timeout:6000});break;
      case 'forward': await page.goForward({waitUntil:'commit',timeout:6000});break;
      case 'reload': await page.reload({waitUntil:'commit',timeout:6000});break;
      case 'navigate': current.region=null; await page.goto(webUrl(r.url),{waitUntil:'commit',timeout:6000}); break;
      case 'down': {
        const button=r.button??'left';check(['left','middle'].includes(button),'마우스 버튼 오류',400);
        point(r.x,r.y);await this.endPointer();
        if(native)await native.move(r.x,r.y);else await page.mouse.move(r.x,r.y);
        const link=button==='middle'?await captureMiddleLink(page).catch(()=>null):null;
        this.pressed={page,button,link,viewer:r.viewer};
        try {if(native)await native.down(button);else await page.mouse.down({button});}
        catch(error){await this.endPointer();throw error;}
        break;
      }
      case 'pointerMove': case 'up':
        point(r.x,r.y);
        if (this.pressed?.page===page && this.pressed.viewer===r.viewer) {
          if(native)await native.move(r.x,r.y);else await page.mouse.move(r.x,r.y);
          if (r.op==='up') await this.endPointer(r.cancel?null:group);
        }
        break;
      case 'read_page': extra=await readPage(page,r.max_chars); break;
      case 'find': extra=await current.refs.find(page,refScope,r.query,r.role,r.limit); break;
      case 'click': case 'move': case 'drag':
        if (r.ref!==undefined){await current.refs.click(page,refScope,r.ref);break;}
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
        if(native)await native.scroll(r.x,r.y,r.dy);
        else {await page.mouse.move(r.x,r.y);await page.mouse.wheel(0,r.dy);}
        break;
      case 'copySelection': extra.text=await selectedText(page);break;
      case 'authText': {
        // Check the live document and fill in one task. Keyboard input can otherwise
        // follow focus into another origin or a frame after the tab was inspected.
        check(r.turn && typeof r.expectedOrigin==='string' && /^https:\/\/[a-z0-9.-]+$/i.test(r.expectedOrigin)
          && typeof r.text==='string' && r.text.length<=8000,'인증 입력 요청 오류',400);
        const origin=r.expectedOrigin.toLowerCase();
        check(new URL(page.url()).origin===origin,'인증 대상 주소가 변경되었습니다.',409);
        const filled=await page.evaluate(({origin,text})=>{
          const field=document.activeElement;
          if(location.origin!==origin || !field?.matches('input[type=password],input[type=text],input:not([type]),textarea')
             || field.disabled || field.readOnly || !field.getClientRects().length
             || (field.form && new URL(field.form.action).origin!==origin))return false;
          const proto=field instanceof HTMLInputElement?HTMLInputElement.prototype:HTMLTextAreaElement.prototype;
          Object.getOwnPropertyDescriptor(proto,'value').set.call(field,text);
          field.dispatchEvent(new Event('input',{bubbles:true}));
          return true;
        },{origin,text:r.text}).catch(()=>false);
        check(filled,'현재 페이지에서 인증 입력란과 대상 주소를 확인하세요.',409);
        return {lease:current.lease,tab:tab.id};
      }
      case 'text':
        check(typeof r.text==='string' && r.text.length<=8000,'입력 길이 오류',400);
        if(native)await native.text(page,r.text);else await page.keyboard.insertText(r.text); break;
      case 'key':
        check(/^(?:(?:Control|Shift|Alt)\+){0,2}(?:[a-zA-Z0-9]|Enter|Backspace|Tab|Escape|Delete|Home|End|Arrow(?:Up|Down|Left|Right)|Page(?:Up|Down)|Space)$/.test(r.key),'지원하지 않는 키입니다.',400);
        if(native)await native.key(page,r.key);else await page.keyboard.press(r.key); break;
      case 'region': {
        const b=r.clip;
        if(b===null){current.region=null;break;}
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
        if (r.turn) extra.elements = await readPage(page,4500).then(result=>result.text).catch(()=> '');
        break;
      }
      case 'downloads': extra.downloads=this.files.list(tab.id);break;
      case 'download': Object.assign(extra,await this.files.open(tab.id,r.downloadId));break;
      case 'upload':
        extra.review=await this.files.propose(tab.id,page,r);
        extra.status='awaiting_owner_confirmation';break;
      case 'approveUpload': case 'declineUpload':
        extra.attached=await this.files.decide(tab.id,page,r,this.readDocument);break;
      default: check(false,'지원하지 않는 작업입니다.',400);
    }
    if (['read_page','find'].includes(r.op)) return {...extra,lease:current.lease,tab:tab.id};
    const titleDue=r.op==='watch' && Date.now()>=(this.cast?.nextTitle||0);
    if (titleDue || ['open','resume','navigate','select','back','forward','reload'].includes(r.op)) {
      if(this.cast?.page===page)this.cast.nextTitle=Date.now()+1000;
      tab.title=(await page.title().catch(()=>'' )).slice(0,160);
    }
    const downloads=this.files.downloads.get(tab.id);
    const pending=this.files.uploads.get(tab.id);
    return {...extra,retiredFile,revision:this.version,lease:current.lease,mode:current.mode,tab:tab.id,url:describe(tab).url,width,height,region:current.region,pointer:current.pointer,
      tabs:group.tabs.map(describe),download:downloads?.length===1 && downloads[0].state==='ready' ? downloads[0].name : undefined,
      downloadCount:downloads?.length,uploadReview:pending?.review};
  }
}
module.exports = {Room, check, memoryPressure};
