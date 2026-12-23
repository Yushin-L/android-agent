// Exercise native Ctrl+V and the item-only clipboard variant against an isolated server.
const assert=require('node:assert/strict');
const {spawn}=require('node:child_process');
const {randomUUID}=require('node:crypto');
const {once}=require('node:events');
const {createInterface}=require('node:readline');
const {chromium}=require('/opt/driver/node_modules/playwright');

(async()=>{
 const fixture=spawn('python3',['browser_fixture.py'],{cwd:__dirname,stdio:['ignore','pipe','inherit']});
 const lines=createInterface({input:fixture.stdout});
 let browser;
 try{
  const [line]=await once(lines,'line');
  const keys=JSON.parse(line),url=keys.origin+'/shared/',chat=randomUUID(),space=randomUUID();
  browser=await chromium.launch({args:['--no-sandbox']});
  const context=await browser.newContext({viewport:{width:970,height:700},permissions:['clipboard-read','clipboard-write']});
  await context.addCookies([{url,name:'web_session',value:keys.web,httpOnly:true}]);
  const response=await context.request.post(url+'api',{headers:{Origin:keys.origin},
   data:{action:'create_workspace',id:space,title:'이미지 첨부',chat}});
  assert.equal(response.status(),200);
  const page=await context.newPage(),errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  page.setDefaultTimeout(8000);
  await page.goto(url+'?chat='+chat);
  const input=page.locator('#prompt'),draft=page.locator('#attachmentDraft'),sent=page.locator('.sentAttachments');
  async function pictures(selector,count){
   await page.waitForFunction(({selector,count})=>{
    const imgs=document.querySelectorAll(selector+' img');
    return imgs.length===count&&Array.from(imgs).every(img=>img.complete&&img.naturalWidth>0);
   },{selector,count});
  }
  await input.focus();
  await page.evaluate(()=>navigator.clipboard.writeText('화면 확인'));
  await page.keyboard.press('Control+v');
  assert.equal(await input.inputValue(),'화면 확인');
  async function capture(color){
   await page.evaluate(async color=>{
    const canvas=document.createElement('canvas');canvas.width=800;canvas.height=400;
    const ctx=canvas.getContext('2d');ctx.fillStyle=color;ctx.fillRect(0,0,800,400);
    ctx.fillStyle='white';ctx.font='48px sans-serif';ctx.fillText('Screenshot',100,220);
    const blob=await new Promise(resolve=>canvas.toBlob(resolve));
    await navigator.clipboard.write([new ClipboardItem({'image/png':blob})]);
   },color);
  }
  await capture('#228866');
  let resume;
  const hold=new Promise(resolve=>resume=resolve);
  await page.route('**/upload?*',async route=>{await hold;await route.continue();},{times:1});
  await page.keyboard.press('Control+v');
  try{
   await pictures('#attachmentDraft [aria-busy]',1);
   assert.ok(await page.locator('#send').isDisabled());
  }finally{resume();}
  await draft.locator('button').waitFor();
  assert.equal(await input.inputValue(),'화면 확인');
  assert.ok(!/\.png/i.test(await draft.innerText()));
  const first=await draft.locator('img').getAttribute('src');
  assert.equal(await draft.locator('img').evaluate(i=>i.naturalWidth),224);
  await page.reload();
  await pictures('#attachmentDraft',1);
  assert.equal(await draft.locator('img').getAttribute('src'),first);
  await capture('#3463bd');
  await page.click('#settings');
  await page.keyboard.press('Control+v');
  await page.keyboard.press('Escape');
  await page.locator('#preferences').waitFor({state:'hidden'});
  await page.locator('#prompt').evaluate(el=>{el.focus();el.blur();});
  await page.keyboard.press('Control+v');
  await pictures('#attachmentDraft',2);
  await draft.locator('button').nth(1).waitFor();
  assert.equal(await input.evaluate(el=>document.activeElement===el),true);
  const second=await draft.locator('img').last().getAttribute('src');
  assert.notEqual(first,second);
  await page.setViewportSize({width:375,height:700});
  await page.emulateMedia({colorScheme:'dark'});
  assert.ok(await draft.evaluate(el=>el.scrollWidth<=el.clientWidth));
  await page.click('#send');
  await pictures('.sentAttachments',2);
  assert.equal(await draft.locator('img').count(),0);
  await page.reload();
  await pictures('.sentAttachments',2);
  assert.deepEqual(await sent.locator('img').evaluateAll(imgs=>imgs.map(i=>i.src)),[first,second]);
  assert.equal(await page.locator('.message.user').innerText(),'화면 확인');
  await input.evaluate(el=>{
   const bytes=atob(document.querySelector('.sentAttachments img').src.split(',')[1]);
   const file=Uint8Array.from(bytes,c=>c.charCodeAt(0));
   const event=new Event('paste',{bubbles:true,cancelable:true});
   Object.defineProperty(event,'clipboardData',{value:{items:[{kind:'file',getAsFile:()=>new File([file],'추가.png',{type:'image/png'})}]}});
   el.dispatchEvent(event);
  });
  await pictures('#attachmentDraft',1);
  await page.getByRole('button',{name:'추가.png 첨부 제거'}).click();
  assert.ok(await draft.isHidden());
  await page.locator('#attachmentPicker').setInputFiles({name:'broken.png',mimeType:'image/png',buffer:Buffer.from('invalid')});
  await draft.getByText('broken.png ×',{exact:true}).click();
  assert.ok(await draft.isHidden());
  assert.deepEqual(errors,[]);
  console.log('PASS native image and text paste, modal exclusion, two versions, draft and sent thumbnails, reload, items-only paste and removal');
 }finally{await browser?.close();fixture.kill();lines.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
