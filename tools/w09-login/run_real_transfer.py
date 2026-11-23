"""Configured native cutover browser/PG admission to pinned Paper, fixture identity only."""
import argparse
import hashlib
import http.client
import json
import os
import pathlib
import queue
import secrets
import shutil
import socket
import subprocess
import threading
import time
import urllib.parse
import uuid

from run_real_confirmation import Browser
from run_real_login import ROOT, ADAPTER, LIMBO, digest, require
from run_paper_gateway import ProcessLog
from run_paper_ref import PAPER_SHA, PLUGIN_PINS
from run_paper_ref import NODE_MODULES, npm_package_version

CONFIGURED_MODES=('positive','limbo-initial-positive','denied','revoked-active','backend-unavailable','endpoint-unbound-active','endpoint-unbound-held')
NATIVE_ARTIFACT=ROOT/'build/w08-probe/native-cutover/velocity-LASVC-NATIVE-CUTOVER-CANDIDATE.jar'
NATIVE_SHA='07240726db4cd6bc4b84b8588fda9aa437e5bf7c2bf38f0f7c2d3dbbfd58208e'
RESERVED_PORTS={9000,8090,3443,54329,54330,25565,25566,25567,13000,18090,18091,25692,25693}


def free_port():
    while True:
        with socket.socket() as listener:
            listener.bind(('127.0.0.1',0));port=listener.getsockname()[1]
            if port not in RESERVED_PORTS:return port


class PaperClient:
    def __init__(self,port,name,node):
        require(npm_package_version('minecraft-protocol')=='1.66.2' and npm_package_version('minecraft-data')=='3.97.0','Pinned client dependencies changed')
        self.responses=queue.Queue(maxsize=16);self.errors=[];self.facts={};self.stopped=False
        self.process=subprocess.Popen([str(node),str(pathlib.Path(__file__).with_name('transfer-client.cjs')),str(port),name],env=dict(os.environ,NODE_PATH=str(NODE_MODULES)),stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,encoding='utf-8')
        def read():
            for line in self.process.stdout:
                try:self.responses.put(json.loads(line),timeout=5)
                except (ValueError,queue.Full):self.errors.append('Invalid protocol worker output');return
        def errors():
            for _ in self.process.stderr:
                if len(self.errors)<8:self.errors.append('Protocol worker stderr')
        self.thread=threading.Thread(target=read,daemon=True);self.stderr=threading.Thread(target=errors,daemon=True);self.thread.start();self.stderr.start()
        require(self.responses.get(timeout=15).get('ready'),'Protocol worker not ready')
    def call(self,action,**fields):
        self.process.stdin.write(json.dumps(dict(action=action,**fields))+'\n');self.process.stdin.flush();return self.responses.get(timeout=5)
    def snapshot(self):
        if not self.stopped:self.facts=self.call('snapshot')
        return self.facts
    @property
    def links(self):return self.snapshot().get('links',[])
    @property
    def confirmed(self):return self.snapshot().get('confirmed',False)
    @property
    def paper_ready(self):return self.snapshot().get('paperReady',False)
    @property
    def teleports(self):return self.snapshot().get('teleports',0)
    @property
    def closed(self):return self.snapshot().get('closed',False)
    @property
    def failure(self):return self.facts.get('failure') or ('client-worker-error' if self.errors else None)
    def chat(self,value):require(self.call('chat',value=value).get('ok'),'Chat failed')
    def close(self):
        if self.stopped:return
        try:self.snapshot();self.call('close');self.process.wait(timeout=5)
        except BaseException:
            if self.process.poll() is None:subprocess.run(['taskkill','/PID',str(self.process.pid),'/T','/F'],capture_output=True);self.process.wait(timeout=5)
        self.stopped=True;self.thread.join(timeout=3);self.stderr.join(timeout=3)


class Paper:
    def __init__(self,parent,java,*,folder='paper',secret=None,observe=True):
        self.folder=parent/folder;plugins=self.folder/'plugins';plugins.mkdir(parents=True)
        artifact=ROOT/'build/w08-probe/paper-26.2-92.jar';require(digest(artifact)==PAPER_SHA,'Pinned Paper changed')
        for name in ('ViaVersion-5.11.1-SNAPSHOT.jar','ViaBackwards-5.11.1-SNAPSHOT.jar'):
            source=ROOT/'ref'/name;require(digest(source)==PLUGIN_PINS[name],'Pinned Via changed');shutil.copy2(source,plugins/name)
        if observe:
            observer=ROOT/'build/libs/LASVCPlugin-1.0-SNAPSHOT-w08-paper-probe.jar';require(observer.is_file(),'Build isolated Paper observer');shutil.copy2(observer,plugins/observer.name)
        manifest=pathlib.Path(os.environ['LASLOG_W09_PAPER_CACHE_MANIFEST']).resolve(strict=True)
        require(digest(manifest)==os.environ['LASLOG_W09_PAPER_CACHE_MANIFEST_SHA256'],'Paper public bootstrap manifest differs')
        for item in json.loads(manifest.read_text(encoding='utf-8'))['files']:
            relative=pathlib.PurePosixPath(item['destinationRelativePath'])
            require(relative.parts and not relative.is_absolute() and '..' not in relative.parts and relative.parts[0] in ('libraries','versions','cache'),'Unsafe public cache path')
            source=pathlib.Path(item['sourcePath']);require(source.is_file() and digest(source)==item['sha256'],'Paper public cache input differs')
            destination=self.folder/pathlib.Path(*relative.parts);destination.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(source,destination)
            require(digest(destination)==item['sha256'],'Copied Paper public cache input differs')
        self.port=free_port();self.secret=secrets.token_hex(32) if secret is None else secret
        (self.folder/'eula.txt').write_text('eula=true\n')
        (self.folder/'server.properties').write_text(f'''server-ip=127.0.0.1
server-port={self.port}
online-mode=false
enforce-secure-profile=false
network-compression-threshold=-1
view-distance=2
simulation-distance=2
spawn-protection=0
enable-rcon=false
enable-query=false
max-players=8
''')
        (self.folder/'config').mkdir();(self.folder/'config/paper-global.yml').write_text(f"_version: 31\nproxies:\n  velocity:\n    enabled: true\n    online-mode: false\n    secret: '{self.secret}'\n")
        (plugins/'ViaVersion').mkdir();(plugins/'ViaVersion/config.yml').write_text('check-for-updates: false\n')
        (plugins/'bStats').mkdir();(plugins/'bStats/config.yml').write_text('enabled: false\n')
        self.process=ProcessLog([str(java/'bin/java.exe'),'-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Dlas.w08.paper.probe=true','-Xms512m','-Xmx1536m','-jar',str(artifact),'--nogui'],self.folder,'paper-output.log')
        try:
            self.process.await_line('Done (')
            if observe:self.process.await_line('W08_PAPER_PROBE_ENABLED')
        except BaseException:self.process.stop('stop');raise
    def close(self):return self.process.stop('stop')


class AdmissionRelay:
    def __init__(self,mode):
        upstream=urllib.parse.urlsplit(os.environ['LASLOG_W09_BACKEND_URI']);self.upstream=upstream;self.rows=[];self.entered=threading.Event();self.release=threading.Event();self.held=None
        relay=self
        import http.server
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self,*_):pass
            def do_GET(self):self.forward()
            def do_POST(self):self.forward()
            def do_PUT(self):self.forward()
            def forward(self):
                size=int(self.headers.get('Content-Length',0));require(size<=32768,'Oversized gateway request');body=self.rfile.read(size);c=http.client.HTTPConnection(upstream.hostname,upstream.port,timeout=5)
                try:
                    c.request(self.command,self.path,body=body if size else None,headers={key:self.headers[key] for key in ('Authorization','Idempotency-Key','X-Operation-Id','Content-Type','Accept') if self.headers.get(key)})
                    response=c.getresponse();data=response.read(65537);require(len(data)<=65536,'Oversized backend response');value=json.loads(data).get('data',{})
                    row=dict(method=self.command,path=self.path,status=response.status)
                    if self.path.endswith('/endpoints') and response.status==200:
                        row['gameEndpointDiscovered']=any(item.get('serverName')=='game' and item.get('present') is True for item in value.get('endpoints',[]))
                        row['waitingEndpointDiscovered']=any(item.get('serverName')=='waiting' and item.get('present') is True for item in value.get('endpoints',[]))
                    if self.path.endswith('/admissions'):
                        expected={'transferId','transferSequence','targetServerName','endpointRevision'}
                        require(set(json.loads(body))==expected,'Unexpected admission fields');row.update(decision=value.get('decision'),reason=value.get('reasonCode'))
                    if self.path.endswith('/ack') and '/execution-commands/' in self.path:row.update(outcome=value.get('outcome'),commandId=value.get('commandId'))
                    relay.rows.append(row)
                    if mode=='endpoint-unbound-held' and value.get('decision')=='ALLOW' and relay.held is None:
                        relay.held=(self.path,body,{key:self.headers[key] for key in ('Authorization','Idempotency-Key','Content-Type','Accept') if self.headers.get(key)});relay.entered.set();relay.release.wait(8)
                    self.send_response(response.status);self.send_header('Content-Type',response.getheader('Content-Type','application/json'));self.send_header('Content-Length',str(len(data)));self.end_headers()
                    try:self.wfile.write(data)
                    except (BrokenPipeError,ConnectionResetError,ConnectionAbortedError):pass
                finally:c.close()
        self.server=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler);self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start();self.uri=f'http://127.0.0.1:{self.server.server_port}/api/v1/gateway/'
    def close(self):self.release.set();self.server.shutdown();self.server.server_close();self.thread.join(timeout=3)
    def replayHeld(self):
        path,body,headers=self.held;c=http.client.HTTPConnection(self.upstream.hostname,self.upstream.port,timeout=5)
        try:
            c.request('POST',path,body=body,headers=headers);response=c.getresponse();value=json.loads(response.read(65537));self.rows.append(dict(method='POST',path=path,status=response.status,diagnosticReplay=True))
            return response.status,value.get('error',{}).get('code')
        finally:c.close()


def scenario(mode,parent,artifact,plugin,java,node,browser,paper,waiting=None):
    folder=parent/mode;plugins=folder/'plugins';plugins.mkdir(parents=True)
    external_waiting=mode!='limbo-initial-positive'
    shutil.copy2(plugin,plugins/plugin.name)
    if not external_waiting:
        require(digest(LIMBO)=='1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18','Unsupported Limbo')
        shutil.copy2(LIMBO,plugins/LIMBO.name)
    (plugins/'bStats').mkdir();(plugins/'bStats/config.txt').write_text('enabled=false\nserverUuid='+str(uuid.uuid4())+'\n')
    if not external_waiting:
        (plugins/'limboapi').mkdir();(plugins/'limboapi/config.yml').write_text("main:\n  check-for-updates: false\n  prepare-min-version: '1_18_2'\n  prepare-max-version: '1_18_2'\n")
    port=free_port();relay=AdmissionRelay(mode);unavailable=free_port();target_port=unavailable if mode=='backend-unavailable' else paper.port
    (folder/'forwarding.secret').write_text(paper.secret)
    waiting_entry=f'waiting = "127.0.0.1:{waiting.port}"\n' if external_waiting else ''
    waiting_setting='waiting-server=waiting\n' if external_waiting else ''
    (folder/'velocity.toml').write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{port}"
online-mode = true
force-key-authentication = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
game = "127.0.0.1:{target_port}"
{waiting_entry}try = ["game"]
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
    config=plugins/'lasvcplugin';config.mkdir();(config/'journal').mkdir()
    (config/'gateway.properties').write_text(f'''format=1
provider=velocity-native-cutover-snapshot16
login-ingress=direct
backend-uri={relay.uri}
confirmation-origin={os.environ['LASLOG_W09_CONFIRMATION_ORIGIN']}
allow-loopback-http=true
credential-environment=LASLOG_W09_GATEWAY_CREDENTIAL
{waiting_setting}http-timeout=PT1.2S
service-timeout=PT1.5S
transfer-timeout=PT10S
maximum-waiting=PT30S
maximum-connections=16
service-threads=2
service-queue=32
confirmation-interval=PT0.1S
endpoint-interval=PT0.1S
execution-wait=PT0.5S
execution-interval=PT0.03S
execution-timeout=PT4S
execution-batch=16
journal-directory=journal
journal-maximum-records=64
journal-maximum-bytes=65536
journal-retention=PT12H
journal-interval=PT0.1S
journal-request-timeout=PT1.2S
journal-batch=8
''')
    argv=[str(java/'bin/java.exe'),'-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Dlas.w08.native=true','-Dlas.w08.native.lifecycle=true','-Dlas.w08.consumer.owner=lasvcplugin','-Dlas.w08.delivery.timeoutMs=2000','-Xms128m','-Xmx384m','-jar',str(artifact)]
    process=subprocess.Popen(argv,cwd=folder,env=dict(os.environ,LASLOG_W09_BACKEND_URI=relay.uri),stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf-8',errors='replace')
    aliases=dict(zip(CONFIGURED_MODES,('Positive','LimboEnd','Denied','ActiveEnd','FailBack','EndpointLive','EndpointHeld')))
    rows=[];errors=[];started=threading.Event();checks={};client=None;problem=None;name='W09B'+aliases[mode]
    def capture():
        with (folder/'proxy-output.log').open('w',encoding='utf-8') as log:
            for line in process.stdout:
                log.write(line);log.flush()
                if 'Done (' in line:started.set()
                if 'ERROR' in line or 'Exception while' in line:errors.append(line.rstrip())
                for prefix in ('LASLOG_GATEWAY ','W08_DELIVERY ','W08_GUARD '):
                    if prefix+'{' in line:
                        row=json.loads(line.split(prefix,1)[1])
                        rows.append(row)
    reader=threading.Thread(target=capture,daemon=True);reader.start()
    def matching(kind,**fields):return [row for row in rows if row['kind']==kind and all(row.get(key)==value for key,value in fields.items())]
    def wait(predicate,label,seconds=8):
        until=time.monotonic()+seconds
        while not predicate():
            require(process.poll() is None and time.monotonic()<until,'Missing transfer condition: '+label);time.sleep(.01)
    try:
        require(started.wait(45),'Proxy startup');browser.call('reset',target=os.environ['LASLOG_W09_TARGET_ID']);browser.call('revoke',target=os.environ['LASLOG_W09_TARGET_ID'])
        wait(lambda:any(row.get('gameEndpointDiscovered') is True for row in relay.rows),'automatic endpoint discovery')
        browser.call('bind-endpoint',target=os.environ['LASLOG_W09_TARGET_ID'],name='game')
        checks['automaticVelocityEndpointDiscovery']=True
        checks['noManualTargetUuidConfiguration']='target.game=' not in (config/'gateway.properties').read_text()
        checks['waitingNotDiscoveredAsGameplay']=not any(row.get('waitingEndpointDiscovered') for row in relay.rows)
        if mode!='denied':browser.call('grant',target=os.environ['LASLOG_W09_TARGET_ID'])
        client=PaperClient(port,name,node);wait(lambda:bool(client.links),'native click link');browser.call('open',url=client.links[-1]);browser.call('inspect',name=name)
        checks['noBackendBeforeAdmission']=not matching('BACKEND_ARRIVED') and not client.paper_ready
        if external_waiting:
            checks['externalWaitingArrivedBeforeChallenge']=bool(matching('WAITING_BACKEND_ARRIVED',target='waiting'))
            checks['externalWaitingWithoutLimbo']=not (plugins/LIMBO.name).exists()
        browser.call('confirm');wait(lambda:client.confirmed,'current confirmation')
        if external_waiting:
            checks['confirmationDidNotStartGameplay']=not matching('TARGET_PERMIT_CLAIMED') and not client.paper_ready
            client.chat('/server game')
        if mode in ('positive','limbo-initial-positive','revoked-active','endpoint-unbound-active'):
            wait(lambda:client.paper_ready and bool(matching('DIRECT_ADMISSION_RESULT',disposition='CONNECTED')),'Paper ready and committed native result',15)
            expected=str(uuid.UUID(bytes=hashlib.md5(('OfflinePlayer:'+name).encode()).digest(),version=3))
            checks['realPaperJoinWithForwardedIdentity']=any('W08_PAPER_JOIN name='+name+' uuid='+expected+' ' in line for line in paper.process.lines)
            checks['exactNativeTargetArrived']=bool(matching('BACKEND_ARRIVED',target='game')) and bool(matching('TARGET_PERMIT_CLAIMED',target='game'))
            checks['clientReceivedPaperAndAcknowledgedTeleport']=client.paper_ready and client.teleports>0
            if mode=='revoked-active':
                browser.call('revoke',target=os.environ['LASLOG_W09_TARGET_ID']);wait(lambda:client.closed and bool(matching('NATIVE_END_ACKNOWLEDGED')),'actual active gameplay physical close')
                wait(lambda:bool(matching('EXECUTION_ACKNOWLEDGED',outcome='PHYSICAL_CLOSED')),'physical execution ACK after close')
                checks['activeGameplayPhysicallyClosedBeforeExecutionAck']=client.closed and bool(matching('PHYSICAL_CLOSED')) and bool(matching('EXECUTION_ACKNOWLEDGED',outcome='PHYSICAL_CLOSED'))
            if mode=='endpoint-unbound-active':
                browser.call('unbind-endpoint',target=os.environ['LASLOG_W09_TARGET_ID'],name='game')
                wait(lambda:client.closed and bool(matching('EXECUTION_ACKNOWLEDGED',outcome='PHYSICAL_CLOSED')),'endpoint unbind physically closes old active arrival')
                checks['endpointUnbindPhysicallyClosedOldArrival']=bool(matching('PHYSICAL_CLOSED')) and client.closed
        elif mode=='endpoint-unbound-held':
            require(relay.entered.wait(5),'held endpoint ALLOW');browser.call('unbind-endpoint',target=os.environ['LASLOG_W09_TARGET_ID'],name='game')
            status,code=relay.replayHeld();require(status==404,'Unbound endpoint must reject original admission')
            wait(lambda:bool(matching('EXECUTION_ACKNOWLEDGED',outcome='FENCED')),'held endpoint fenced before ALLOW release')
            relay.release.set();wait(lambda:bool(matching('DIRECT_ADMISSION_RESULT',disposition='STALE',reason='EXECUTION_FENCED')),'late endpoint ALLOW refused')
            checks['endpointUnbindRejectsReplayAndLateAllow']=status==404 and not matching('TARGET_PERMIT_CLAIMED') and not matching('BACKEND_ARRIVED') and not client.paper_ready and not client.closed
        elif mode=='backend-unavailable':
            wait(lambda:bool(matching('DIRECT_ADMISSION_RESULT',disposition='TRANSFER_FAILED')),'unreachable gameplay result while waiting')
            checks['gameplayFailurePreservesExternalWaiting']=not client.closed and not matching('BACKEND_ARRIVED') and not client.paper_ready
        else:
            wait(lambda:bool(matching('DIRECT_ADMISSION_RESULT',disposition='DENIED',reason='WHITELIST_REQUIRED')),'current target refusal');checks['deniedNeverArrived']=not matching('BACKEND_ARRIVED') and not client.paper_ready and not client.closed
        checks['realAdmissionResult']=any(row['path'].endswith('/admissions') and row['status']==200 and row.get('decision')==('DENY' if mode=='denied' else 'ALLOW') for row in relay.rows)
        if client:client.close()
        wait(lambda:bool(matching('NATIVE_END_ACKNOWLEDGED')),'terminal native receipt')
    except Exception as failure:problem=dict(type=type(failure).__name__,message=str(failure))
    finally:
        relay.release.set()
        if client:client.close()
        if process.poll() is None:
            try:process.stdin.write('shutdown\n');process.stdin.flush();process.wait(timeout=20)
            except (subprocess.TimeoutExpired,BrokenPipeError):subprocess.run(['taskkill','/PID',str(process.pid),'/T','/F'],capture_output=True);process.wait(timeout=5)
        reader.join(timeout=5);relay.close()
    summary=next(iter(matching('SHUTDOWN_DELIVERY')),{})
    checks.update(nativeDeliveryHealthyDrained=summary.get('healthy') is True and summary.get('drained') is True and summary.get('pending')==0,
        noNativeFactLoss=summary.get('produced',-1)==summary.get('delivered')==summary.get('requiredAcknowledged') and summary.get('failed')==summary.get('dropped')==0,
        noFalseEndAck=not matching('NATIVE_END_UNCONFIRMED') and not matching('NATIVE_FACT_END_UNCONFIRMED'),ownProcessesStopped=process.returncode==0 and not reader.is_alive() and (client is None or (not client.thread.is_alive() and client.failure is None)))
    if mode!='backend-unavailable':checks['noProxyErrors']=not errors
    if mode not in ('positive','limbo-initial-positive','revoked-active','endpoint-unbound-active'):checks['noPaperJoinForRejectedOrAbandonedFlow']=not any('W08_PAPER_JOIN name='+name+' ' in line for line in paper.process.lines)
    if mode=='backend-unavailable':checks['onlyExpectedBackendConnectionRefusal']=bool(errors) and all('unable to connect to server game' in line for line in errors)
    checks['normalConfiguredEntryLoaded']=any(row['kind']=='PRE' for row in rows) and plugin.name.endswith('-native-cutover-all.jar')
    checks['noFixtureBootstrapFlags']=not any(arg.startswith(('-Dlas.w09.', '-Dlas.w08.login.fixture', '-Dmojang.sessionserver')) for arg in argv)
    checks['singleCurrentAdmission']=len([row for row in relay.rows if row['path'].endswith('/admissions') and not row.get('diagnosticReplay')])==1
    report=dict(mode=mode,passed=problem is None and all(checks.values()),failure=problem,checks=checks,observations=rows,httpOperations=relay.rows,handles=[row['handle'] for row in matching('PRE')],proxyErrors=errors)
    path=folder/'evidence.json';path.write_text(json.dumps(report,indent=2)+'\n');print(json.dumps(dict(mode=mode,passed=report['passed'],report=str(path),failure=problem)),flush=True)
    require(report['passed'],'Real transfer failed: '+str(path));return report


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--java-home',type=pathlib.Path,required=True);parser.add_argument('--node',type=pathlib.Path,required=True);parser.add_argument('--mode',default='all');parser.add_argument('--matrix',default='configured');args=parser.parse_args()
    if args.matrix!='configured':
        baseline='the preserved plugin-offline-native checkout specified in the T17 handoff' if args.matrix=='offline' else 'LASVCPlugin baseline 6d575d8b45564e294627aeefefb7bab493aafab0'
        parser.error(f'{args.matrix!r} is not the native cutover matrix; use {baseline} for the historical reproduction')
    if args.mode not in ('all',)+CONFIGURED_MODES:parser.error('Configured modes: '+', '.join(CONFIGURED_MODES))
    require(digest(NATIVE_ARTIFACT)==NATIVE_SHA,'Native cutover proxy digest differs')
    artifact,provenance=NATIVE_ARTIFACT,json.loads((NATIVE_ARTIFACT.parent/'manifest.json').read_text(encoding='utf-8'))
    parent=ROOT/'build/w09-login'/('paper-transfer-'+str(uuid.uuid4()));parent.mkdir(parents=True)
    plugin=ROOT/'build/libs/LASVCPlugin-1.0-SNAPSHOT-native-cutover-all.jar';require(plugin.is_file(),'Build nativeProviderPJar first')
    paper=Paper(parent,args.java_home);browser=None;clean=False;waiting=None
    try:
        modes=[mode for mode in CONFIGURED_MODES if args.mode in ('all',mode)]
        if any(mode!='limbo-initial-positive' for mode in modes):
            waiting=Paper(parent,args.java_home,folder='waiting-paper',secret=paper.secret,observe=False)
        browser=Browser(args.node);results=[scenario(mode,parent,artifact,plugin,args.java_home,args.node,browser,paper,waiting) for mode in modes]
    finally:
        try:browser_result=browser.close() if browser else None
        finally:
            try: waiting_clean=waiting is None or waiting.close()
            finally: clean=paper.close()
    require(waiting_clean,'Waiting Paper did not stop cleanly')
    require(clean,'Paper did not stop cleanly');require(not any('without matching challenge' in line for line in paper.process.lines),'Paper keepalive mismatch')
    require(not any(' ERROR' in line or 'Exception' in line for line in paper.process.lines),'Paper process error')
    sources=(pathlib.Path(__file__),pathlib.Path(__file__).with_name('transfer-client.cjs'),ADAPTER)
    sources+=tuple((ROOT/'src/main/kotlin/com/LZAlien/lASVCPlugin/gateway/runtime').glob('*.kt'))+(ROOT/'src/main/kotlin/com/LZAlien/lASVCPlugin/LASVCPlugin.kt',*tuple((ROOT/'src/nativeProviderP/java/com/LZAlien/lASVCPlugin/provider/velocityp').glob('*.java')))
    for source in sources:
        destination=parent/'sources'/source.relative_to(ROOT);destination.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(source,destination)
    value=dict(passed=True,results=results,browser=browser_result,paperSha256=PAPER_SHA,paperCleanShutdown=clean,paperKeepaliveMismatch=False,isolatedPluginSha256=digest(plugin),configuredEntry=True,provenance=provenance,supportedProductionCommitReady=False,scope='Native cutover: external or Limbo waiting, current HTTP/PG admission and physical arrival, fixture identity only')
    path=parent/'evidence.json';path.write_text(json.dumps(value,indent=2)+'\n');print('W09_TRANSFER_RESULT '+str(path),flush=True)
