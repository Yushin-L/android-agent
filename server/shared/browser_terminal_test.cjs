// Read browser_fixture.py's startup JSON on stdin. Run both containers on the same loopback network.
const {chromium}=require('/opt/driver/node_modules/playwright');
const {readFileSync}=require('node:fs');
const {randomUUID}=require('node:crypto');
const assert=require('node:assert/strict');
const {origin,web}=JSON.parse(readFileSync(0,'utf8'));
const address=origin+'/shared/';

async function exercise(browser,width){
 const context=await browser.newContext({viewport:{width,height:800}});
 try{
  await context.addCookies([{url:address,name:'web_session',value:web,httpOnly:true}]);
  const page=await context.newPage();
  page.setDefaultTimeout(10000);
  const space=randomUUID(),chat=randomUUID(),second=randomUUID();
  async function post(data){
   return context.request.post(address+'api',{headers:{Origin:origin},data});
  }
  assert.equal((await post({action:'create_workspace',id:space,title:'Terminal test',chat})).status(),200);
  assert.equal((await post({action:'chat',id:second,space,title:'Second chat'})).status(),200);
  await page.goto(address+'?chat='+chat);
  function terminalResponse(op){
   return page.waitForResponse(r=>r.url()===address+'api'&&r.request().postDataJSON()?.op===op);
  }
  const opened=terminalResponse('open');
  await page.click('#toggleTerminal');
  const {id}=await (await opened).json();
  await page.locator('#terminalStatus',{hasText:'연결됨'}).waitFor();
  const input=page.frameLocator('#terminalFrame').locator('.xterm-helper-textarea');
  async function enter(text){
   await input.focus();await page.keyboard.type(text);await input.press('Enter');
  }
  function output(text){
   return page.waitForFunction(value=>document.querySelector('#terminalFrame').contentDocument?.body?.textContent.includes(value),text);
  }
  await enter("cd /tmp && export MARK=kept; printf 'before-%s\\n' switch; read -r reply; printf 'after-%s:%s:%s\\n' \"$reply\" \"$PWD\" \"$MARK\"");
  await output('before-switch');
  for(const [button,panel] of [['toggleBrowser','browserPanel'],['toggleFiles','filePanel']]){
   await page.click('#'+button);
   assert.ok(await page.locator('#'+panel).isVisible());
   assert.ok(await page.locator('#terminalPanel').isHidden());
   await page.click('#toggleTerminal');
   await output('before-switch');
  }
  await enter('return');
  await output('after-return:/tmp:kept');
  const closed=terminalResponse('close');
  if(width>800){
   await page.click('#toggleFiles');
   await page.click('#chatList button[data-id="'+second+'"]');
  }else{
   await page.click('#toggleTerminal');
  }
  assert.equal((await closed).request().postDataJSON().id,id);
  assert.equal((await post({action:'terminal',op:'read',id,chat,offset:0})).status(),410);
  console.log(width+'px: terminal process, directory, output and cleanup verified');
 }finally{await context.close();}
}

(async()=>{
 const browser=await chromium.launch({args:['--no-sandbox']});
 try{for(const width of [1330,390])await exercise(browser,width);}
 finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
