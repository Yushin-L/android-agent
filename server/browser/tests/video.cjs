'use strict';
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');

module.exports=async function videoPlayback(page,room,base,scope){
 await page.goto(base+'?chat='+scope.other);
 await page.locator('#toggleFiles').click();
 for(const name of ['sample.mp4','sample.webm']){
  await page.locator('#fileList').getByText(name,{exact:true}).click();
  const tab=page.locator('#browserTabs [role=tab][aria-selected=true]').filter({hasText:name});
  const id=await tab.getAttribute('data-id');
  const local=page.locator('#browserVideo');
  const remote=room.pages.get(id).locator('video');
  await local.waitFor({state:'attached'});
  const supportsCodec=name!=='sample.mp4'||await local.evaluate(v=>Boolean(v.canPlayType('video/mp4; codecs="avc1.42E01E, mp4a.40.2"')));
  if(process.env.TEST_CHROME_BIN)assert.ok(supportsCodec,'expected the selected Chrome build to include H.264/AAC');
  if(!supportsCodec)await page.locator('#browserFileDownload').waitFor();
  for(const player of supportsCodec?[local,remote]:[]){
   await player.waitFor();
   await player.evaluate(async video=>{
    video.muted=true;
    await video.play();
   });
   await player.evaluate(video=>new Promise(resolve=>{
    if(video.currentTime>0)return resolve();
    video.addEventListener('timeupdate',resolve,{once:true});
   }));
   const playback=await player.evaluate(async video=>{
    video.pause();
    const seek=new Promise(resolve=>video.addEventListener('seeked',resolve,{once:true}));
    video.currentTime=video.duration*.75;await seek;
    return [video.videoWidth,video.currentTime,video.duration,video.webkitAudioDecodedByteCount];
   });
   assert.ok(playback[3]>0,'audio track decoded');assert.equal(playback[0],64);assert.ok(playback[1]>1&&playback[1]<playback[2]);
  }
  console.log(name,supportsCodec?'played and sought locally and remotely':'unsupported codec download verified');
  const url=await local.evaluate(v=>v.currentSrc);
  const bytes=fs.readFileSync(path.join(__dirname,'media',name));
  const r=await page.request.get(url,{headers:{Range:'bytes=8-23'}});
  assert.equal(r.status(),206);assert.equal(r.headers()['content-range'],'bytes 8-23/'+bytes.length);
  assert.deepEqual(await r.body(),bytes.subarray(8,24));
  const suffix=await page.request.get(url,{headers:{Range:'bytes=-4'}});
  assert.deepEqual(await suffix.body(),bytes.subarray(-4));
  assert.equal((await page.request.get(url,{headers:{Range:'bytes='+bytes.length+'-'}})).status(),416);
  assert.equal((await fetch(url)).status,401);
 }
 await page.locator('#fileList').getByText('broken.mp4',{exact:true}).click();
 await page.locator('#browserFileDownload').waitFor();
 assert.equal(await page.locator('#browserFileDownload').getAttribute('download'),'broken.mp4');
 await page.click('#toggleBrowser');
 assert.equal(await page.locator('#browserVideo').getAttribute('src'),null);
 console.log('PASS video controls, authenticated byte ranges and original download on decode failure');
};
