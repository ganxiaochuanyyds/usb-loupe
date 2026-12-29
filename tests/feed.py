import tempfile,subprocess,socket,pathlib,json,sys
adb=['adb','-d','forward']
with tempfile.TemporaryDirectory() as folder:
 p=pathlib.Path(folder)/'qr.png'
 subprocess.run(['cua-driver','call','get_window_state',json.dumps(dict(pid=int(sys.argv[1]),window_id=int(sys.argv[2]),include_accessibility_tree=False,screenshot_format="png")),'--screenshot-out-file',str(p)],stdout=subprocess.DEVNULL,check=True)
 b=p.read_bytes()
 port=subprocess.check_output(adb+['tcp:0','localabstract:dev.cat.loupe.test'],text=True).strip()
 try:
  with socket.create_connection(('127.0.0.1',int(port))) as sock:sock.sendall(len(b).to_bytes(4,'big')+b)
 finally:subprocess.run(adb+['--remove','tcp:'+port])
