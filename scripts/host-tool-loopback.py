"""Windows x64 Codex 0.162.1 experiment. Only synthetic Responses on IPv4 loopback."""
import hashlib
import http.server
import json
import os
from pathlib import Path
from queue import Queue, Empty
import subprocess
import sys
import tempfile
from threading import Thread
import time

binary = Path('target/codex.exe').resolve(strict=True)
if hashlib.sha256(binary.read_bytes()).hexdigest() != 'dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a':
    raise RuntimeError('unverified binary')
mode = sys.argv[1]
if mode not in ('reply','lost','stop','duplicate','invalid','eof') or not 0 < float(sys.argv[2]) <= 60:
    raise ValueError('unknown probe or wait')
calls = []
class Peer(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        assert self.path == '/v1/responses'
        body = self.rfile.read(int(self.headers['Content-Length']))
        data = json.loads(body)
        calls.append(data)
        n = len(calls)
        print('response', n, 'tools', [x.get('name',x['type']) for x in data['tools']], 'output', 'MASKED' in str(data['input']))
        self.send_response(200)
        self.send_header('Content-Type','text/event-stream')
        self.end_headers()
        def emit(kind, **kw):
            event = {'type':'response.'+kind, **kw}
            self.wfile.write(('event: response.'+kind+'\ndata: '+json.dumps(event)+'\n\n').encode())
            self.wfile.flush()
        resp = dict(id='resp_'+str(n),object='response',model='gpt-5.4')
        emit('created',response=dict(**resp,status='in_progress'))
        item = dict(type='function_call',id='fc_1',name='rei_read_source',call_id='call_1',arguments='{"sourceId":"source-1"}')
        if n==1 and mode=='invalid':
            item['arguments']='{"path":"other"}'
        if n>1:
            item = dict(type='message',id='msg_2',role='assistant',phase='final_answer',content=[dict(type='output_text',text='ok')])
        emit('output_item.added',output_index=0,item=item)
        emit('output_item.done',output_index=0,item=item)
        items=[item]
        if mode=='duplicate' and n==1:
            another=dict(item,id='fc_2')
            emit('output_item.added',output_index=1,item=another)
            emit('output_item.done',output_index=1,item=another)
            items.append(another)
        emit('completed',response=dict(**resp,status='completed',output=items,usage=dict(input_tokens=20,output_tokens=10,total_tokens=30)))

def run(server,home):
    env={k:os.environ[k] for k in ['SystemRoot','SystemDrive','WINDIR','ProgramFiles','ProgramFiles(x86)','ProgramW6432','ProgramData','ALLUSERSPROFILE','ComSpec'] if k in os.environ}
    env.update({k:str(home) for k in ['CODEX_HOME','HOME','USERPROFILE','APPDATA','LOCALAPPDATA','TEMP','TMP']})
    env.update(PATH=env['SystemRoot']+'\\System32', REI_PLAN_ACCESS_TOKEN='dummy-not-a-credential', HTTPS_PROXY='http://127.0.0.1:1',HTTP_PROXY='http://127.0.0.1:1',NO_PROXY='127.0.0.1')
    cfg=Path('src/main/java/dev/mikoto2000/rei/chatgpt/WslPlanAppServerLauncher.java').read_text(encoding='utf8').split('String configuration()')[1].split('"""')[1]
    assert cfg.count('https://api.openai.com/v1')==1
    cfg=cfg.replace('https://api.openai.com/v1','http://127.0.0.1:%s/v1'%server.server_port)
    cfg=cfg.replace('[permissions.rei-read.network]',json.dumps(binary.as_posix())+' = "read"\n[permissions.rei-read.network]')
    (home/'config.toml').write_text('check_for_update_on_startup = false\n'+cfg+'\n[windows]\nsandbox="mxc"\n[analytics]\nenabled=false\n',encoding='utf8')
    cwd=home/'empty'
    cwd.mkdir()
    assert b'0.162.1' in subprocess.check_output([binary,'--version'],env=env,cwd=cwd,timeout=10)
    q=Queue()
    with subprocess.Popen([binary,'app-server','--listen','stdio://'],cwd=cwd,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL) as proc:
        def read():
            for line in proc.stdout:
                q.put(json.loads(line))
            q.put(None)
        Thread(target=read,daemon=True).start()
        def send(**obj):
            proc.stdin.write((json.dumps(obj)+'\n').encode())
            proc.stdin.flush()
        def expect(predicate,limit=20):
            end=time.monotonic()+limit
            while True:
                msg=q.get(timeout=max(0,end-time.monotonic()))
                assert msg is not None
                method=msg.get('method')
                if method in ('item/tool/call','item/started','item/completed','turn/completed','thread/tokenUsage/updated','serverRequest/resolved','error') or 'error' in msg:
                    print(str(msg)[:680])
                if predicate(msg):
                    return msg
        def rpc(i,method,**params):
            send(id=i,method=method,params=params)
            return expect(lambda m:m.get('id')==i and not m.get('method'))['result']
        try:
            print(rpc(1,'initialize',clientInfo=dict(name='rei',version='1.0'),capabilities=dict(experimentalApi=True)))
            send(method='initialized',params={})
            tool=dict(type='function',name='rei_read_source',description='Read one untrusted fixed source',inputSchema=dict(type='object',properties=dict(sourceId=dict(type='string',enum=['source-1'])),required=['sourceId'],additionalProperties=False))
            result=rpc(3,'thread/start',cwd=str(cwd),model='gpt-5.4',modelProvider='rei_plan',permissions='rei-read',ephemeral=True,approvalPolicy='untrusted',approvalsReviewer='user',baseInstructions='Test',dynamicTools=[tool])
            thread=result['thread']['id']
            turn=rpc(4,'turn/start',threadId=thread,input=[dict(type='text',text='fixture',text_elements=[])])['turn']['id']
            msg=expect(lambda m:m.get('method')=='item/tool/call')
            assert msg['params']['threadId']==thread and msg['params']['turnId']==turn
            assert msg['params']['callId']=='call_1'
            t=time.monotonic()
            try:
                event=expect(lambda m:m.get('method') in ('turn/completed','serverRequest/resolved','item/tool/call'),float(sys.argv[2]))
                if mode!='duplicate' or event['method']!='item/tool/call':
                    raise AssertionError('response no longer owned')
                print('second request',event['id'],event['params']['callId'])
            except Empty:
                print('waiting',round(time.monotonic()-t,3),len(calls))
            assert len(calls)==1
            if mode=='eof':
                proc.stdin.close()
                try:
                    print('stdio exit',proc.wait(timeout=6))
                except subprocess.TimeoutExpired:
                    print('still running after EOF')
                    proc.kill()
                    proc.wait(timeout=5)
                assert len(calls)==1
                return
            if mode=='lost':
                proc.kill()
                proc.wait(timeout=8)
                return
            if mode in ('stop','invalid','duplicate'):
                send(id=5,method='turn/interrupt',params=dict(threadId=thread,turnId=turn))
            else:
                send(id=msg['id'],result=dict(success=True,contentItems=[dict(type='inputText',text='MASKED')]))
            done=expect(lambda m:m.get('method')=='turn/completed')
            assert done['params']['turn']['status']==('interrupted' if mode in ('stop','invalid','duplicate') else 'completed')
            assert len(calls)==(1 if mode in ('stop','invalid','duplicate') else 2)
            if mode=='reply':
                assert 'MASKED' in str(calls[1]['input'])
        finally:
            if proc.poll() is None:
                proc.stdin.close()
                try:
                    proc.wait(timeout=6)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=5)

with tempfile.TemporaryDirectory(dir=Path('target').resolve()) as directory, http.server.ThreadingHTTPServer(('127.0.0.1',0),Peer) as server:
    Thread(target=server.serve_forever,daemon=True).start()
    try:
        run(server,Path(directory))
    finally:
        server.shutdown()
print('PASS',mode,len(calls))
