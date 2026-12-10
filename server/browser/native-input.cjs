'use strict';
const {execFile} = require('node:child_process');

function xinput(args, stdin) {
  return new Promise((resolve,reject) => {
    const child=execFile('xdotool',args,{timeout:8000,env:{...process.env,LC_ALL:'C.UTF-8'}},err=>err ? reject(new Error('Chrome 입력 실패')) : resolve());
    child.stdin.on('error',()=>{});
    child.stdin.end(stdin);
  });
}

const keys={Control:'ctrl',Shift:'shift',Alt:'alt',Enter:'Return',Backspace:'BackSpace',Escape:'Escape',
  ArrowLeft:'Left',ArrowRight:'Right',ArrowUp:'Up',ArrowDown:'Down',PageUp:'Prior',PageDown:'Next',Space:'space'};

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
    // A completed IME composition or paste is one edit, independent of X11's keyboard layout.
    if (!/^[ -~]$/.test(value)) return page.keyboard.insertText(value);
    return xinput(['type','--clearmodifiers','--delay','0','--file','-'],value);
  }
  key(page,value) {
    // Other modified shortcuts go to the page, not the window manager or Chrome chrome.
    if(value.includes('+') && !/^(?:Shift|Control)\+(?:[acvxzy]|Tab|Enter|ArrowLeft|ArrowRight|Home|End|Backspace|Delete)$/i.test(value))
      return page.keyboard.press(value);
    return xinput(['key','--clearmodifiers',value.split('+').map(k=>keys[k]||(k.length===1?k.toLowerCase():k)).join('+')]);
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
