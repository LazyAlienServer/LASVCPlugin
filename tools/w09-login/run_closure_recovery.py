"""Force real proxy death across captured/committed/missing native physical-close evidence."""
import argparse
import hashlib
import http.client
import http.server
import json
import os
import pathlib
import shutil
import socket
import subprocess
import threading
import time
import urllib.parse
import uuid

from run_real_confirmation import Browser
from run_real_transfer import Paper, PaperClient
from run_real_login import ROOT, LIMBO, CORE, ADAPTER, SOURCE, compile_plugin, load, digest, free_port, require

MODES=('captured-unsent','committed-lost-reply','uncaptured-close','outage-active')


class ClosureRelay:
    def __init__(self,mode):
        self.upstream=urllib.parse.urlsplit(os.environ['LASLOG_W09_BACKEND_URI']);self.mode=mode
        self.rows=[];self.connections={};self.blocked=True;self.seen=threading.Event();self.suppressed=0
        self.outage=False
        relay=self
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self,*_):pass
            def do_GET(self):self.forward()
            def do_POST(self):self.forward()
            def forward(self):
                size=int(self.headers.get('Content-Length',0));require(size<=32768,'Request size');body=self.rfile.read(size)
                if relay.outage:
                    relay.rows.append(dict(method=self.command,path=self.path,status=503,outage=True))
                    self.send_response(503);self.send_header('Content-Type','application/json');self.end_headers();self.wfile.write(b'{"requestId":"fixture","error":{"code":"AUTHORIZATION_STATE_UNAVAILABLE"}}');return
                physical=self.command=='POST' and '/native-connections/' in self.path and self.path.endswith('/end')
                if physical and relay.blocked and mode=='captured-unsent':
                    relay.seen.set();relay.suppressed+=1;self.close_connection=True;return
                if relay.blocked and '/execution-commands' in self.path:
                    self.send_response(503);self.send_header('Content-Type','application/json');self.end_headers();self.wfile.write(b'{"requestId":"fixture","error":{"code":"AUTHORIZATION_STATE_UNAVAILABLE"}}');return
                connection=http.client.HTTPConnection(relay.upstream.hostname,relay.upstream.port,timeout=5)
                try:
                    connection.request(self.command,self.path,body=body if size else None,headers={key:self.headers[key] for key in ('Authorization','Idempotency-Key','X-Operation-Id','Content-Type','Accept') if self.headers.get(key)})
                    response=connection.getresponse();content=response.read(65537);require(len(content)<=65536,'Response size')
                    value=json.loads(content).get('data',{})
                    row=dict(method=self.command,path=self.path,status=response.status)
                    if physical:row['operationId']=json.loads(body)['operationId']
                    if self.path.endswith('/closure'):row['state']=value.get('state')
                    if self.path.endswith('/connections') and response.status==201:relay.connections[value['nativeHandle']]=value['connectionId']
                    relay.rows.append(row)
                    if physical and relay.blocked and mode=='committed-lost-reply':relay.seen.set();self.close_connection=True;return
                    self.send_response(response.status);self.send_header('Content-Type',response.getheader('Content-Type','application/json'));self.send_header('Content-Length',str(len(content)));self.end_headers()
                    try:self.wfile.write(content)
                    except (BrokenPipeError,ConnectionResetError,ConnectionAbortedError):pass
                finally:connection.close()
        self.server=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler);self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
        self.uri=f'http://127.0.0.1:{self.server.server_port}/api/v1/gateway/'
    def close(self):self.server.shutdown();self.server.server_close();self.thread.join(timeout=3)


def scenario(mode,parent,artifact,plugin,java,node,browser,paper):
    folder=parent/mode;plugins=folder/'plugins';plugins.mkdir(parents=True)
    for source in (plugin,LIMBO):shutil.copy2(source,plugins/source.name)
    (plugins/'bStats').mkdir();(plugins/'bStats/config.txt').write_text('enabled=false\nserverUuid='+str(uuid.uuid4())+'\n')
    (plugins/'limboapi').mkdir();(plugins/'limboapi/config.yml').write_text("main:\n  check-for-updates: false\n  prepare-min-version: '1_18_2'\n  prepare-max-version: '1_18_2'\n")
    port=free_port();relay=ClosureRelay(mode);(folder/'forwarding.secret').write_text(paper.secret)
    (folder/'velocity.toml').write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{port}"
online-mode = true
force-key-authentication = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
game = "127.0.0.1:{paper.port}"
try = ["game"]
[forced-hosts]
"lobby.example.com" = ["game"]
"factions.example.com" = ["game"]
"minigames.example.com" = ["game"]
[advanced]
compression-threshold = -1
login-ratelimit = 0
read-timeout = 30000
log-player-connections = false
''')
    rows=[];processes=[];readers=[];started=[];client=None;replacement=None;checks={};problem=None
    name='W09B'+{'captured-unsent':'CaptureCrash','committed-lost-reply':'CommitCrash','uncaptured-close':'MissingClose','outage-active':'OutagePlay'}[mode]
    def launch(index):
        ready=threading.Event();started.append(ready)
        command=[str(java/'bin/java.exe'),'-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Dlas.w08.native=true','-Dlas.w08.native.lifecycle=true','-Dlas.w08.consumer.owner=las-w09-login-b','-Dlas.w08.delivery.timeoutMs=2000','-Dlas.w09.login.fixture=true','-Dlas.w09.binding=true','-Dlas.w09.execution=true','-Dlas.w09.durableClosures=true','-Dlas.w09.mode='+mode,'-Xms128m','-Xmx384m','-jar',str(artifact)]
        process=subprocess.Popen(command,cwd=folder,env=dict(os.environ,LASLOG_W09_BACKEND_URI=relay.uri,LASLOG_W09_JOURNAL_OWNER_URI=os.environ['LASLOG_W09_BACKEND_URI'],LASLOG_W09_TRANSFER_TIMEOUT='PT10S'),stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf-8',errors='replace');processes.append(process)
        def capture():
            with (folder/f'proxy-{index}.log').open('w',encoding='utf-8') as log:
                for line in process.stdout:
                    log.write(line);log.flush()
                    if 'Done (' in line:ready.set()
                    for prefix in ('W09_B ','W08_DELIVERY ','W08_GUARD '):
                        if prefix+'{' in line:
                            value=json.loads(line.split(prefix,1)[1]);value['boot']=index;rows.append(value)
        reader=threading.Thread(target=capture,daemon=True);readers.append(reader);reader.start();require(ready.wait(45),'Recovery proxy startup');return process
    def matching(kind,**fields):return [row for row in rows if row['kind']==kind and all(row.get(key)==value for key,value in fields.items())]
    def wait(predicate,label,seconds=8):
        until=time.monotonic()+seconds
        while not predicate():require(time.monotonic()<until,'Missing recovery condition: '+label);time.sleep(.01)
    def state():return browser.call('closure-state',handle=old)['state']
    def stop(process,forced=False):
        if process.poll() is not None:return
        if forced:subprocess.run(['taskkill','/PID',str(process.pid),'/T','/F'],capture_output=True);process.wait(timeout=10)
        else:process.stdin.write('shutdown\n');process.stdin.flush();process.wait(timeout=20)
    try:
        browser.call('reset',target=os.environ['LASLOG_W09_TARGET_ID']);browser.call('revoke',target=os.environ['LASLOG_W09_TARGET_ID']);browser.call('grant',target=os.environ['LASLOG_W09_TARGET_ID'])
        first=launch(1);client=PaperClient(port,name,node);wait(lambda:bool(client.links),'old click link');browser.call('open',url=client.links[-1]);browser.call('inspect',name=name);browser.call('confirm');wait(lambda:client.confirmed,'old confirmed')
        client.chat('/laslog-enter game');wait(lambda:client.paper_ready and bool(matching('DIRECT_ADMISSION_RESULT',disposition='CONNECTED')),'old Paper usable',15)
        old=matching('PRE',boot=1)[0]['handle']
        if mode=='outage-active':
            relay.blocked=False;relay.outage=True;browser.call('revoke',target=os.environ['LASLOG_W09_TARGET_ID']);time.sleep(.5)
            checks['existingGameplayContinuesDuringLaslogOutage']=not client.closed and client.paper_ready and not matching('PHYSICAL_CLOSED',handle=old)
            checks['revocationRemainsPendingDuringOutage']=state()['pending']>0 and state()['closed'] is False
            rejected=PaperClient(port,'W09BOutageNew',node)
            try:wait(lambda:rejected.closed,'new connection refused during outage');checks['newLoginRefusedWhileExistingContinues']=rejected.closed and not client.closed and not rejected.paper_ready
            finally:rejected.close()
            relay.outage=False;wait(lambda:client.closed and state()['pending']==0 and state()['closed'] is True,'deferred revocation after communication resumes')
            checks['restoredCommunicationExecutesPendingRestriction']=True;stop(first)
            checks['proxyCleanShutdown']=first.returncode==0
            checks['secretFreeJournal']=b'Bearer' not in (folder/'closure-journal/native-closures.bin').read_bytes()
        else:
            browser.call('revoke',target=os.environ['LASLOG_W09_TARGET_ID'])
            if mode!='uncaptured-close':
                # Actual native close -> forced capture before independent network recovery.
                client.close();require(relay.seen.wait(5),'forced close captured before send');wait(lambda:bool(matching('DURABLE_CLOSE_SEND',handle=old)),'capture forced before HTTP')
            stop(first,forced=True);checks['firstProxyActuallyKilled']=first.returncode!=0;checks['notGracefulShutdownClaim']=not matching('SHUTDOWN_DELIVERY',boot=1)
            before=state();checks['pendingTruthBeforeRestart']=before['pending']>0 if mode!='committed-lost-reply' else before['closed'] is True
            if mode=='uncaptured-close':checks['restartIsNotInventedPhysicalEvidence']=before['closed'] is False
            relay.blocked=False;second=launch(2)
            if mode!='uncaptured-close':wait(lambda:state()['closed'] is True and state()['pending']==0,'old close recovered from disk')
            else:time.sleep(.3);checks['uncapturedCloseStillPendingAfterRestart']=state()['closed'] is False and state()['pending']>0
            browser.call('grant',target=os.environ['LASLOG_W09_TARGET_ID']);replacement=PaperClient(port,name,node);wait(lambda:bool(replacement.links),'replacement current confirmation required')
            fresh=matching('PRE',boot=2)[0]['handle'];checks['newPhysicalHandleForSameIdentity']=fresh!=old
            replacement_state=browser.call('closure-state',handle=fresh)['state'];checks['oldRecoveryCannotEndReplacement']=replacement_state['closed'] is False and replacement_state['state']=='AWAITING_CONFIRMATION' and not replacement.closed
            browser.call('open',url=replacement.links[-1]);browser.call('inspect',name=name);browser.call('confirm');wait(lambda:replacement.confirmed,'replacement explicit browser confirmation')
            checks['replacementNeedsOwnBrowserConfirmation']=True
            if mode=='captured-unsent':checks['recoveredOriginalOperation']=len({row['operationId'] for row in relay.rows if row.get('operationId') and old in row['path']})==1 and any(row['path'].endswith('/end') and old in row['path'] and row['status']==200 for row in relay.rows)
            if mode=='committed-lost-reply':checks['acceptedCloseReadRepairsLostReply']=any(old in row['path'] and row['path'].endswith('/closure') and row.get('state')=='PHYSICAL_CLOSED' for row in relay.rows)
            replacement.close();wait(lambda:bool(matching('NATIVE_END_ACKNOWLEDGED',handle=fresh)),'replacement own close');stop(second)
            checks['secondProxyCleanShutdown']=second.returncode==0;checks['secretFreeJournal']=b'Bearer' not in (folder/'closure-journal/native-closures.bin').read_bytes()
    except Exception as failure:problem=dict(type=type(failure).__name__,message=str(failure))
    finally:
        if client:client.close()
        if replacement:replacement.close()
        for process in processes:
            if process.poll() is None:
                try:stop(process)
                except BaseException:stop(process,forced=True)
        for reader in readers:reader.join(timeout=5)
        relay.close()
    checks['ownProcessesStopped']=all(process.poll() is not None for process in processes) and all(not reader.is_alive() for reader in readers)
    report=dict(mode=mode,passed=problem is None and all(checks.values()),failure=problem,checks=checks,observations=rows,httpOperations=relay.rows,handles=[row['handle'] for row in matching('PRE')])
    path=folder/'evidence.json';path.write_text(json.dumps(report,indent=2)+'\n');print(json.dumps(dict(mode=mode,passed=report['passed'],report=str(path),failure=problem)),flush=True);require(report['passed'],'Native closure recovery failed: '+str(path));return report


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--java-home',type=pathlib.Path,required=True);parser.add_argument('--node',type=pathlib.Path,required=True);parser.add_argument('--mode',choices=('all',)+MODES,default='all');args=parser.parse_args()
    artifact,provenance=load(args.java_home);parent=ROOT/'build/w09-login'/('closure-recovery-'+str(uuid.uuid4()));parent.mkdir(parents=True);plugin=compile_plugin(parent,artifact,args.java_home);browser=None;paper=Paper(parent,args.java_home)
    try:browser=Browser(args.node);results=[scenario(mode,parent,artifact,plugin,args.java_home,args.node,browser,paper) for mode in MODES if args.mode in ('all',mode)]
    finally:
        try:browser_result=browser.close() if browser else None
        finally:clean=paper.close()
    require(clean,'Paper clean shutdown');value=dict(passed=True,results=results,browser=browser_result,coreSha256=digest(CORE),isolatedPluginSha256=digest(plugin),provenance=provenance,supportedProductionCommitReady=False,scope='Actual observed-close forced capture and process-crash replay;uncaptured close stays pending;not powerloss/restore latestness/live authority recovery')
    path=parent/'evidence.json';path.write_text(json.dumps(value,indent=2)+'\n');print('W09_RECOVERY_RESULT '+str(path),flush=True)
