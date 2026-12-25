import importlib.util
import json
from pathlib import Path
import stat
import tempfile
import tomllib
import unittest
from unittest import mock

SPEC = importlib.util.spec_from_file_location('phone_profile', Path(__file__).with_name('codex_phone_profile.py'))
PROFILE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PROFILE)

MCP_SPEC = importlib.util.spec_from_file_location('install_phone_mcp', Path(__file__).with_name('install_phone_mcp.py'))
MCP = importlib.util.module_from_spec(MCP_SPEC)
with mock.patch.dict('sys.modules', {'codex_phone_profile': PROFILE}):
    MCP_SPEC.loader.exec_module(MCP)


class PhoneProfileTest(unittest.TestCase):
    def test_only_selected_native_phone_changes_configuration(self):
        for env in ({}, {'CODEX_PHONE_CLIENT_COMPAT': '1'}, {'CODEX_NATIVE_BOOTSTRAP': '/session'}):
            with mock.patch.object(PROFILE, 'write_official_config') as writer:
                self.assertEqual({'status': 'unselected'}, PROFILE.prepare(env))
                writer.assert_not_called()

    def test_native_project_root_accepts_both_android_spellings(self):
        for base in ('/data/user/0', '/data/data', '/data/user/10'):
            path = base + '/com.ai.ncode/files/projects'
            env = {'CODEX_PHONE_CLIENT_COMPAT': '1', 'CODEX_TERMUX': '1', 'CODEX_TERMUX_WORKSPACE': path}
            with self.subTest(path=path), mock.patch.object(PROFILE.os, 'lstat') as info:
                info.return_value.st_mode = stat.S_IFDIR | 0o700
                self.assertEqual(path, PROFILE.selected_workspace(env))
                info.assert_called_once_with(path)
                info.return_value.st_mode = stat.S_IFLNK | 0o777
                with self.assertRaisesRegex(ValueError, 'real directory'):
                    PROFILE.selected_workspace(env)

    def test_declared_workspace_cannot_expand_to_home_or_parent(self):
        for path in ('/', '/home/codex', '/data/data/com.ai.ncode/files',
                     '/data/data/com.ai.ncode/files/projects/../secrets',
                     '/data/user/0/com.ai.codex/files/projects', '/data/user/0/comXaiXncode/files/projects',
                     '/data/user/0/com.ai.ncode/files/projects/subdir', '/data/user/x/com.ai.ncode/files/projects'):
            with self.assertRaises(ValueError):
                PROFILE.selected_workspace({'CODEX_PHONE_CLIENT_COMPAT': '1',
                    'CODEX_TERMUX': '1', 'CODEX_TERMUX_WORKSPACE': path})

    def test_existing_native_subfolder_is_preserved_but_sibling_and_traversal_are_not(self):
        root = '/data/data/com.ai.ncode/files/projects'
        for path in (root, root + '/custom'):
            self.assertTrue(PROFILE.inside_workspace(path, root))
        for path in (root + '-other', root + '/../secrets', '/home/codex/Documents/Codex', None):
            self.assertFalse(PROFILE.inside_workspace(path, root))

    def test_valid_existing_profile_does_not_start_another_server(self):
        with tempfile.TemporaryDirectory() as directory:
            config = Path(directory) / 'config.toml'
            config.write_text('[desktop]\nprojectlessWorkspaceRoot = "/native/projects/custom"\n')
            with mock.patch.object(PROFILE, 'selected_workspace', return_value='/native/projects'), \
                    mock.patch.object(PROFILE, 'write_official_config') as writer:
                self.assertEqual({'status': 'current'}, PROFILE.prepare({'HOME': directory, 'CODEX_HOME': directory}))
                writer.assert_not_called()


class AndroidMcpRegistrationTest(unittest.TestCase):
    def test_termux_removes_only_desktop_managed_repl_through_official_editor(self):
        desktop = '/usr/local/lib/codex/desktops/26.1209.41427-08dbd9cb5d8a10eb/resources/cua_node/bin/node_repl'
        cases = [
            ({'command': '/usr/lib/chatgpt/resources/cua_node/bin/node_repl', 'args': []}, True),
            ({'command': desktop, 'args': []}, True),
            ({'command': '/custom/resources/cua_node/bin/node_repl'}, False),
            ({'command': '/custom/native-repl'}, False),
            ({'url': 'https://example.invalid/mcp'}, False),
        ]
        for node, removed in cases:
            with self.subTest(node=node), tempfile.TemporaryDirectory() as directory:
                home = Path(directory)
                config = home / 'config.toml'
                device = {**MCP.SERVER, 'args': ['-I', '-B', str(MCP.SHARE / MCP.DEVICE_SCRIPT), str(MCP.SHARE / 'android-bridge.json')], 'tool_timeout_sec': 165}
                value = {'phone': MCP.SERVER, 'codex_android': device, 'node_repl': node, 'artifact_session': node, 'custom': {'command': 'custom'}}
                def save():
                    text = 'model = "retained"\n'
                    for name, server in value.items():
                        text += f'\n[mcp_servers.{name}]\n'
                        for key, item in server.items(): text += key + ' = ' + json.dumps(item) + '\n'
                    config.write_text(text)
                save()
                skill = home / 'skill.md';skill.write_text('# Phone')
                def edit(_, **kwargs):
                    names = ('artifact_session', 'node_repl')
                    self.assertEqual([{'keyPath': 'mcp_servers.' + name, 'value': None, 'mergeStrategy': 'replace'}
                                      for name in names], kwargs['edits'])
                    for name in names:
                        value.pop(name)
                    save()
                with mock.patch.object(MCP, 'SKILL', str(skill)), mock.patch.object(MCP, 'server_for', return_value=MCP.SERVER), \
                        mock.patch.object(MCP, 'write_official_config', side_effect=edit) as writer:
                    MCP.prepare({'HOME': directory, 'CODEX_HOME': directory, 'CODEX_TERMUX': '1'})
                    MCP.prepare({'HOME': directory, 'CODEX_HOME': directory, 'CODEX_TERMUX': '1'})
                    self.assertEqual(int(removed), writer.call_count)
                result = tomllib.loads(config.read_text())
                self.assertEqual('retained', result['model'])
                self.assertEqual({'command': 'custom'}, result['mcp_servers']['custom'])
                for name in ('node_repl', 'artifact_session'):
                    self.assertEqual(None if removed else node, result['mcp_servers'].get(name))

    def test_device_and_phone_registered_together_without_touching_other_servers(self):
        with tempfile.TemporaryDirectory() as directory:
            home = Path(directory)
            config = home / 'config.toml'
            config.write_text('model = "example"\n[mcp_servers.node_repl]\ncommand = "node"\n')
            skill = home / 'asset.md'
            skill.write_text('# Phone skill\n')

            def write_servers(_, *, executable, env, edits):
                with config.open('a', encoding='utf-8') as output:
                    for edit in edits:
                        output.write(f"\n[{edit['keyPath']}]\n")
                        for key, value in edit['value'].items():
                            output.write(f'{key} = {json.dumps(value)}\n')

            env = {'HOME': directory, 'CODEX_HOME': directory}
            with mock.patch.object(MCP, 'SKILL', str(skill)), \
                    mock.patch.object(MCP, 'write_official_config', side_effect=write_servers) as writer:
                MCP.prepare(env)
                MCP.prepare(env)
                writer.assert_called_once()
            installed = tomllib.loads(config.read_text())
            self.assertEqual('example', installed['model'])
            self.assertEqual({'command': 'node'}, installed['mcp_servers']['node_repl'])
            self.assertEqual(MCP.SERVER, installed['mcp_servers']['phone'])
            device = installed['mcp_servers']['codex_android']
            self.assertEqual('/usr/bin/python3', device['command'])
            self.assertEqual(str(MCP.SHARE / MCP.DEVICE_SCRIPT), device['args'][2])
            self.assertEqual(str(MCP.SHARE / 'android-bridge.json'), device['args'][3])
            self.assertGreater(device['tool_timeout_sec'], 150)


if __name__ == '__main__':
    unittest.main()
