import subprocess,socket,tempfile
adb=['adb','-d','forward']
port=subprocess.check_output(adb+['tcp:0','localabstract:dev.cat.loupe.screencheck'],text=True).strip()
try:
 with tempfile.TemporaryDirectory() as root,socket.create_connection(('127.0.0.1',int(port))) as sock:
  ticket=sock.makefile('rb').readline()
  assert ticket.startswith(b'loupe:1:')
  subprocess.run(['target/release/examples/pattern',root],input=ticket,check=True)
finally:subprocess.run(adb+['--remove','tcp:'+port])
