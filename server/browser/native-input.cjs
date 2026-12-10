'use strict';
const {execFile} = require('node:child_process');

function xinput(args) {
  return new Promise((resolve,reject) => {
    execFile('xdotool',args,{timeout:8000,env:{...process.env,LC_ALL:'C.UTF-8'}},err=>err ? reject(new Error('Chrome 입력 실패')) : resolve());
  });
}

class NativeInput {
  constructor(context) { this.context=context; this.windows=new WeakSet(); this.scrollRemainder=0; }
  async focus(page) {
    if (!this.windows.has(page)) {
      const cdp=await this.context.newCDPSession(page);
      try {
        const {windowId,bounds}=await cdp.send('Browser.getWindowForTarget');
        if(bounds.windowState!=='fullscreen')await cdp.send('Browser.setWindowBounds',{windowId,bounds:{windowState:'fullscreen'}});
      } finally {await cdp.detach();}
      this.windows.add(page);
    }
    await page.bringToFront();
  }
  move(x,y) {return xinput(['mousemove',String(x),String(y)]);}
  down(button) {return xinput(['mousedown',button==='middle'?'2':'1']);}
  up(button) {return xinput(['mouseup',button==='middle'?'2':'1']);}
  text(page,value) {
    // Keep printable key events for web apps and commit IME text or paste as one edit.
    if (/^[ -~]$/.test(value)) return page.keyboard.type(value);
    return page.keyboard.insertText(value);
  }
  key(page,value) {
    return page.keyboard.press(value);
  }
  async scroll(x,y,dy) {
    this.scrollRemainder+=dy;
    const steps=Math.trunc(this.scrollRemainder/50);
    if (!steps)return;
    this.scrollRemainder-=steps*50;
    await xinput(['mousemove',String(x),String(y),'click','--repeat',String(Math.min(60,Math.abs(steps))),'--delay','0',steps<0?'4':'5']);
  }
}
module.exports={NativeInput};
