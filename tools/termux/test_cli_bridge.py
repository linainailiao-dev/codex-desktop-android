import json
import os
from pathlib import Path
import socket
import struct
import subprocess
import sys
import threading
import unittest
import uuid

import cli_bridge


class DesktopPathsTest(unittest.TestCase):
    def test_desktop_worker_cwd_and_bound_tmp_are_physical_but_projects_are_unchanged(self):
        env = {'CODEX_TERMUX_GUEST_ROOT': '/data/app/files/debian',
               'CODEX_TERMUX_GUEST_TMP': '/data/app/cache/x11'}
        for before, after in (('/home/codex', '/data/app/files/debian/home/codex'),
                              ('/tmp/job', '/data/app/cache/x11/job'),
                              ('/sdcard/中文 空格', '/sdcard/中文 空格'),
                              ('/data/data/com.ai.ncode/files/projects', '/data/data/com.ai.ncode/files/projects')):
            self.assertEqual(after, cli_bridge.physical_cwd(before, env))
        self.assertEqual('/home/codex', cli_bridge.physical_cwd('/home/codex', {}))


@unittest.skipUnless(sys.platform in ('linux', 'android'), 'Android/Linux abstract Unix socket transport')
class TransportTest(unittest.TestCase):
    def test_binary_streams_stdin_eof_arguments_and_exit_status(self):
        name='codex-termux-test-'+uuid.uuid4().hex
        token='a'*64
        received={}
        errors=[]
        with socket.socket(socket.AF_UNIX,socket.SOCK_STREAM) as listener:
            listener.bind('\0'+name);listener.listen(1)

            def serve():
                try:
                    with listener.accept()[0] as peer:
                        size=struct.unpack('!I',cli_bridge.read_exact(peer,4))[0]
                        received.update(json.loads(cli_bridge.read_exact(peer,size)))
                        stdin=bytearray()
                        while True:
                            kind,length=struct.unpack('!BI',cli_bridge.read_exact(peer,5))
                            self.assertEqual(0,kind)
                            stdin.extend(cli_bridge.read_exact(peer,length))
                            if not length:break
                        received['stdin']=bytes(stdin)
                        # Deliberately fragment every header and payload into single bytes.
                        payload=b''
                        for kind,data in ((1,b'\0hello\xff'),(2,'错误信息\n'.encode()),(3,struct.pack('!i',7))):
                            payload+=struct.pack('!BI',kind,len(data))+data
                        for value in payload:peer.sendall(bytes([value]))
                except BaseException as error:errors.append(error)

            worker=threading.Thread(target=serve);worker.start()
            env={**os.environ,'CODEX_TERMUX_SOCKET':name,'CODEX_TERMUX_TOKEN':token}
            result=subprocess.run([sys.executable,str(Path(cli_bridge.__file__)),'app-server','中文 空格'],
                                  input='输入\n'.encode(),capture_output=True,env=env,timeout=10)
            worker.join(5)
            self.assertFalse(worker.is_alive())
            self.assertFalse(errors,errors)
        self.assertEqual(7,result.returncode,result.stderr)
        self.assertEqual(b'\0hello\xff',result.stdout)
        self.assertEqual('错误信息\n'.encode(),result.stderr)
        self.assertEqual(['app-server','中文 空格'],received['args'])
        self.assertEqual('输入\n'.encode(),received['stdin'])


if __name__=='__main__':unittest.main()
