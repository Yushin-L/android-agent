// Exercise the page inside a resized widget WebView. Android supplies the panel bounds.
const assert=require('node:assert/strict');
const {spawn}=require('node:child_process');
const {randomUUID}=require('node:crypto');
const {once}=require('node:events');
const {createInterface}=require('node:readline');
const {chromium}=require('/opt/driver/node_modules/playwright');

(async()=>{
 const fixture=spawn('python3',['browser_fixture.py'],{cwd:__dirname,stdio:['ignore','pipe','inherit']});
 let browser;
 try{
  const [line]=await once(createInterface({input:fixture.stdout}),'line');
  const keys=JSON.parse(line),url=keys.origin+'/shared/';
  browser=await chromium.launch({args:['--no-sandbox']});
  const context=await browser.newContext({viewport:{width:375,height:300},isMobile:true,hasTouch:true});
  await context.addCookies([{url,name:'shared',value:keys.phone,httpOnly:true}]);
  const space=randomUUID(),chat=randomUUID();
  const result=await context.request.post(url+'api',{headers:{Authorization:'Bearer '+keys.phone},
   data:{action:'create_workspace',id:space,title:'위젯 입력',chat}});
  assert.equal(result.status(),200);
  const page=await context.newPage();
  page.setDefaultTimeout(7000);
  await page.goto(url+'?client=android84&entryMode=compose&chat='+chat);
  const prompt=page.locator('#prompt');
  await prompt.tap();
  assert.ok(await page.locator('.history').isHidden());
  let draft='';
  for(const [width,height] of [[375,300],[375,230],[600,176],[320,145],[375,300]]){
   await page.setViewportSize({width,height});
   const text='\n한글 입력 '+width+' '+height+'\n다음 줄 확인';
   await page.keyboard.insertText(text);
   draft+=text;
   await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
   assert.equal(await prompt.inputValue(),draft);
   assert.ok(await prompt.evaluate(e=>e===document.activeElement));
   for(const item of [prompt,page.locator('#send'),page.locator('#addAttachment')]){
    const box=await item.boundingBox();
    assert.ok(box&&box.y>=0&&box.y+box.height<=height+1,JSON.stringify({width,height,box}));
   }
   const visible=await prompt.evaluate(e=>{
    // Chromium leaves a few pixels of line spacing and padding below the caret.
    const style=getComputedStyle(e);
    const leading=parseFloat(style.lineHeight)-parseFloat(style.fontSize);
    const gap=e.scrollHeight-e.scrollTop-e.clientHeight;
    return e.selectionEnd===e.value.length&&gap<=leading/2+parseFloat(style.paddingBottom);
   });
   assert.ok(visible,'caret outside textarea at '+height);
  }
  console.log('PASS widget WebView viewport changes, multiline caret, Korean text, attachments and send control');
 }finally{fixture.kill();if(browser)await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
