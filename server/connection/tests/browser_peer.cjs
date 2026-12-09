const {chromium}=require('/opt/driver/node_modules/playwright');
const http=require('http'),fs=require('fs'),path=require('path');
const base='/work/app/assets';
http.createServer((req,res)=>{
 const pathname=new URL(req.url,'http://localhost').pathname;
 if(pathname==='/android-agent/connection-api'){const proxy=http.request('http://aa-connect-signal:8080/android-agent/connection-api',{method:req.method,headers:{'content-type':'application/json','content-length':req.headers['content-length']||'0'}},r=>{res.writeHead(r.statusCode,r.headers);r.pipe(res);});proxy.on('error',()=>{res.writeHead(502);res.end('{}');});req.pipe(proxy);return;}
 const allowed={'/':'connection-probe/index.html','/index.html':'connection-probe/index.html','/probe.js':'connection-probe/probe.js','/signaling.js':'connection-probe/signaling.js','/diagnostics.js':'connection-probe/diagnostics.js','/style.css':'connection-probe/style.css','/fonts/Pretendard-Regular.otf':'fonts/Pretendard-Regular.otf'};
 if(!allowed[pathname]){res.writeHead(404);return res.end();}
 res.setHeader('Content-Security-Policy',"default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-src 'none'");
 const file=path.join(base,allowed[pathname]);res.setHeader('Content-Type',file.endsWith('.html')?'text/html':file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'font/otf');
 res.end(fs.readFileSync(file));
}).listen(8080,'0.0.0.0');
(async()=>{
 const server=await chromium.launchServer({headless:true,host:'0.0.0.0',port:9090,args:['--no-sandbox','--disable-dev-shm-usage']});
 fs.writeFileSync('/work/app/results/connection-peer-'+process.env.PEER+'.json',JSON.stringify({ws:server.wsEndpoint()}));
})();
