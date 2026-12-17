// Run inside android-agent-browser-credential-test:1 with --network none.
const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');
const { once } = require('node:events');
const { createInterface } = require('node:readline');
const { chromium } = require('/opt/driver/node_modules/playwright');

const fixture = `
import json, sys
from test_calendar import CalendarTest
test = CalendarTest()
test.setUp()
try:
    fx = test.fx
    origin = f"http://127.0.0.1:{fx.endpoint.server_port}"
    fx.app.origin = test.cal.origin = origin
    test.cal.desktop = True
    other, _ = test.other_run()
    print(json.dumps(dict(origin=origin, link=test.call()["connectUrl"], space=fx.space, other=other,
                          cookie=fx.web["Cookie"].split("=", 1)[1])), flush=True)
    sys.stdin.read()
finally:
    test.doCleanups()
`;

(async () => {
    const child = spawn('python3', ['-c', fixture], { cwd: __dirname, stdio: ['pipe', 'pipe', 'inherit'] });
    let browser;
    try {
        const [line] = await once(createInterface({input: child.stdout}), 'line');
        const {origin, link, space, other, cookie} = JSON.parse(line);
        browser = await chromium.launch({args: ['--no-sandbox']});
        const context = await browser.newContext();
        await context.addCookies([{url: origin, name: 'web_session', value: cookie, httpOnly: true}]);
        const page = await context.newPage();
        async function submit(button, status) {
            const [response] = await Promise.all([
                page.waitForResponse(r => r.request().method() === 'POST'),
                page.getByRole('button', {name: button}).click()
            ]);
            const headers = await response.request().allHeaders();
            assert.equal(headers.origin, origin);
            assert.ok(!headers.referer || headers.referer === origin + '/', 'form URL included in Referer');
            assert.equal(response.status(), status);
        }
        await page.goto(link);
        await page.getByLabel('데스크톱 클라이언트 ID').fill('fixture.apps.googleusercontent.com');
        await page.getByLabel('클라이언트 시크릿').fill('fixture-secret');
        await submit('연결 시작', 200);
        const consent = new URL(await page.getByRole('link', {name:'새 탭에서 Google 승인하기'}).getAttribute('href'));
        const result = new URL(consent.searchParams.get('redirect_uri'));
        result.searchParams.set('state', consent.searchParams.get('state'));
        result.searchParams.set('code', 'fixture-code');
        await page.getByLabel('승인 후 돌아온 주소').fill(result.href);
        await submit('인증정보 등록', 303);
        await page.goto(origin + '/shared/calendar/manage?space=' + other);
        await page.getByText(/연결됨/).waitFor();
        await submit('모든 작업 공간에서 연결 해제', 303);
        await page.getByText(/연결 전/).waitFor();
        await page.goto(origin + '/shared/calendar/manage?space=' + space);
        await page.getByText(/연결 전/).waitFor();
        console.log('PASS native browser forms: start, register, cross-workspace status and disconnect');
    } finally {
        child.stdin.end();
        if (browser) await browser.close();
    }
})().catch(error => { console.error(error); process.exitCode = 1; });
