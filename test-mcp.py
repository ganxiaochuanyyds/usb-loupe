"""Exercise the configured ORCA entry without persisting frames."""
import json, pathlib, base64, subprocess, time, sys
cfg=pathlib.Path.home()/'Library/Application Support/Orca/mcp-servers/.orca/bot-tools.json'
s=next(v for v in json.loads(cfg.read_text())['servers'] if v['name']=='loupe')
p=subprocess.Popen([s['command'],*s['args']],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
def rpc(method,params={},notify=False):
    q=dict(jsonrpc='2.0',method=method,params=params)
    if not notify:q['id']=1
    p.stdin.write(json.dumps(q)+'\n');p.stdin.flush()
    if not notify:return json.loads(p.stdout.readline())['result']
def call(name,**kwargs):
    return rpc('tools/call',dict(name=name,arguments=kwargs))['content'][0]
try:
    print(rpc('initialize',dict(protocolVersion='2025-06-18',capabilities={},clientInfo=dict(name='local-test',version='1'))))
    rpc('notifications/initialized',notify=True)
    print([x['name'] for x in rpc('tools/list')['tools']])
    print(call('loupe_status'))
    if '--lenses' in sys.argv:
        for lens in ('main','macro','main','auto'):
            print(call('loupe_lens',lens=lens))
            time.sleep(4 if lens=='auto' else 1.3)
            status=json.loads(call('loupe_status')['text'])
            print(lens,status)
            assert status['autoMacro']==(lens=='auto')
            if lens!='auto': assert status['macroRequested']==(lens=='macro')
    if '--live' in sys.argv:
        data=base64.b64decode(call('loupe_frame')['data'])
        assert data.startswith(b'\xff\xd8') and data.endswith(b'\xff\xd9')
        print('JPEG length',len(data))
        print(call('loupe_focus',x=.32,y=.18))
        time.sleep(1)
        print(call('loupe_status'))
finally:
    p.stdin.close()
    assert p.wait(timeout=3)==0
