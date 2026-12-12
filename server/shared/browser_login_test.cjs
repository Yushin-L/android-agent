// Run against browser_fixture.py on an isolated loopback network, like browser_terminal_test.cjs.
const {chromium}=require('/opt/driver/node_modules/playwright');
const {readFileSync}=require('node:fs');
const assert=require('node:assert/strict');
const keys=JSON.parse(readFileSync(0,'utf8'));
const address=keys.origin+'/shared/';

(async()=>{
 const browser=await chromium.launch({args:['--no-sandbox']});
 try{
  const context=await browser.newContext();
  for(const action of ['model_login_status','model_login','model_logout']){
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
 }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
