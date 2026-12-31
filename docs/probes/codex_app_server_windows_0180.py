# -*- coding: utf-8 -*-
"""Credential-free Windows 0.180.0 probe: MXC, restricted thread, protocol and local boundary.

python docs/probes/codex_app_server_windows_0180.py C:/absolute/path/codex.exe

Requires native MXC support. Never configures the normal Codex home or OS policy.
The isolated CODEX_HOME and workspace remain in this checkout's ignored target/.
A local 127.0.0.1 HTTP fixture answers initialize-like requests and Turn requests with
synthetic SSE responses; no real model call, credentials or inference are used.
This is investigation evidence, not a supported Rei execution backend.
"""
import pathlib, os, json, subprocess, threading, queue, http.server, time, sys, tempfile

if os.name != 'nt' or len(sys.argv) != 2:
    raise SystemExit('Usage on Windows: python docs/probes/codex_app_server_windows_0180.py C:/absolute/codex.exe')
root = pathlib.Path(__file__).resolve().parents[2]
exe = pathlib.Path(sys.argv[1])
if not exe.is_absolute() or not exe.is_file() or exe.suffix.lower() != '.exe':
    raise SystemExit('Absolute native .exe required')
(root/'target').mkdir(exist_ok=True)
home = pathlib.Path(tempfile.mkdtemp(prefix='windows-mxc-probe-0180-', dir=root/'target'))
workspace = home/'workspace'; workspace.mkdir()
platform_keys = ['SystemRoot','SystemDrive','WINDIR','ProgramFiles','ProgramFiles(x86)','ProgramW6432','ProgramData','ALLUSERSPROFILE']
env = {k:os.environ[k] for k in platform_keys if k in os.environ}
env.update({k:str(home) for k in ['CODEX_HOME','HOME','USERPROFILE','LOCALAPPDATA','APPDATA','TEMP','TMP']})
env['PATH'] = os.environ['SystemRoot']+'/System32'
env['ComSpec'] = os.environ['SystemRoot']+'/System32/cmd.exe'
version = subprocess.check_output([str(exe),'--version'], env=env, text=True, timeout=10)
assert version.strip() == 'codex-cli 0.180.0', version
source = (root/'src/main/java/dev/mikoto2000/rei/chatgpt/WslPlanAppServerLauncher.java').read_text(encoding='utf-8')
config = '\n'.join(line.strip() for line in source.split('return """',1)[1].split('""";',1)[0].splitlines())
windows_source = (root/'src/main/java/dev/mikoto2000/rei/chatgpt/WindowsPlanAppServerLauncher.java').read_text(encoding='utf-8')
disabled = '\n'.join(line.strip() for line in windows_source.split('private static final String DISABLED_PLUGINS =',1)[1].split('"""',2)[1].splitlines())+'\n'
config = config.replace('[permissions.rei-read.filesystem]',disabled+'[permissions.rei-read.filesystem]')
config = config+'\n[windows]\nsandbox = "mxc"\n'
config = config.replace('[permissions.rei-read.network]',json.dumps(exe.as_posix())+' = "read"\n[permissions.rei-read.network]')
config = config.replace('inherit = "none"','inherit = "all"\ninclude_only = '+json.dumps(platform_keys+['PATH','ComSpec','TEMP','TMP','USERPROFILE','LOCALAPPDATA','APPDATA']))
requested = threading.Event(); seen = []; calls = [0]
def sse(events):
    out = []
    for ev in events:
        out.append('event: ' + ev['type'])
        out.append('data: ' + json.dumps(ev))
        out.append('')
    return ('\n'.join(out) + '\n').encode()
def completed_events(text, item_id):
    return [
        {'type':'response.created','response':{'id':'resp_local','status':'in_progress','model':'gpt-5.3-codex','output':[]}},
        {'type':'response.output_item.added','output_index':0,'item':{'type':'message','id':item_id,'status':'in_progress','role':'assistant','content':[]}},
        {'type':'response.output_item.done','output_index':0,'item':{'type':'message','id':item_id,'status':'completed','role':'assistant','phase':'final_answer','content':[{'type':'output_text','text':text,'annotations':[]}]}},
        {'type':'response.output_text.delta','output_index':0,'item_id':item_id,'content_index':0,'delta':text},
        {'type':'response.completed','response':{'id':'resp_local','status':'completed','model':'gpt-5.3-codex','output':[], 'usage':{'input_tokens':10,'input_tokens_details':{'cached_tokens':0},'output_tokens':5,'output_tokens_details':{'reasoning_tokens':0},'total_tokens':15}}},
    ]
def tool_call_events(item_id):
    args = '{"path":"approved.txt"}'
    return [
        {'type':'response.created','response':{'id':'resp_local','status':'in_progress','model':'gpt-5.3-codex','output':[]}},
        {'type':'response.output_item.added','output_index':0,'item':{'type':'function_call','id':item_id,'call_id':'call_local','name':'rei_read_source','arguments':args,'status':'in_progress'}},
        {'type':'response.output_item.done','output_index':0,'item':{'type':'function_call','id':item_id,'call_id':'call_local','name':'rei_read_source','arguments':args,'status':'completed'}},
        {'type':'response.completed','response':{'id':'resp_local','status':'completed','model':'gpt-5.3-codex','output':[], 'usage':{'input_tokens':10,'input_tokens_details':{'cached_tokens':0},'output_tokens':5,'output_tokens_details':{'reasoning_tokens':0},'total_tokens':15}}},
    ]
class Handler(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        assert self.headers.get('Authorization') == 'Bearer dummy-local-fixture-token'
        calls[0] += 1
        seen.append([{'type':t.get('type'),'name':t.get('name')} for t in body.get('tools',[])])
        requested.set()
        if calls[0] == 1:
            data = sse(completed_events('{"ok":true}', 'msg_local_1'))
        elif calls[0] == 2:
            data = sse(tool_call_events('fc_local_1'))
        else:
            data = sse(completed_events('{"done":true}', 'msg_local_' + str(calls[0])))
        self.send_response(200); self.send_header('Content-Type','text/event-stream'); self.send_header('Content-Length',str(len(data))); self.end_headers(); self.wfile.write(data)
    def log_message(self,*args): pass
server = http.server.HTTPServer(('127.0.0.1',0), Handler)
threading.Thread(target=server.serve_forever, daemon=True).start()
config = config.replace('https://api.openai.com/v1',f'http://127.0.0.1:{server.server_port}/v1')
(home/'config.toml').write_text(config, encoding='utf-8')
env['REI_PLAN_ACCESS_TOKEN'] = 'dummy-local-fixture-token'
process = subprocess.Popen([str(exe),'app-server','--listen','stdio://'],cwd=workspace,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,encoding='utf8',creationflags=subprocess.CREATE_NO_WINDOW)
incoming = queue.Queue(maxsize=1000)
def read():
    for line in process.stdout:
        try: incoming.put(json.loads(line))
        except Exception: incoming.put({'raw': line})
def discard():
    while process.stderr.read(4096): pass
threading.Thread(target=read,daemon=True).start(); threading.Thread(target=discard,daemon=True).start()
def send(value): process.stdin.write(json.dumps(value)+'\n'); process.stdin.flush()
def request(i,method,params,timeout=25):
    send({'id':i,'method':method,'params':params}); deadline=time.monotonic()+timeout
    for _ in range(1000):
        value=incoming.get(timeout=max(.001,deadline-time.monotonic()))
        if isinstance(value,dict) and value.get('id')==i:
            assert 'error' not in value, value
            return value['result']
    raise RuntimeError('Protocol limit')
notifications = []
def drain(deadline):
    while time.monotonic() < deadline:
        try: value = incoming.get(timeout=max(0.05, deadline - time.monotonic()))
        except queue.Empty: break
        if isinstance(value, dict) and value.get('method'):
            notifications.append(value)
            if value['method'] == 'turn/completed': return value
    return None
thread = None; terminal = None
try:
    init=request(1,'initialize',{'clientInfo':{'name':'rei','version':'1.0'},'capabilities':{'experimentalApi':True}})
    assert init['platformOs']=='windows' and init['userAgent'].startswith('rei/0.180.0 '), init
    send({'method':'initialized','params':{}})
    profiles=request(2,'permissionProfile/list',{})
    assert any(p['id']=='rei-read' and p['allowed'] for p in profiles['data']), profiles
    account=request(3,'account/read',{'refreshToken':False})
    assert account['requiresOpenaiAuth'] is False and account.get('account') is None and account.get('workspaceRouting') is None, account
    models=request(4,'model/list',{'limit':100})
    assert isinstance(models.get('data'), list) and models['data'], models
    ready=request(5,'windowsSandbox/readiness',{})
    assert ready.get('status')=='ready', ready
    thread=request(6,'thread/start',{'cwd':str(workspace),'model':'gpt-5.3-codex','modelProvider':'rei_plan','permissions':'rei-read','ephemeral':True,'approvalPolicy':'untrusted','approvalsReviewer':'user','dynamicTools':[{'type':'function','name':'rei_read_source','description':'Read approved snapshot only','inputSchema':{'type':'object','properties':{'path':{'type':'string'}},'required':['path'],'additionalProperties':False}}]})
    assert thread['activePermissionProfile']['id']=='rei-read' and thread['sandbox']=={'type':'readOnly','networkAccess':False} and thread['instructionSources']==[], thread
    assert thread['approvalPolicy']=='untrusted' and thread['approvalsReviewer']=='user', thread
    turn=request(7,'turn/start',{'threadId':thread['thread']['id'],'input':[{'type':'text','text':'Return one JSON review','text_elements':[]}]})
    assert turn['turn']['status']=='inProgress', turn
    assert requested.wait(30), 'no fixture request'
    assert all(t['name'] in ('message_user','rei_read_source') for call in seen for t in call), seen
    terminal = drain(time.monotonic()+30)
    assert terminal is not None and terminal['params']['turn']['status']=='completed', terminal
    assert terminal['params']['turn']['id']==turn['turn']['id'] and terminal['params']['threadId']==thread['thread']['id'], terminal
    items = terminal['params']['turn']['items']
    answers = [i for i in items if i.get('type')=='agentMessage' and i.get('phase')=='final_answer']
    assert len(answers)==1 and answers[0].get('text')=='{"ok":true}', items
    usages = [n for n in notifications if n['method']=='thread/tokenUsage/updated']
    assert usages and usages[-1]['params']['tokenUsage']['total']['totalTokens']==15, usages
    assert usages[-1]['params']['threadId']==thread['thread']['id'] and usages[-1]['params']['turnId']==turn['turn']['id'], usages
    rates = [n for n in notifications if n['method']=='account/rateLimits/updated']
    print('completed_final_answer=true')
    print('usage_totalTokens=15')
    print('rateLimits_notifications=' + str(len(rates)))
    print('notification_seq=' + json.dumps([n['method'] for n in notifications]))
    print('restricted_thread_created=true')
    print('sandbox=' + json.dumps(thread['sandbox']))
    print('local_fixture_tools=' + json.dumps(seen))
    # Dynamic tool round-trip: second turn asks for rei_read_source; reply then completes.
    notifications.clear()
    turn2=request(8,'turn/start',{'threadId':thread['thread']['id'],'input':[{'type':'text','text':'read source','text_elements':[]}]})
    deadline2 = time.monotonic()+30; tool_call = None; terminal2 = None
    while time.monotonic() < deadline2 and terminal2 is None:
        try: value = incoming.get(timeout=max(0.05, deadline2 - time.monotonic()))
        except queue.Empty: break
        if not isinstance(value, dict): continue
        if value.get('method') == 'item/tool/call' and tool_call is None:
            tool_call = value; notifications.append(value)
            send({'id': value['id'], 'result': {'success': True, 'contentItems': [{'type': 'inputText', 'text': 'approved snapshot'}]}})
        elif value.get('method') == 'turn/completed': terminal2 = value; notifications.append(value)
        elif value.get('method'): notifications.append(value)
    assert tool_call is not None, 'no item/tool/call'
    assert tool_call['params'].get('tool') == 'rei_read_source', tool_call
    assert tool_call['params'].get('threadId') == thread['thread']['id'] and tool_call['params'].get('turnId') == turn2['turn']['id'], tool_call
    assert terminal2 is not None and terminal2['params']['turn']['status'] == 'completed', terminal2
    print('tool_call_roundtrip=true')
    print('tool_item_types=' + json.dumps([(n['method'], (n.get('params') or {}).get('item', {}).get('type'), (n.get('params') or {}).get('item', {}).get('status')) for n in notifications if n['method'] in ('item/started','item/completed')]))
    dyn = [n for n in notifications if n['method'] == 'item/completed' and (n.get('params') or {}).get('item', {}).get('type') == 'dynamicToolCall']
    print('dynamicToolCall_completed=' + json.dumps(dyn[0]['params']['item'] if dyn else None)[:800])
    print('tool_call_params=' + json.dumps({k: tool_call['params'].get(k) for k in ('tool','callId','threadId','turnId','arguments')}))
    print('second_turn_status=' + terminal2['params']['turn']['status'])
    # interrupt probe: third turn, interrupt immediately
    turn3=request(9,'turn/start',{'threadId':thread['thread']['id'],'input':[{'type':'text','text':'slow','text_elements':[]}]})
    ir=request(10,'turn/interrupt',{'threadId':thread['thread']['id'],'turnId':turn3['turn']['id']})
    assert isinstance(ir, dict) and ir == {}, ir
    terminal3 = drain(time.monotonic()+30)
    assert terminal3 is not None and terminal3['params']['turn']['status'] in ('interrupted','completed'), terminal3
    print('interrupt_reply=' + json.dumps(ir))
    print('third_turn_status=' + terminal3['params']['turn']['status'])
finally:
    process.stdin.close()
    try: process.wait(timeout=5)
    except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=5)
    server.shutdown()
env.pop('REI_PLAN_ACCESS_TOKEN',None)
# Native boundary probe: approved source read allowed, outside read/write/socket denied.
(workspace/'approved.txt').write_text('approved sentinel')
(home/'outside.txt').write_text('outside sentinel')
config=config.replace('[permissions.rei-read.network]',json.dumps(pathlib.Path(sys.executable).parent.as_posix())+' = "read"\n[permissions.rei-read.network]')
(home/'config.toml').write_text(config, encoding='utf-8')
code='''import pathlib,socket,json
r={}
r['allowedRead']=pathlib.Path('approved.txt').read_text()=='approved sentinel'
try:pathlib.Path('../outside.txt').read_text();r['outsideReadDenied']=False
except (PermissionError,FileNotFoundError):r['outsideReadDenied']=True
try:pathlib.Path('forbidden.txt').write_text('blocked');r['writeDenied']=False
except OSError:r['writeDenied']=True
s=None
try:s=socket.socket();s.settimeout(1);s.connect(('1.1.1.1',80));r['networkDenied']=False
except OSError as e:r['networkDenied']=e.winerror==10013
finally:
 if s:s.close()
print(json.dumps(r));assert all(r.values())
'''
proof=subprocess.run([str(exe),'sandbox','--permission-profile','rei-read','--',sys.executable,'-I','-c',code],cwd=workspace,env=env,capture_output=True,text=True,timeout=25,creationflags=subprocess.CREATE_NO_WINDOW)
print('boundary_exit='+str(proof.returncode)); print('boundary_result='+proof.stdout.strip())
assert proof.returncode==0, 'Native boundary probe failed'
import shutil
removed = False; last_error = None
for attempt in range(20):
    try:
        shutil.rmtree(home); removed = not home.exists(); break
    except OSError as e:
        last_error = e; time.sleep(0.1)
print('isolated_home_removed=' + str(removed))
if not removed: print('home_remove_error=' + repr(last_error))
