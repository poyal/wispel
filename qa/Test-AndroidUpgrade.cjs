// Run on a dedicated, unlocked Galaxy with Wi-Fi on and no Wispel installation.
const assert = require('node:assert/strict');
const {execFileSync} = require('node:child_process');
const {readFileSync, writeFileSync} = require('node:fs');
const {join, resolve} = require('node:path');
const {randomUUID} = require('node:crypto');
const https = require('node:https');
const {setTimeout: sleep} = require('node:timers/promises');
const [oldApk, newApk, reportPath] = process.argv.slice(2);
const env = process.env;
const device = env.WISPEL_ADB_PORT ? ['-H','127.0.0.1','-P',env.WISPEL_ADB_PORT,'-d'] : ['-d'];
const pkg = 'app.wispel.phone';
const run = (exe,args) => execFileSync(exe,args,{encoding:'utf8',timeout:90000,maxBuffer:24e6}).trim();
const adb = (...args) => run(env.WISPEL_ADB || 'adb',[...device,...args]);
const sh = (...args) => adb('shell',...args);
const cli = (...args) => run(env.WISPEL_QA_EXE,[...args,'--home',env.WISPEL_QA_HOME]);
const cfg = JSON.parse(readFileSync(join(env.WISPEL_QA_HOME,'server.json'),'utf8'));
const ca = readFileSync(env.WISPEL_QA_CA);
const status = () => JSON.parse(cli('status'));
const report = {};
async function post(path,data,token) {
    return new Promise((ok,fail)=>{
        const headers={'Content-Type':'application/json'};
        if(token) headers.Authorization='Bearer '+token;
        const req=https.request(cfg.Url+path,{method:'POST',ca,headers,timeout:8000},res=>{
            let body='';res.on('data',c=>body+=c);res.on('end',()=>{
                if(res.statusCode!==200) return fail(Error('HTTP '+res.statusCode));
                ok(JSON.parse(body));
            });
        });
        req.on('error',fail);req.on('timeout',()=>req.destroy(Error('timeout')));req.end(JSON.stringify(data));
    });
}
async function waitFor(fn,ms,label) {
    const end=Date.now()+ms;
    do {const result=fn();if(result)return result;await sleep(450);} while(Date.now()<end);
    throw Error('Timed out: '+label);
}
const tree = () => adb('exec-out','uiautomator','dump','/dev/tty');
async function tap(label, allowedPackage=pkg) {
    const rect=await waitFor(()=>tree().split('<node ').find(s=>s.includes('text="'+label+'"')&&s.includes('package="'+allowedPackage+'"'))?.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/),30000,label);
    sh('input','tap',String((Number(rect[1])+Number(rect[3]))>>1),String((Number(rect[2])+Number(rect[4]))>>1));
}
function releaseVersion() {
    return sh('dumpsys','package',pkg).match(/versionName=([^\s]+)/)?.[1];
}
async function main() {
    assert(oldApk&&newApk&&reportPath);
    assert.equal(sh('pm','list','packages',pkg),'','Requires a clean dedicated phone');
    assert.match(sh('cmd','wifi','status'),/^Wifi is enabled/i);
    const screenWasAwake=/mWakefulness=Awake/.test(sh('dumpsys','power'));
    let installed=false,wifiTouched=false;
    const senderName='업데이트 시험폰';
    try {
        report.model=sh('getprop','ro.product.model');
        assert.match(adb('install',resolve(oldApk)),/Success/); installed=true;
        report.oldVersion=releaseVersion();
        sh('pm','grant',pkg,'android.permission.POST_NOTIFICATIONS');
        sh('input','keyevent','KEYCODE_WAKEUP');
        if(!/\bsecure=true/.test(sh('dumpsys','window','policy'))) sh('wm','dismiss-keyguard');
        const invite=cli('pair','receive');
        assert.match(invite,/^wispel:\/\/pair\?[a-zA-Z0-9%:=.&_-]+$/);
        sh("am start -W -a android.intent.action.VIEW -n "+pkg+"/.Home -d '"+invite+"'");
        await tap('이 역할로 등록');await tap('직접 수신 켜기');
        await waitFor(()=>tree().includes('text="연결됨"'),20000,'initial connection');
        const receiver=status().devices.find(d=>d.role==='receive');
        assert(receiver);report.receiverBefore=receiver.id;
        const sender=await post('/v1/pair',{code:new URL(cli('pair','send')).searchParams.get('code'),platform:'ios',name:senderName});
        const send=e=>post('/v1/events',e,sender.token);
        const event=kind=>({eventId:randomUUID(),sourceId:sender.id,kind,occurredAt:Date.now()});
        const records=events=>events.map(e=>status().events.find(r=>r.sourceId===sender.id&&r.eventId===e.eventId));
        const baseline=event('mail');await send(baseline);
        await waitFor(()=>records([baseline])[0]?.status==='ack',20000,'baseline ACK');
        if (env.WISPEL_QA_DISABLED==='1') {
            await tap('기기 설정');await tap('기기 관리');await tap('직접 수신 중지');
            await waitFor(()=>!sh('dumpsys','activity','services',pkg).includes('isForeground=true'),15000,'manual stop');
            sh('input','keyevent','KEYCODE_HOME');
            assert.match(adb('install','-r',resolve(newApk)),/Success/);
            report.newVersion=releaseVersion();
            const queued=event('sms');await send(queued);await sleep(6000);
            report.foregroundAfter=sh('dumpsys','activity','services',pkg).includes('isForeground=true');
            report.pending=records([queued])[0]?.status;
            assert(!report.foregroundAfter&&report.pending&&report.pending!=='ack');
            report.receiverAfter=status().devices.find(d=>d.role==='receive')?.id;
            assert.equal(report.receiverAfter,receiver.id);
            report.passed=true;return;
        }
        const useInstaller=Boolean(env.WISPEL_QA_FEED_READY);
        let installerPackage;
        if(useInstaller) {
            writeFileSync(env.WISPEL_QA_FEED_READY,'ready');
            sh('appops','set',pkg,'REQUEST_INSTALL_PACKAGES','allow');
            const targetVersion=env.WISPEL_QA_NEW_VERSION || '1.0.1';
            await tap('기기 설정');await tap('업데이트');await tap('업데이트 확인');await tap(targetVersion+' APK 다운로드');
            try { await tap(targetVersion+' 업데이트 설치'); }
            catch (error) {
                report.updateMessages=[...tree().matchAll(/text="([^"]+)"/g)].map(m=>m[1]).filter(t=>/업데이트|다운로드|설치|APK|체크섬|저장|버전|파일|확인|KB/.test(t)&&!t.includes('://'));
                throw error;
            }
            installerPackage=await waitFor(()=>tree().match(/package="([^"]*(?:packageinstaller|permissioncontroller)[^"]*)"/i)?.[1],25000,'system installer');
            report.installerPackage=installerPackage;
        } else sh('input','keyevent','KEYCODE_HOME');
        wifiTouched=true;sh('svc','wifi','disable');
        await waitFor(()=>/^Wifi is disabled/i.test(sh('cmd','wifi','status')),15000,'Wi-Fi off');
        if(!useInstaller) sh('input','keyevent','KEYCODE_SLEEP');
        const pending=[event('kakao'),event('kakao')];
        for(const e of pending)await send(e);
        await send(pending[0]);
        await sleep(1400);
        report.offlineStatus=records(pending).map(r=>r?.status);
        assert(report.offlineStatus.every(s=>s&&s!=='ack'));
        const since=sh('date','+%m-%d_%H:%M:%S.000').replace('_',' ');
        if(useInstaller) {
            const installLabel=await waitFor(()=>['업데이트','설치','Update','Install'].find(l=>tree().split('<node ').some(n=>n.includes('package="'+installerPackage+'"')&&n.includes('text="'+l+'"'))),25000,'confirm update');
            await tap(installLabel,installerPackage);
            await waitFor(()=>releaseVersion()===(env.WISPEL_QA_NEW_VERSION || '1.0.1'),80000,'new package version');
            sh('input','keyevent','KEYCODE_SLEEP');
        } else assert.match(adb('install','-r',resolve(newApk)),/Success/);
        report.newVersion=releaseVersion();assert.notEqual(report.newVersion,report.oldVersion);
        await waitFor(()=>/isForeground=true/.test(sh('dumpsys','activity','services',pkg)),20000,'foreground receiver after package replacement');
        sh('svc','wifi','enable');
        await waitFor(()=>records(pending).every(r=>r?.status==='ack'),75000,'both backlog ACKs');
        await send(pending[1]);await sleep(900);
        const current=status();
        report.receiverAfter=current.devices.find(d=>d.role==='receive')?.id;
        assert.equal(report.receiverAfter,receiver.id);
        report.events=pending.map(e=>{
            const rows=current.events.filter(r=>r.sourceId===sender.id&&r.eventId===e.eventId);
            assert.equal(rows.length,1);
            return {id:e.eventId,status:rows[0].status,elapsedMs:rows[0].ackAt-rows[0].created};
        });
        const launches=adb('logcat','-b','events','-d','-T',since,'-s','wm_create_activity','wm_resume_activity','am_create_activity','am_resume_activity').split('\n').filter(l=>l.includes(pkg+'/.Home'));
        report.homeLaunches=launches.length;assert.equal(launches.length,0);
        const notifications=sh('dumpsys','notification');
        const tag='tag='+sender.id+'.kakao ';
        const active=notifications.split('\n').filter(l=>l.includes('NotificationRecord(')&&l.includes('pkg='+pkg+' ')&&l.includes(tag));
        // The active-list dump may repeat its records in the ranking section.
        assert(active.length>0);report.systemTag=sender.id+'.kakao';
        report.lockedAtAck=/\bshowing=true/.test(sh('dumpsys','window','policy'));
        const text=senderName+' · 2건';
        const sections=sh('dumpsys','notification','--noredact').split('NotificationRecord(');
        const detail=sections.find(s=>s.split('\n')[0].includes(tag)&&s.includes('android.text='));
        report.recordHasTwo=Boolean(detail?.includes(text));
        sh('input','keyevent','KEYCODE_WAKEUP');await sleep(900);
        if(!/\bsecure=true/.test(sh('dumpsys','window','policy'))) sh('wm','dismiss-keyguard');
        sh('input','keyevent','KEYCODE_HOME');await sleep(650);
        sh('cmd','statusbar','expand-notifications');await sleep(900);
        if(tree().includes(text)) report.systemCard=text;
        if(!report.recordHasTwo&&!report.systemCard) {
            // Reconnection, notification posting and zero Home launches have already been measured.
            // Now open the normal read-only history view to verify the persisted count independently.
            sh('cmd','statusbar','collapse');sh('am','start','-W','-n',pkg+'/.Home');
            const history=await waitFor(()=>{const xml=tree();return xml.includes('text="카카오톡"')&&xml.includes('text="'+senderName+'"')&&xml.includes('text="2건"');},15000,'persisted two-event group');
            report.countVerifiedInHistory=Boolean(history);
        }
        report.passed=true;
    } finally {
        if(wifiTouched&&!/^Wifi is enabled/i.test(sh('cmd','wifi','status'))) sh('svc','wifi','enable');
        sh('cmd','statusbar','collapse');
        if(installed) {assert.match(adb('uninstall',pkg),/Success/);assert.equal(sh('pm','list','packages',pkg),'');}
        if(!screenWasAwake) sh('input','keyevent','KEYCODE_SLEEP');
        writeFileSync(reportPath,JSON.stringify(report,null,2));
    }
}
main().catch(e=>{console.error(e.message.replace(/wispel:\/\/pair\?[^'\s]+/g,'[invite]'));process.exitCode=1;});
