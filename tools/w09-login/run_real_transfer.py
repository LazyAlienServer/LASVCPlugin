"""Real confirmed HTTP/PG admission -> exact native/Limbo -> pinned Paper arrival. Explicit fixture identity only."""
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
import struct
import subprocess
import threading
import time
import urllib.parse
import uuid
from datetime import datetime, timezone

from run_real_confirmation import Browser, Client, Relay
from run_real_login import ROOT, ADAPTER, SOURCE, LIMBO, CORE, compile_plugin, load, NativeTargetCounter, digest, free_port, require
from run_paper_gateway import ProcessLog
from run_paper_ref import PAPER_SHA, PLUGIN_PINS
from run_paper_ref import NODE_MODULES, npm_package_version
from run_native_lifecycle_i import packet, varint, text, number, exact

SOURCE_MODES=('ban-active','archive-active','demote-active','suspend-active','scope-active','link-active','visitor-active','sso-active')
MODES=('positive','denied','revoked-before-request','backend-unavailable','close-allow','expired-allow','superseded-allow','revoked-after-allow','revoked-active','lost-execution-ack')+SOURCE_MODES
EXPIRY_MODES=('entitlement-expiry','entitlement-overlap','visitor-expiry','visitor-overlap','expiry-outage','expiry-batch')
CONFIGURED_MODES=('positive','auto-positive','denied','revoked-active','backend-unavailable','endpoint-unbound-active','endpoint-unbound-held')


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
    def __init__(self,parent,java):
        self.folder=parent/'paper';plugins=self.folder/'plugins';plugins.mkdir(parents=True)
        artifact=ROOT/'build/w08-probe/paper-26.2-92.jar';require(digest(artifact)==PAPER_SHA,'Pinned Paper changed')
        for name in ('ViaVersion-5.11.1-SNAPSHOT.jar','ViaBackwards-5.11.1-SNAPSHOT.jar'):
            source=ROOT/'ref'/name;require(digest(source)==PLUGIN_PINS[name],'Pinned Via changed');shutil.copy2(source,plugins/name)
        observer=ROOT/'build/libs/LASVCPlugin-1.0-SNAPSHOT-w08-paper-probe.jar';require(observer.is_file(),'Build isolated Paper observer');shutil.copy2(observer,plugins/observer.name)
        # Reuse only downloaded server libraries/version bytes, never prior worlds/configs/player data.
        for candidate in sorted((ROOT/'build/w08-probe').glob('paper-gateway-*/paper')):
            if (candidate/'libraries').is_dir() and (candidate/'versions').is_dir():
                shutil.copytree(candidate/'libraries',self.folder/'libraries');shutil.copytree(candidate/'versions',self.folder/'versions')
                if (candidate/'cache').is_dir():shutil.copytree(candidate/'cache',self.folder/'cache')
                break
        self.port=free_port();self.secret=secrets.token_hex(32)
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
        try:self.process.await_line('Done (');self.process.await_line('W08_PAPER_PROBE_ENABLED')
        except BaseException:self.process.stop('stop');raise
    def close(self):return self.process.stop('stop')


class AdmissionRelay:
    def __init__(self,mode):
        upstream=urllib.parse.urlsplit(os.environ['LASLOG_W09_BACKEND_URI']);self.upstream=upstream;self.rows=[];self.connections={};self.entered=threading.Event();self.release=threading.Event();self.gated=False;self.held=None;self.terminal=threading.Event()
        relay=self;self.ack_lost=False;self.outage=False
        import http.server
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self,*_):pass
            def do_GET(self):self.forward()
            def do_POST(self):self.forward()
            def do_PUT(self):self.forward()
            def forward(self):
                size=int(self.headers.get('Content-Length',0));require(size<=32768,'Oversized gateway request');body=self.rfile.read(size);c=http.client.HTTPConnection(upstream.hostname,upstream.port,timeout=5)
                try:
                    if relay.outage:
                        relay.rows.append(dict(method=self.command,path=self.path,status=503,outage=True));self.send_response(503);self.send_header('Content-Type','application/json');self.end_headers();self.wfile.write(b'{"requestId":"fixture","error":{"code":"AUTHORIZATION_STATE_UNAVAILABLE"}}');return
                    c.request(self.command,self.path,body=body if size else None,headers={key:self.headers[key] for key in ('Authorization','Idempotency-Key','X-Operation-Id','Content-Type','Accept') if self.headers.get(key)})
                    response=c.getresponse();data=response.read(65537);require(len(data)<=65536,'Oversized backend response');value=json.loads(data).get('data',{})
                    if self.path.endswith('/connections') and response.status==201:relay.connections[value['nativeHandle']]=value['connectionId']
                    row=dict(method=self.command,path=self.path,status=response.status)
                    if self.path.endswith('/endpoints') and response.status==200:
                        row['gameEndpointDiscovered']=any(item.get('serverName')=='game' and item.get('present') is True for item in value.get('endpoints',[]))
                    if self.path.endswith('/admissions'):
                        expected={'transferId','transferSequence','targetServerName','endpointRevision'} if os.environ.get('LASLOG_W09_CONFIGURED_ENTRY')=='true' else {'transferId','transferSequence','targetServerId'}
                        require(set(json.loads(body))==expected,'Unexpected admission fields');row.update(decision=value.get('decision'),reason=value.get('reasonCode'))
                    if self.path.endswith('/ack') and '/execution-commands/' in self.path:row.update(outcome=value.get('outcome'),commandId=value.get('commandId'))
                    relay.rows.append(row)
                    if mode=='lost-execution-ack' and self.path.endswith('/ack') and response.status==200 and not relay.ack_lost:
                        relay.ack_lost=True;self.close_connection=True;return
                    if mode in ('close-allow','expired-allow','superseded-allow','revoked-after-allow','lost-execution-ack','endpoint-unbound-held') and value.get('decision')=='ALLOW' and not relay.gated:
                        relay.gated=True;relay.held=(self.path,body,{key:self.headers[key] for key in ('Authorization','Idempotency-Key','Content-Type','Accept') if self.headers.get(key)});relay.entered.set();relay.release.wait(8)
                    self.send_response(response.status);self.send_header('Content-Type',response.getheader('Content-Type','application/json'));self.send_header('Content-Length',str(len(data)));self.end_headers()
                    try:self.wfile.write(data)
                    except (BrokenPipeError,ConnectionResetError,ConnectionAbortedError):pass
                    if relay.gated and self.path.endswith('/admissions'):relay.terminal.set()
                finally:c.close()
        self.server=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler);self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start();self.uri=f'http://127.0.0.1:{self.server.server_port}/api/v1/gateway/'
    def close(self):self.release.set();self.server.shutdown();self.server.server_close();self.thread.join(timeout=3)
    def replayHeld(self):
        path,body,headers=self.held;c=http.client.HTTPConnection(self.upstream.hostname,self.upstream.port,timeout=5)
        try:
            c.request('POST',path,body=body,headers=headers);response=c.getresponse();value=json.loads(response.read(65537));self.rows.append(dict(method='POST',path=path,status=response.status,diagnosticReplay=True))
            return response.status,value.get('error',{}).get('code')
        finally:c.close()


def scenario(mode,parent,artifact,plugin,java,node,browser,paper):
    folder=parent/mode;plugins=folder/'plugins';plugins.mkdir(parents=True)
    for source in (plugin,LIMBO):shutil.copy2(source,plugins/source.name)
    (plugins/'bStats').mkdir();(plugins/'bStats/config.txt').write_text('enabled=false\nserverUuid='+str(uuid.uuid4())+'\n')
    (plugins/'limboapi').mkdir();(plugins/'limboapi/config.yml').write_text("main:\n  check-for-updates: false\n  prepare-min-version: '1_18_2'\n  prepare-max-version: '1_18_2'\n")
    port=free_port();relay=AdmissionRelay(mode);unavailable=free_port();target_port=unavailable if mode=='backend-unavailable' else paper.port
    (folder/'forwarding.secret').write_text(paper.secret)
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
    configured=os.environ.get('LASLOG_W09_CONFIGURED_ENTRY')=='true'
    if configured:
        config=plugins/'lasvcplugin';config.mkdir();(config/'journal').mkdir()
        (config/'gateway.properties').write_text(f'''format=1
provider=velocity-p-snapshot16
backend-uri={relay.uri}
confirmation-origin={os.environ['LASLOG_W09_CONFIRMATION_ORIGIN']}
allow-loopback-http=true
credential-environment=LASLOG_W09_GATEWAY_CREDENTIAL
initial-target=game
auto-enter={'true' if mode=='auto-positive' else 'false'}
http-timeout=PT1.2S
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
    fixture_flags=[] if configured else ['-Dlas.w09.login.fixture=true','-Dlas.w09.binding=true','-Dlas.w09.execution=true','-Dlas.w09.mode='+mode]
    process=subprocess.Popen([str(java/'bin/java.exe'),'-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Dlas.w08.native=true','-Dlas.w08.native.lifecycle=true','-Dlas.w08.consumer.owner='+('lasvcplugin' if configured else 'las-w09-login-b'),'-Dlas.w08.delivery.timeoutMs=2000',*fixture_flags,'-Xms128m','-Xmx384m','-jar',str(artifact)],cwd=folder,env=dict(os.environ,LASLOG_W09_BACKEND_URI=relay.uri,LASLOG_W09_TRANSFER_TIMEOUT='PT10S'),stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf-8',errors='replace')
    rows=[];errors=[];started=threading.Event();checks={};client=None;problem=None;name='W09B'+({'positive':'Positive','denied':'Denied','revoked-before-request':'Revoked','backend-unavailable':'FailBack','close-allow':'CloseAllow','expired-allow':'OldAllow','superseded-allow':'Superseded','revoked-after-allow':'RevokedLate','revoked-active':'ActiveEnd','lost-execution-ack':'LostExecAck','entitlement-expiry':'ExpiryOne','entitlement-overlap':'ExpiryUnion','visitor-expiry':'VisitExpiry','visitor-overlap':'VisitUnion','expiry-outage':'ExpiryOff','expiry-batch':'ExpiryBatch','endpoint-unbound-active':'EndpointLive','endpoint-unbound-held':'EndpointHeld'}.get(mode) or mode.split('-')[0].title()+'End')
    known_gap=None
    expiry_observations={}
    def capture():
        with (folder/'proxy-output.log').open('w',encoding='utf-8') as log:
            for line in process.stdout:
                log.write(line);log.flush()
                if 'Done (' in line:started.set()
                if 'ERROR' in line or 'Exception while' in line:errors.append(line.rstrip())
                for prefix in ('W09_B ','LASLOG_GATEWAY ','W08_DELIVERY ','W08_GUARD '):
                    if prefix+'{' in line:
                        row=json.loads(line.split(prefix,1)[1])
                        if mode in EXPIRY_MODES:row['observedAt']=datetime.now(timezone.utc).isoformat()
                        rows.append(row)
    reader=threading.Thread(target=capture,daemon=True);reader.start()
    def matching(kind,**fields):return [row for row in rows if row['kind']==kind and all(row.get(key)==value for key,value in fields.items())]
    def wait(predicate,label,seconds=8):
        until=time.monotonic()+seconds
        while not predicate():
            require(process.poll() is None and time.monotonic()<until,'Missing transfer condition: '+label);time.sleep(.01)
    try:
        require(started.wait(45),'Proxy startup');browser.call('reset',target=os.environ['LASLOG_W09_TARGET_ID']);browser.call('revoke',target=os.environ['LASLOG_W09_TARGET_ID'])
        if configured:
            wait(lambda:any(row.get('gameEndpointDiscovered') is True for row in relay.rows),'automatic endpoint discovery')
            browser.call('bind-endpoint',target=os.environ['LASLOG_W09_TARGET_ID'],name='game')
            checks['automaticVelocityEndpointDiscovery']=True
            checks['noManualTargetUuidConfiguration']='target.game=' not in (config/'gateway.properties').read_text()
        if mode=='visitor-active':browser.call('visitor',target=os.environ['LASLOG_W09_TARGET_ID'])
        if mode!='denied' and mode not in EXPIRY_MODES:browser.call('grant',target=os.environ['LASLOG_W09_TARGET_ID'])
        client=PaperClient(port,name,node);wait(lambda:bool(client.links),'native click link');browser.call('open',url=client.links[-1]);browser.call('inspect',name=name)
        checks['noBackendBeforeAdmission']=not matching('BACKEND_ARRIVED') and not client.paper_ready
        browser.call('confirm');wait(lambda:client.confirmed,'current confirmation')
        if mode in EXPIRY_MODES:
            handle=matching('PRE')[0]['handle'];connection=relay.connections[handle]
            expiry_observations['plan']=browser.call('arm-expiry',connection=connection,target=os.environ['LASLOG_W09_TARGET_ID'],mode=mode)['plan']
        if mode=='revoked-before-request':browser.call('revoke',target=os.environ['LASLOG_W09_TARGET_ID'])
        if mode!='auto-positive':client.chat('/laslog enter game' if configured else '/laslog-enter game')
        if mode in ('positive','auto-positive','revoked-active','endpoint-unbound-active')+SOURCE_MODES+EXPIRY_MODES:
            wait(lambda:client.paper_ready and bool(matching('DIRECT_ADMISSION_RESULT',disposition='CONNECTED')),'Paper ready and committed native result',15)
            expected=str(uuid.UUID(bytes=hashlib.md5(('OfflinePlayer:'+name).encode()).digest(),version=3))
            checks['realPaperJoinWithForwardedIdentity']=any('W08_PAPER_JOIN name='+name+' uuid='+expected+' ' in line for line in paper.process.lines)
            checks['exactNativeTargetArrived']=bool(matching('BACKEND_ARRIVED',**dict(target='game',**({} if configured else {'uuid':expected})))) and bool(matching('TARGET_PERMIT_CLAIMED',target='game'))
            checks['clientReceivedPaperAndAcknowledgedTeleport']=client.paper_ready and client.teleports>0
            if mode in EXPIRY_MODES:
                plan=expiry_observations['plan'];first=datetime.fromisoformat(plan['firstDeadline'].replace('Z','+00:00'));last=datetime.fromisoformat(plan['lastDeadline'].replace('Z','+00:00'))
                checks['actualGameplayBeforeNaturalDeadline']=datetime.now(timezone.utc)<first and not client.closed
                def expiry_state():return browser.call('expiry-state',connection=connection)['state']
                if mode.endswith('overlap'):
                    def first_source_expired():
                        state=expiry_state();return 'EXPIRED' in (state['assignmentStates'] if mode.startswith('visitor') else state['entitlementStates'])
                    wait(first_source_expired,'first natural source expired without manual revoke',max(0,(first-datetime.now(timezone.utc)).total_seconds())+5)
                    state=expiry_state();expiry_observations['afterFirstSource']=state
                    checks['remainingIndependentSupportPreservesGameplay']=not client.closed and state['commands']==0 and datetime.now(timezone.utc)<last
                    if mode.startswith('visitor'):checks['visitorEntitlementRetainedWhileQualificationOverlaps']=state['entitlementStates']==['ACTIVE']
                if mode=='expiry-outage':
                    relay.outage=True;wait(lambda:all(value=='EXPIRED' for value in expiry_state()['entitlementStates']),'backend expiry during proxy outage',max(0,(first-datetime.now(timezone.utc)).total_seconds())+5)
                    state=expiry_state();expiry_observations['duringOutage']=state
                    checks['outageKeepsEstablishedGameplayAndPendingExpiry']=not client.closed and client.paper_ready and state['pending']>0 and state['physicalClosed'] is False
                    relay.outage=False
                wait(lambda:client.closed and bool(matching('EXECUTION_ACKNOWLEDGED',outcome='PHYSICAL_CLOSED')),'scheduled natural expiry physically closed and acknowledged',15)
                if mode=='expiry-batch':wait(lambda:all(value=='EXPIRED' for value in expiry_state()['entitlementStates']),'remaining stored-expired sources drain on later bounded ticks')
                state=expiry_state();expiry_observations['afterPhysicalExecution']=state
                expiry_observations['observedSecondsAfterLastDeadline']=(datetime.now(timezone.utc)-last).total_seconds()
                physical=matching('PHYSICAL_CLOSED',handle=handle)
                checks['naturalDeadlineNotEarly']=bool(physical) and datetime.fromisoformat(physical[0]['observedAt'])>=last
                expiry_observations['physicalCloseObservedSecondsAfterLastDeadline']=(datetime.fromisoformat(physical[0]['observedAt'])-last).total_seconds() if physical else None
                checks['scheduledExpirySettledWithoutNewAdmission']=state['pending']==0 and state['physicalClosed'] is True and len([row for row in relay.rows if row['path'].endswith('/admissions')])==1
                checks['dependentSourcesActuallyTerminal']=all(value==('VISITOR_ACCESS_ENDED' if mode.startswith('visitor') else 'EXPIRED') for value in state['entitlementStates'])
                if mode=='expiry-batch':checks['backlogExceedingOneRowBatchEventuallyDrained']=len(state['entitlementStates'])==6 and all(value=='EXPIRED' for value in state['entitlementStates'])
            if mode=='revoked-active' or mode in SOURCE_MODES:
                reduction='revoke' if mode=='revoked-active' else 'visitor-end' if mode=='visitor-active' else mode.split('-')[0]
                browser.call(reduction,target=os.environ['LASLOG_W09_TARGET_ID']);wait(lambda:client.closed and bool(matching('NATIVE_END_ACKNOWLEDGED')),'actual active gameplay physical close')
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
        elif mode=='close-allow':
            require(relay.entered.wait(5),'held ALLOW');client.close();wait(lambda:bool(matching('NATIVE_END_ACKNOWLEDGED')),'close fence');relay.release.set();checks['closedAllowCannotArrive']=not matching('BACKEND_ARRIVED')
        elif mode=='expired-allow':
            require(relay.entered.wait(5),'held ALLOW');time.sleep(2.05);relay.release.set();wait(lambda:bool(matching('DIRECT_ADMISSION_RESULT',disposition='UNAVAILABLE')),'expired decision refusal');require(relay.terminal.wait(5),'held response release');checks['expiredAllowCannotArrive']=not matching('BACKEND_ARRIVED')
        elif mode=='superseded-allow':
            require(relay.entered.wait(5),'held ALLOW');client.chat('/laslog-enter unknown');wait(lambda:bool(matching('UNKNOWN_TARGET_RESULT',reason='SERVER_NOT_MANAGED')),'new target supersedes old intent');relay.release.set()
            wait(lambda:bool(matching('DIRECT_ADMISSION_RESULT',disposition='STALE')),'superseded allow ignored');checks['supersededAllowCannotArrive']=not matching('BACKEND_ARRIVED') and not matching('TARGET_PERMIT_CLAIMED')
        elif mode in ('revoked-after-allow','lost-execution-ack'):
            require(relay.entered.wait(5),'held ALLOW');browser.call('revoke',target=os.environ['LASLOG_W09_TARGET_ID']);status,code=relay.replayHeld();require(status==409 and code=='ADMISSION_NO_LONGER_VALID','Backend must reject revoked exact replay before delivery')
            wait(lambda:bool(matching('EXECUTION_ACKNOWLEDGED',outcome='FENCED')),'durable floor acknowledged before held ALLOW delivery')
            relay.release.set();wait(lambda:bool(matching('DIRECT_ADMISSION_RESULT',disposition='STALE',reason='EXECUTION_FENCED')),'old delivered ALLOW blocked on exact owner')
            checks['backendRevocationCommittedBeforeOldReply']=status==409 and code=='ADMISSION_NO_LONGER_VALID'
            checks['lateOldAllowCannotClaimOrReachPaper']=not matching('TARGET_PERMIT_CLAIMED') and not matching('BACKEND_ARRIVED') and not client.paper_ready and not client.closed
            if mode=='lost-execution-ack':
                acks=[row for row in relay.rows if row['path'].endswith('/ack') and '/execution-commands/' in row['path'] and row['status']==200]
                checks['lostAckReplayedSameImmutableReceipt']=relay.ack_lost and len(acks)>=2 and len({row['commandId'] for row in acks})==1 and bool(matching('EXECUTION_ACK_UNCONFIRMED'))
        elif mode=='backend-unavailable':
            # The original Limbo public disconnect(server) uses fireAndForget; an initial backend
            # failure has no previous real server to preserve and Velocity ends the channel.
            wait(lambda:bool(matching('DIRECT_ADMISSION_RESULT',disposition='UNCONFIRMED',reason='TRANSFER_COMMIT_UNCONFIRMED')) and client.closed,'initial failed backend terminates without false arrival')
            checks['failedInitialBackendEndsWithoutFalseArrival']=not matching('BACKEND_ARRIVED') and not client.paper_ready
        else:
            wait(lambda:bool(matching('DIRECT_ADMISSION_RESULT',disposition='DENIED',reason='WHITELIST_REQUIRED')),'current target refusal');checks['deniedNeverArrived']=not matching('BACKEND_ARRIVED') and not client.paper_ready and not client.closed
        checks['realAdmissionResult']=any(row['path'].endswith('/admissions') and row['status']==200 and row.get('decision')==('DENY' if mode in ('denied','revoked-before-request') else 'ALLOW') for row in relay.rows)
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
    if mode not in ('positive','auto-positive','revoked-active','endpoint-unbound-active')+SOURCE_MODES+EXPIRY_MODES:checks['noPaperJoinForRejectedOrAbandonedFlow']=not any('W08_PAPER_JOIN name='+name+' ' in line for line in paper.process.lines)
    if mode=='backend-unavailable':checks['onlyExpectedBackendConnectionRefusal']=bool(errors) and all('unable to connect to server game' in line for line in errors)
    if configured:
        checks['normalConfiguredEntryLoaded']=any(row['kind']=='PRE' for row in rows) and plugin.name.endswith('-native-p-all.jar')
        checks['singleCurrentAdmission']=len([row for row in relay.rows if row['path'].endswith('/admissions') and not row.get('diagnosticReplay')])==1
        checks['noFixtureBootstrapFlags']=not fixture_flags
    report=dict(mode=mode,passed=problem is None and all(checks.values()),failure=problem,checks=checks,observations=rows,httpOperations=relay.rows,handles=[row['handle'] for row in matching('PRE')],proxyErrors=errors,knownGap=known_gap,expiry=expiry_observations)
    path=folder/'evidence.json';path.write_text(json.dumps(report,indent=2)+'\n');print(json.dumps(dict(mode=mode,passed=report['passed'],report=str(path),failure=problem)),flush=True)
    require(report['passed'],'Real transfer failed: '+str(path));return report


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--java-home',type=pathlib.Path,required=True);parser.add_argument('--node',type=pathlib.Path,required=True);parser.add_argument('--mode',choices=('all',)+MODES+EXPIRY_MODES+CONFIGURED_MODES,default='all');parser.add_argument('--matrix',choices=('transfer','expiry','configured'),default='transfer');args=parser.parse_args()
    artifact,provenance=load(args.java_home);parent=ROOT/'build/w09-login'/('paper-transfer-'+str(uuid.uuid4()));parent.mkdir(parents=True)
    if args.matrix=='configured':
        plugin=ROOT/'build/libs/LASVCPlugin-1.0-SNAPSHOT-native-p-all.jar';require(plugin.is_file(),'Build nativeProviderPJar first');os.environ['LASLOG_W09_CONFIGURED_ENTRY']='true'
    else:plugin=compile_plugin(parent,artifact,args.java_home)
    paper=Paper(parent,args.java_home);browser=None;clean=False
    try:
        browser=Browser(args.node);results=[scenario(mode,parent,artifact,plugin,args.java_home,args.node,browser,paper) for mode in (EXPIRY_MODES if args.matrix=='expiry' else CONFIGURED_MODES if args.matrix=='configured' else MODES) if args.mode in ('all',mode)]
    finally:
        try:browser_result=browser.close() if browser else None
        finally:clean=paper.close()
    require(clean,'Paper did not stop cleanly');require(not any('without matching challenge' in line for line in paper.process.lines),'Paper keepalive mismatch')
    require(not any(' ERROR' in line or 'Exception' in line for line in paper.process.lines),'Paper process error')
    sources=(pathlib.Path(__file__),pathlib.Path(__file__).with_name('transfer-client.cjs'),ADAPTER)
    if args.matrix=='configured':sources+=tuple((ROOT/'src/main/kotlin/com/LZAlien/lASVCPlugin/gateway/runtime').glob('*.kt'))+(ROOT/'src/main/kotlin/com/LZAlien/lASVCPlugin/LASVCPlugin.kt',ROOT/'src/nativeProviderP/java/com/LZAlien/lASVCPlugin/provider/velocityp/VelocityPProvider.java')
    else:sources+=(SOURCE,)
    for source in sources:
        destination=parent/'sources'/source.relative_to(ROOT);destination.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(source,destination)
    value=dict(passed=True,results=results,browser=browser_result,paperSha256=PAPER_SHA,paperCleanShutdown=clean,paperKeepaliveMismatch=False,coreSha256=digest(CORE),isolatedPluginSha256=digest(plugin),configuredEntry=args.matrix=='configured',provenance=provenance,supportedProductionCommitReady=False,remoteRevocationEnforcedBeforeNativeCommit=True,scope='Durable HTTP/PG execution floor and physical native/Limbo/Paper termination; fixture SSO identity/entitlement; broader provider/restart/latestness release gates remain')
    path=parent/'evidence.json';path.write_text(json.dumps(value,indent=2)+'\n');print('W09_TRANSFER_RESULT '+str(path),flush=True)
