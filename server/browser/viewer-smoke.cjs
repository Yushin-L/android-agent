const { chromium } = require('playwright');
const fs = require('node:fs');

async function main() {
  const password = fs.readFileSync(0, 'utf8').trim();
  const marker = process.argv[2];
  if (!password || !/^[a-z0-9]{8,32}$/.test(marker)) throw new Error('Missing test credentials or marker');
  const browser = await chromium.launch({args: ['--autoplay-policy=no-user-gesture-required']});
  try {
    const page = await browser.newPage({viewport: {width: 1500, height: 900}});
    const origin = 'http://127.0.0.1:8080';
    const shot = await page.request.get(origin + '/api/room/screen/shot.jpg');
    if (shot.status() !== 401) throw new Error('Anonymous screenshot returned ' + shot.status());
    await page.goto(origin);
    const form = page.locator('form').filter({has: page.locator('input[type=password]')});
    await form.locator('input[type=text]').fill('browser-smoke');
    await form.locator('input[type=password]').fill(password);
    await form.locator('button[type=submit]').click();

    await page.waitForFunction(() => {
      const video = document.querySelector('video');
      return video?.videoWidth === 1280 && video.videoHeight === 720 && video.currentTime > 0;
    }, null, {timeout: 45000});
    const play = page.getByTestId('player-overlay');
    if (await play.isVisible()) await play.click();
    const control = page.getByTestId('control-request');
    if (await control.isVisible()) await control.click();

    // Click and type through the viewer. The harness checks the Chromium
    // window title independently on the remote X display.
    await page.getByTestId('player').click();
    await page.keyboard.type(marker, {delay: 65});
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => {
      const video = document.querySelector('video');
      return video?.getVideoPlaybackQuality().totalVideoFrames >= 2;
    });
    console.log('WebRTC viewer decoded 1280×720 video and sent pointer and keyboard input.');
  } finally {
    await browser.close();
  }
}
main().catch(error => { console.error(error.message); process.exitCode = 1; });
