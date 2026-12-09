'use strict';
const {randomUUID} = require('node:crypto');

const roles = new Set(('button link textbox searchbox combobox checkbox radio switch tab menuitem option ' +
  'heading listitem list navigation main region dialog alert status table row cell gridcell treeitem ' +
  'slider spinbutton img article form listbox menu tablist grid tree paragraph group columnheader rowheader ' +
  'menuitemcheckbox menuitemradio tooltip toolbar progressbar separator banner complementary contentinfo').split(' '));
const controls = 'button link textbox searchbox combobox checkbox radio switch tab menuitem option'.split(' ');

function requireValue(ok, message, status=400) {
  if (!ok) throw Object.assign(new Error(message), {status});
}

async function readPage(page, maxChars=12000) {
  requireValue(Number.isInteger(maxChars) && maxChars>=100 && maxChars<=24000,'읽기 길이 오류');
  // Chromium exposes text, names and states separately from editable field values.
  const cdp=await page.context().newCDPSession(page);
  let nodes;
  try {
    ({nodes}=await cdp.send('Accessibility.getFullAXTree'));
  } finally { await cdp.detach().catch(()=>{}); }
  const byId=new Map(nodes.map(node=>[node.nodeId,node]));
  const pending=nodes.length?[[nodes[0],0,'']]:[];
  let text='';
  while (pending.length && text.length<=maxChars) {
    const [node,depth,parentName]=pending.pop();
    const role=node.role?.value || '';
    if (role==='InlineTextBox') continue;
    const name=node.name?.value || '';
    const show=!node.ignored && (role!=='generic' || name) && !(role==='StaticText' && name===parentName);
    if (show) {
      const states=(node.properties || []).filter(p=>['checked','selected','expanded','disabled','level'].includes(p.name));
      const stateText=states.map(p=>' ['+p.name+'='+p.value.value+']').join('');
      text+=(text?'\n':'')+'  '.repeat(Math.min(depth,12))+role+(name?' '+JSON.stringify(name.slice(0,maxChars+1)):'')+stateText;
    }
    for (let i=(node.childIds?.length || 0)-1;i>=0;i--) {
      const child=byId.get(node.childIds[i]);
      if (child) pending.push([child,depth+(show?1:0),show?name:parentName]);
    }
  }
  return {text:text.slice(0,maxChars),truncated:text.length>maxChars};
}

function candidates(page, query, role) {
  if (role) return page.getByRole(role,query?{name:query}:{});
  let locator=page.getByText(query);
  for (const control of controls) locator=locator.or(page.getByRole(control,{name:query}));
  return locator.and(page.locator(':visible'));
}

// Keep a bounded set of actual DOM nodes. A re-render must never retarget an old ref.
class ElementRefs {
  constructor(){ this.entries=new Map(); }
  clear(){
    for (const entry of this.entries.values()) entry.node.dispose().catch(()=>{});
    this.entries.clear();
  }
  async find(page, scope, query='', role, limit=10){
    requireValue(typeof query==='string' && query.length<=256 && (role===undefined || roles.has(role)) &&
      (query.trim() || role) && Number.isInteger(limit) && limit>=1 && limit<=20,'검색 조건 오류');
    const locator=candidates(page,query.trim(),role);
    const count=await locator.count();
    const matches=[];
    for(let i=0;i<Math.min(limit,count);i++){
      const node=await locator.nth(i).elementHandle({timeout:250}).catch(()=>null);
      if(!node)continue;
      let keep=false;
      try{
        const description=await node.evaluate(el=>{
          const labelled=(el.getAttribute('aria-labelledby')||'').split(/\s+/)
            .map(id=>el.getRootNode().getElementById?.(id)?.textContent||'').join(' ').trim();
          return {tag:el.localName, name:(labelled || el.getAttribute('aria-label') ||
            Array.from(el.labels||[],l=>l.textContent).join(' ') || el.innerText ||
            el.getAttribute('alt') || el.getAttribute('placeholder') || el.title || '').trim().slice(0,200)};
        });
        const ref=randomUUID();
        if(this.entries.size>=128){
          const oldest=this.entries.keys().next().value;
          await this.entries.get(oldest).node.dispose();
          this.entries.delete(oldest);
        }
        this.entries.set(ref,{node,scope,page,locator});
        keep=true;
        matches.push({ref,...description});
      }finally{if(!keep)await node.dispose().catch(()=>{});}
    }
    return {matches,truncated:count>matches.length};
  }
  async click(page,scope,ref){
    const entry=this.entries.get(ref);
    requireValue(entry && entry.page===page && entry.scope===scope,'요소 참조가 만료됐습니다. 다시 찾아 주세요.',409);
    // Check that the original node still matches the search, then click that exact handle.
    const matches=await entry.locator.evaluateAll((nodes,el)=>nodes.includes(el),entry.node).catch(()=>false);
    requireValue(matches,'요소가 바뀌었습니다. 다시 찾아 주세요.',409);
    await entry.node.click({timeout:1000}).catch(()=>requireValue(false,'요소를 클릭할 수 없습니다. 다시 확인해 주세요.',409));
  }
}

module.exports={ElementRefs,readPage};
