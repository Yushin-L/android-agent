// Run against browser_fixture.py on an isolated loopback network, like browser_terminal_test.cjs.
const {chromium}=require('/opt/driver/node_modules/playwright');
const {readFileSync}=require('node:fs');
const assert=require('node:assert/strict');
const {spawn}=require('node:child_process');
const {once}=require('node:events');
const {createInterface}=require('node:readline');
const keys=JSON.parse(readFileSync(0,'utf8'));
const address=keys.origin+'/shared/';

(async()=>{
 const browser=await chromium.launch({args:['--no-sandbox']});
 try{
  const context=await browser.newContext();
  for(const action of ['model_login_status','model_login','model_phone_login','model_login_complete','model_logout']){
   const result=await context.request.post(address+'api',{headers:{Origin:keys.origin,Authorization:'Bearer '+keys.phone},data:{action}});
   assert.equal(result.status(),403);
  }
  await context.addCookies([{url:address,name:'web_session',value:keys.web,httpOnly:true}]);
  const web=await context.newPage();
  web.setDefaultTimeout(10000);
  await web.goto(address);
  await web.click('#settings');
  await web.locator('#modelSetup summary').click();
  await web.click('#startModelLogin');
  const signInLink=web.locator('#deviceLink');
  await signInLink.waitFor();
  const authorize=new URL(await signInLink.getAttribute('href'));
  assert.equal(authorize.origin,'https://auth.openai.com');
  const callback=new URL(authorize.searchParams.get('redirect_uri'));
  assert.equal(callback.hostname,'127.0.0.1');
  assert.ok((await web.innerText('#modelState')).includes(callback.port));
  await web.click('#modelLogout');
  await web.locator('#startModelLogin').waitFor();
  assert.equal(await signInLink.getAttribute('href'),null);
  await web.getByRole('button',{name:'설정 닫기'}).click();
  console.log('PASS owner-only FreeHand sign-in, callback port and cancellation');
  if(process.env.TEST_PC_LOGIN){
   await web.click('#settings');
   const native=async (action,fields={})=>{
    const reply=await context.request.post(address+'api',{headers:{Authorization:'Bearer '+keys.phone},data:{action,...fields}});
    assert.equal(reply.status(),200);
    return reply.json();
   };
   for(const action of ['phone_link_info','phone_link_start','phone_link_complete','phone_link_disconnect']){
    assert.equal((await context.request.post(address+'api',{headers:{Origin:keys.origin},data:{action}})).status(),403);
    assert.equal((await context.request.post(address+'api',{headers:{Origin:keys.origin,Authorization:'Bearer '+keys.phone},data:{action}})).status(),403);
   }
   await web.click('#startPhoneLogin');
   await web.locator('#linkNumber').waitFor();
   const {number,request}=await native('phone_link_info');
   assert.match(number,/^\d{6}$/);
   assert.equal(await web.innerText('#linkNumber'),number);
   assert.ok(await web.locator('#pcLogin').isHidden());
   const {url}=await native('phone_link_start',{request,port:48598,client:'issued',subject:'demo'});
   assert.equal(new URL(url).searchParams.get('state'),request);
   assert.equal(await web.locator('#deviceLink').getAttribute('href'),null);
   await native('phone_link_complete',{request,callback:{state:request,code:'fixture-only'}});
   await web.locator('#accountState',{hasText:'연결됨'}).waitFor();
   assert.equal((await native('phone_link_info')).state,'linked');
   assert.ok((await native('phone_link_disconnect')).revoked);
   await web.getByRole('button',{name:'설정 닫기'}).click();
   await web.click('#settings');
   console.log('PASS matching phone number, native-only callback, independent web logout');
   const [download]=await Promise.all([web.waitForEvent('download'),web.click('#pcLogin a')]);
   assert.equal(download.suggestedFilename(),'freehand_login.py');
   const path=await download.path();
   assert.ok(readFileSync(path,'utf8').includes(JSON.stringify(keys.origin)));
   const helper=spawn('python3',['-c',`
import runpy,sys
module = runpy.run_path(sys.argv[1])
with module["Listener"](module["ORIGIN"]) as listener:
    print(listener.start,flush=True)
    while not listener.received:
        listener.handle_request()
`,path],{stdio:['ignore','pipe','inherit']});
   const closed=once(helper,'exit');
   try{
    const [start]=await once(createInterface({input:helper.stdout}),'line');
    const tab=await context.newPage();
    tab.setDefaultTimeout(10000);
    const requests=[];
    tab.on('request',request=>requests.push(request.url()));
    await tab.route('https://auth.openai.com/api/accounts/authorize?*',route=>{
     const fields=new URL(route.request().url()).searchParams;
     const target=new URL(fields.get('redirect_uri'));
     assert.equal(target.hostname,'127.0.0.1');
     assert.equal(target.port,new URLSearchParams(new URL(start).hash.slice(1)).get('port'));
     target.search=new URLSearchParams({state:fields.get('state'),code:'fixture-only',client_id:'issued',iss:'https://auth.openai.com'});
     return route.fulfill({status:302,headers:{location:target.href}});
    });
    await tab.goto(start);
    await tab.click('#approve');
    await tab.getByText(/계정이 연결되었습니다/).waitFor();
    assert.equal(tab.url(),address+'connect.html');
    assert.ok(!requests.some(url=>url.startsWith(address)&&url.includes('fixture-only')));
    assert.equal((await closed)[0],0);
    await web.getByRole('button',{name:'설정 닫기'}).click();
    await web.click('#settings');
    await web.locator('#accountState',{hasText:'연결됨'}).waitFor();
    console.log('PASS downloaded PC helper, real loopback, browser session, simulated OAuth callback and token exchange');
   }finally{helper.kill();}
  }
 }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
