'use strict';
const fs = require('node:fs');
const path = require('node:path');

const shell = fs.readFileSync(path.join(__dirname, 'document.html'), 'utf8');
const escape = text => text.replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const originFor = id => 'https://' + id + '.workspace.invalid';
const documentURL = tab => originFor(tab.id) + '/';
const headers = {'Cache-Control':'no-store','X-Content-Type-Options':'nosniff','Referrer-Policy':'no-referrer'};

function documentReader(token, endpoint) {
  return async (chat, id, extra, range) => {
    const url = new URL(endpoint);
    url.search = new URLSearchParams({chat, id, ...extra});
    return fetch(url, {headers:{Authorization:'Bearer '+token,...(range?{Range:range}:{})}, redirect:'error', signal:AbortSignal.timeout(65000)});
  };
}

async function installDocument(page, tab, read) {
  const {chat, id, name} = tab.document;
  const origin = originFor(tab.id);
  const filePath = '/content/' + encodeURIComponent(name);
  // Routes exist only on this Page. The mapping contains no credentials or file contents.
  await page.route(origin + '/**', async route => {
    const req = route.request(), url = new URL(req.url()), pathname = url.pathname;
    try {
      if (req.method() !== 'GET') return await route.abort();
      if (pathname === '/' && req.isNavigationRequest() && req.frame() === page.mainFrame()) {
        return await route.fulfill({contentType:'text/html; charset=utf-8', headers:{...headers,
          'Content-Security-Policy':"default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' blob: data:; connect-src 'self'; media-src 'self'; frame-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"},
          body:shell.replace('@@EMPTY@@',String(tab.document.size===0)).replaceAll('@@NAME@@', () => escape(name))});
      }
      const main = req.frame() === page.mainFrame();
      const html = /\.html?$/i.test(name);
      let extra = {};
      if (pathname === '/media' && main && req.resourceType()==='media' && !req.isNavigationRequest() &&
          new URL(page.url()).origin===origin && /\.(mp4|m4v|webm)$/i.test(name)) {
        const response = await read(chat, id, {media:'1'}, req.headers().range || 'bytes=0-');
        const mediaHeaders = {...headers};
        for (const key of ['content-type','content-range','accept-ranges']) {
          if (response.headers.has(key)) mediaHeaders[key]=response.headers.get(key);
        }
        return await route.fulfill({status:response.status,headers:mediaHeaders,body:Buffer.from(await response.arrayBuffer())});
      }
      if (pathname === '/data' && main && !req.isNavigationRequest() && new URL(page.url()).origin === origin && !html) {
        extra.page = url.searchParams.get('page') || '1';
      } else if (pathname === filePath && html && !main && req.isNavigationRequest() && req.frame().parentFrame() === page.mainFrame()) {
        // Uploaded HTML runs in an opaque sandbox. It cannot call the reader for other documents.
      } else if (/\.(md|markdown)$/i.test(name) && main && req.resourceType()==='image' &&
                 new URL(page.url()).origin===origin && pathname==='/images') {
        extra.asset=url.searchParams.get('path')||'';
      } else if (html && !main && !req.isNavigationRequest() && pathname.startsWith('/content/') &&
                 new URL(req.frame().url()).origin === origin) {
        extra.asset = decodeURIComponent(pathname.slice('/content/'.length));
      } else return await route.abort();
      const response = await read(chat, id, extra);
      const policy = "sandbox allow-scripts; default-src 'none'; script-src 'unsafe-inline' " + origin +
        "; style-src 'unsafe-inline' " + origin + "; img-src data: " + origin + "; font-src " + origin +
        "; form-action 'none'; base-uri 'none'; frame-ancestors " + origin;
      await route.fulfill({status:response.status, headers:{...headers,'content-type':response.headers.get('content-type'),
        'Content-Security-Policy':policy}, body:Buffer.from(await response.arrayBuffer())});
    } catch {
      await route.fulfill({status:503, contentType:'text/plain; charset=utf-8', body:'파일을 불러올 수 없습니다. 새로고침해 주세요.'}).catch(()=>{});
    }
  });
}
module.exports = {installDocument, documentURL, documentReader};
