"""Offline v2 smoke test. Supply a local Codex CLI and org.json jar, no account needed."""
import argparse
import gzip
import http.server
import json
from pathlib import Path
import subprocess
import tempfile
import threading

HERE = Path(__file__).resolve().parent
JAVA = HERE.parents[2] / 'android/app/src/main/java/com/ai/codex/nativechat'


class Fixture(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        if not self.path.endswith('/responses'):
            self.send_error(404)
            return
        raw = self.rfile.read(int(self.headers['Content-Length']))
        if self.headers.get('Content-Encoding') == 'gzip':
            raw = gzip.decompress(raw)
        request = json.loads(raw)
        self.server.calls.append(request)
        last = next(item for item in reversed(request['input']) if item.get('role') == 'user')
        stop = 'INTERRUPT_FIXTURE' in str(last)
        switch = 'MODE_SWITCH_FIXTURE' in str(last)
        approval = 'APPROVAL_FIXTURE' in str(last)
        write = 'WRITE_FIXTURE' in str(last)
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.end_headers()

        def event(name, **data):
            value = json.dumps(dict(type=name, **data), ensure_ascii=False)
            self.wfile.write(f'event: {name}\ndata: {value}\n\n'.encode())
            self.wfile.flush()

        text = '你好，原生 Codex！'
        response = dict(id='resp_fixture', model=request['model'], status='in_progress', output=[])
        message = dict(type='message', id='msg_fixture', role='assistant', status='in_progress', content=[])
        part = dict(type='output_text', text='', annotations=[])
        event('response.created', response=response)
        call_id = 'probe_write' if write else 'probe_switch' if switch else 'probe_approval'
        if (approval or write or switch) and not any(i.get('call_id') == call_id and i.get('type') == 'function_call_output'
                                         for i in request['input']):
            command = "printf 'native-codex-ok' > '原生测试.txt'" if write else 'printf approval_fixture'
            if switch:
                command = 'printf switch_fixture'
            args = dict(cmd=command, sandbox_permissions='require_escalated',
                        justification='Local confirmation test')
            call = dict(type='function_call', name='exec_command', namespace='functions',
                        id='fc_' + call_id, call_id=call_id, arguments=json.dumps(args))
            event('response.output_item.added', output_index=0, item=call)
            event('response.output_item.done', output_index=0, item=call)
            response.update(status='completed', output=[call])
            event('response.completed', response=response)
            return
        if switch:
            # A decline can reach the local model before turn/interrupt. Keep that request open.
            self.server.declined_before_stop += 1
            stop = True
        event('response.output_item.added', output_index=0, item=message)
        location = dict(item_id=message['id'], output_index=0, content_index=0)
        event('response.content_part.added', part=part, **location)
        if stop:
            for part in ['正在等待\n', '等待用户停止\n', '…\n']:
                event('response.output_text.delta', delta=part, **location)
            self.server.done.wait(35)
            return
        for chunk in ['你好，', '原生 ', 'Codex！']:
            event('response.output_text.delta', delta=chunk, **location)
        event('response.output_text.done', text=text, **location)
        message.update(status='completed', content=[dict(part, text=text)])
        event('response.output_item.done', output_index=0, item=message)
        response.update(status='completed', output=[message], usage=dict(input_tokens=10, output_tokens=3,
                        total_tokens=13, input_tokens_details=dict(cached_tokens=0),
                        output_tokens_details=dict(reasoning_tokens=0)))
        event('response.completed', response=response)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cli', type=Path, required=True)
    parser.add_argument('--json', type=Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='native-chat-') as name, \
            http.server.ThreadingHTTPServer(('127.0.0.1', 0), Fixture) as server:
        root = Path(name).resolve()
        home = root/'home/.codex'
        home.mkdir(parents=True)
        (root/'project').mkdir()
        (root/'tmp').mkdir()
        for directory in ['home/.codex', 'project', 'tmp']:
            (root/'auth-test'/directory).mkdir(parents=True)
        (home/'config.toml').write_text(f'''model = "gpt-6.1-sol"
model_provider = "fixture"
approval_policy = "on-request"
sandbox_mode = "workspace-write"
[model_providers.fixture]
name = "Loopback test fixture"
base_url = "http://127.0.0.1:{server.server_port}/v1"
wire_api = "responses"
requires_openai_auth = false
supports_websockets = false
''', encoding='utf-8')
        sources = [JAVA/(n + '.java') for n in ('transport/AppServer', 'transport/Protocol', 'timeline/Timeline', 'timeline/StreamingText', 'timeline/TimelineProjection', 'collections/VersionedList', 'session/TurnProgress', 'files/ChatImage', 'ChatSession', 'UserRequest',
                                               'ProjectCatalog', 'ChatSettings', 'CodexAccount', 'ChatAccess', 'ThreadHistory', 'AccountQuota', 'usage/Sub2Usage',
                                               'ChatWorkspace', 'files/ChatFiles', 'provider/ProviderProfiles', 'provider/Model', 'provider/ModelSelections', 'usage/TokenUsage', 'ComposerPrediction')]
        subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', args.json.resolve(), '-d', root,
                        *sources, HERE/'NativeChatProbe.java'], check=True)
        server.calls = []
        server.declined_before_stop = 0
        server.done = threading.Event()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            subprocess.run(['java', '-cp', f'{root}:{args.json.resolve()}',
                            'com.ai.codex.nativechat.NativeChatProbe', root, args.cli.absolute()],
                           cwd=root, check=True, timeout=105)
        finally:
            server.done.set()
            server.shutdown()
        assert (root/'project/原生测试.txt').read_bytes() == b'native-codex-ok'
        assert server.declined_before_stop in (0, 1)
        assert len(server.calls) == 8 + server.declined_before_stop, len(server.calls)
        for call in server.calls:
            developer = [m for m in call['input'] if m.get('role') == 'developer']
            assert 'codex_android_termux_environment' in str(developer)
            assert 'NATIVE_CUSTOM_PROMPT_FIXTURE' in str(developer)
            assert call.get('reasoning', {}).get('effort') == 'high'
        print('PASS  Termux context, custom instructions and reasoning on every local model request')


if __name__ == '__main__':
    main()
