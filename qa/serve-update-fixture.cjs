// Input: a local Pack-Release output and a file created by Test-AndroidUpgrade at test time.
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const http = require('node:http');
const [folder, version, readyFile] = process.argv.slice(2);
if (!readyFile || !/^\d+\.\d+\.\d+$/.test(version)) throw Error('Expected release directory, version, ready-file');
const name = 'wispel-'+version+'.apk';
const checksums = 'wispel-'+version+'.sha256';
const apk = fs.readFileSync(path.join(folder,name));
const sums = fs.readFileSync(path.join(folder,checksums));
const digest = file=>crypto.createHash('sha256').update(file).digest('hex');
if (!sums.toString().split(/\r?\n/).includes(digest(apk)+'  '+name)) throw Error('APK does not match manifest');
const assets = [[name,apk],[checksums,sums]].map(([name,bytes])=>({
    name, size:bytes.length, state:'uploaded', digest:'sha256:'+digest(bytes),
    browser_download_url:'https://github.com/poyal/wispel/releases/download/v'+version+'/'+name
}));
const items=new Map([
    ['/latest',Buffer.from(JSON.stringify({draft:false,prerelease:false,tag_name:'v'+version,assets}))],
    ['/checksums',sums], ['/app.apk',apk]
]);
http.createServer((request,response)=>{
    const body=items.get(request.url);
    if (!body || !fs.existsSync(readyFile)) {response.writeHead(404);return response.end();}
    response.writeHead(200,{'Content-Length':body.length,'Content-Type':request.url==='/app.apk'?'application/vnd.android.package-archive':'application/octet-stream'});
    response.end(body);
}).listen(17551,'127.0.0.1');
