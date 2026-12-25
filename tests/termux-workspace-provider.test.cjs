'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const { integrate, termuxRuntimePaths, termuxProjectParams, termuxRequestParams } = require('../tools/runtime/codex-workspace-provider.cjs');

const termuxEnv = { CODEX_TERMUX: '1', CODEX_TERMUX_PREFIX: '/data/data/com.ai.ncode/env/usr',
  CODEX_TERMUX_SHARED_STORAGE: '/storage/emulated/0' };

test('prepared local thread requests retain upstream instructions and include the real Termux runtime', () => {
  const original = 'Desktop instructions.\nUser-provided instructions.\n\n';
  const params = { cwd: '/sdcard/project', developerInstructions: original, baseInstructions: 'Model instructions',
    config: { custom: 'preserve' }, approvalPolicy: 'on-request', sandbox: 'workspace-write' };
  const snapshot = structuredClone(params);
  for (const method of ['thread/start', 'thread/resume', 'thread/fork']) {
    const result = termuxRequestParams(method, params, { kind: 'local' }, termuxEnv);
    assert.equal(result.cwd, '/storage/emulated/0/project');
    assert.ok(result.developerInstructions.startsWith(original));
    assert.match(result.developerInstructions, /PREFIX=\/data\/data\/com\.ai\.ncode\/env\/usr/);
    assert.match(result.developerInstructions, /HOME, CODEX_HOME, and script files/);
    assert.match(result.developerInstructions, /unless the user explicitly requests Debian execution/);
    assert.match(result.developerInstructions, /delegated tasks/);
    assert.equal(result.baseInstructions, params.baseInstructions);
    assert.deepEqual(result.config, params.config);
    assert.equal(result.approvalPolicy, params.approvalPolicy);
    assert.equal(result.sandbox, params.sandbox);
    assert.deepEqual(termuxRequestParams(method, result, { kind: 'local' }, termuxEnv), result);
  }
  assert.deepEqual(params, snapshot);
});

test('runtime instruction refresh updates its own block without changing caller text', () => {
  const initial = termuxRequestParams('thread/start', { developerInstructions: 'Keep this text.\n' }, { kind: 'local' }, termuxEnv);
  const nextEnv = { ...termuxEnv, CODEX_TERMUX_PREFIX: '/data/user/10/com.ai.ncode/env/usr' };
  const refreshed = termuxRequestParams('thread/resume', initial, { kind: 'local' }, nextEnv);
  assert.ok(refreshed.developerInstructions.startsWith('Keep this text.\n\n\n'));
  assert.equal(refreshed.developerInstructions.split('<codex_android_termux_environment>').length, 2);
  assert.match(refreshed.developerInstructions, /PREFIX=\/data\/user\/10\/com\.ai\.ncode\/env\/usr/);
  assert.doesNotMatch(refreshed.developerInstructions, /PREFIX=\/data\/data\/com\.ai\.ncode/);
});

test('turns refresh application context for existing chats without replacing other context or user input', () => {
  const original = { input: [{ type: 'text', text: 'Build my project' }],
    additionalContext: { client_time: { kind: 'application', value: 'Current time' },
      attachment: { kind: 'untrusted', name: 'Reference', value: 'File contents' } } };
  const snapshot = structuredClone(original);
  for (const method of ['turn/start', 'turn/steer']) {
    const result = termuxRequestParams(method, original, { kind: 'local' }, termuxEnv);
    assert.equal(result.input, original.input);
    assert.equal(result.additionalContext.client_time, original.additionalContext.client_time);
    assert.equal(result.additionalContext.attachment, original.additionalContext.attachment);
    assert.equal(result.additionalContext.codex_android_termux_environment.kind, 'application');
    assert.match(result.additionalContext.codex_android_termux_environment.value, /embedded Android Termux/);
    assert.ok(!Object.hasOwn(result, 'developerInstructions'));
    assert.deepEqual(termuxRequestParams(method, result, { kind: 'local' }, termuxEnv), result);
  }
  assert.deepEqual(original, snapshot);
  for (const additionalContext of [undefined, null]) {
    const request = { additionalContext };
    assert.deepEqual(termuxRequestParams('turn/start', request, { kind: 'local' }, termuxEnv), request);
  }
});

test('background inheritance, remote environments and turn protocol fields remain intact', () => {
  for (const method of ['thread/resume', 'thread/fork']) {
    const params = { threadId: 'existing', developerInstructions: null };
    assert.equal(termuxRequestParams(method, params, { kind: 'local' }, termuxEnv).developerInstructions, null);
  }
  const params = { developerInstructions: 'Preserve', cwd: '/sdcard/project' };
  for (const host of [{ kind: 'ssh' }, { kind: 'cloud' }, undefined])
    assert.equal(termuxRequestParams('thread/start', params, host, termuxEnv), params);
  for (const extra of [{ environments: [{ environmentId: 'managed' }] }, { deferredEnvironment: true }]) {
    const remote = { ...params, ...extra };
    assert.equal(termuxRequestParams('thread/start', remote, { kind: 'local' }, termuxEnv), remote);
  }
  assert.equal(termuxRequestParams('thread/start', params, { kind: 'local' }, {}), params);
  for (const method of ['turn/start', 'turn/steer', 'thread/read', 'config/value/write']) {
    const request = { input: [{ type: 'text', text: 'Hello' }] };
    assert.deepEqual(termuxRequestParams(method, request, { kind: 'local' }, termuxEnv), request);
  }
  assert.match(termuxRequestParams('thread/start', { config: { developer_instructions: 'User config instruction' } },
    { kind: 'local' }, termuxEnv).developerInstructions, /^User config instruction/);
  assert.throws(() => termuxRequestParams('thread/start', {}, { kind: 'local' },
    { ...termuxEnv, CODEX_TERMUX_PREFIX: '/data/injected\ninstruction/usr' }), /prefix is unavailable/);
});

test('the reviewed desktop dispatch adapter delivers instructions after upstream preparation', async () => {
  const installer = fs.readFileSync(require.resolve('../tools/runtime/install-workspace-provider.py'), 'utf8');
  const hook = installer.match(/'after': "(Promise\.resolve\(i\.prepareRequest\(e,t\)\)\.then\(t=>\(\{\.\.\.e,params:require\('[^']+'\)\.termuxProjectParams\(e\.method,t,n\.hostConfig\)\}\)\))"/);
  assert.ok(hook, 'The fingerprint-gated desktop adapter must invoke the instruction helper');
  for (const method of ['thread/start', 'thread/resume', 'thread/fork']) {
    const prepared = { developerInstructions: 'Upstream assembled developer instructions', cwd: '/sdcard/project' };
    const request = { id: 'fixture', method, params: { developerInstructions: 'Before preparation' } };
    const context = { e: request, t: {}, n: { hostConfig: { kind: 'local' } },
      i: { prepareRequest: async () => prepared },
      require: () => ({ termuxProjectParams: (m,p,h) => termuxProjectParams(m,p,h,termuxEnv) }) };
    const outgoing = await vm.runInNewContext(hook[1], context);
    const serialized = JSON.parse(JSON.stringify(outgoing));
    assert.equal(serialized.id, request.id);
    assert.match(serialized.params.developerInstructions, /^Upstream assembled developer instructions/);
    assert.match(serialized.params.developerInstructions, /embedded Android Termux/);
    assert.doesNotMatch(serialized.params.developerInstructions, /Before preparation/);
  }
});

test('local Termux requests translate primary storage aliases and preserve permission scope', () => {
  const env = { ...termuxEnv, CODEX_TERMUX_SHARED_STORAGE: '/storage/emulated/10' };
  const local = { kind: 'local' };
  const params = { cwd: '/sdcard/codex/Projects/中文 项目', approvalPolicy: 'on-request',
    sandboxPolicy: { type: 'workspaceWrite', writableRoots: ['/sdcard/codex/Projects/中文 项目', '/private/project'], networkAccess: false },
    config: { 'sandbox_workspace_write.writable_roots': ['/storage/self/primary/codex/Projects/中文 项目'],
      sandbox_workspace_write: { writable_roots: ['/sdcard/指定目录'], exclude_tmpdir_env_var: true } },
    input: [{ type: 'text', text: 'Read /sdcard/example' }] };
  const snapshot = structuredClone(params);
  for (const method of ['thread/start', 'thread/resume', 'thread/fork', 'turn/start', 'turn/steer']) {
    const actual = termuxProjectParams(method, params, local, env);
    assert.equal(actual.cwd, '/storage/emulated/10/codex/Projects/中文 项目');
    assert.deepEqual(actual.sandboxPolicy, { ...params.sandboxPolicy, writableRoots: ['/storage/emulated/10/codex/Projects/中文 项目', '/private/project'] });
    assert.deepEqual(actual.config['sandbox_workspace_write.writable_roots'], ['/storage/emulated/10/codex/Projects/中文 项目']);
    assert.deepEqual(actual.config.sandbox_workspace_write, { writable_roots: ['/storage/emulated/10/指定目录'], exclude_tmpdir_env_var: true });
    assert.equal(actual.approvalPolicy, params.approvalPolicy);
    assert.equal(actual.input, params.input);
  }
  assert.deepEqual(params, snapshot);
});

test('project normalization leaves remote hosts and unrelated requests unchanged', () => {
  const env = termuxEnv;
  const params = { cwd: '/sdcard/project' };
  for (const host of [{ kind: 'ssh' }, { kind: 'cloud' }, undefined])
    assert.equal(termuxProjectParams('thread/start', params, host, env), params);
  assert.equal(termuxProjectParams('thread/start', params, { kind: 'local' }, {}), params);
  assert.equal(termuxProjectParams('thread/start', params, { kind: 'local' }, { ...env, CODEX_TERMUX_SHARED_STORAGE: '/' }).cwd, params.cwd);
  for (const method of ['item/fileChange/requestApproval', 'config/value/write', 'thread/read', 'apply_patch'])
    assert.equal(termuxProjectParams(method, params, { kind: 'local' }, env), params);
});

test('project normalization preserves path components for native no-follow checks', () => {
  const env = termuxEnv;
  for (const cwd of ['/sdcard-other/project', '/storage/emulated/0/project', '/private/alias/project', 'relative/path'])
    assert.equal(termuxProjectParams('thread/start', { cwd }, { kind: 'local' }, env).cwd, cwd);
  assert.equal(termuxProjectParams('thread/start', { cwd: '/sdcard/link/../project' }, { kind: 'local' }, env).cwd,
    '/storage/emulated/0/link/../project');
  assert.deepEqual(termuxProjectParams('thread/resume', { threadId: 'existing' }, { kind: 'local' }, env), { threadId: 'existing' });
});

test('desktop runtime resolvers cannot supply a GNU REPL to browser or artifact MCPs on Termux', () => {
  const paths = Object.freeze({ nodeReplPath: '/usr/lib/chatgpt/resources/cua_node/bin/node_repl',
    nodeReplPathSource: 'bundled-or-dev', codexCliPath: '/usr/local/bin/codex-termux',
    nodePath: '/usr/lib/chatgpt/resources/node', nodeModuleDirs: ['/modules'], platform: 'linux' });
  const expected = { ...paths, nodeReplPath: null, nodeReplPathSource: 'termux-native' };
  const previous = process.env.CODEX_TERMUX;
  try {
    delete process.env.CODEX_TERMUX;
    const options = { isPackaged: true, repoRoot: '/repo' };
    assert.equal(termuxRuntimePaths(paths, options), paths);
    assert.deepEqual(termuxRuntimePaths(paths, { ...options, env: termuxEnv }), expected);
    process.env.CODEX_TERMUX = '1';
    for (const input of [undefined, {}, options, { ...options, resourcesPath: '/desktop/resources' }])
      assert.deepEqual(termuxRuntimePaths(paths, input), expected);
    assert.equal(termuxRuntimePaths(paths, { env: { CODEX_TERMUX: '0' } }), paths);
  } finally {
    if (previous === undefined) delete process.env.CODEX_TERMUX;
    else process.env.CODEX_TERMUX = previous;
  }
});

test('Termux removes the desktop REPL path even when explicitly configured', () => {
  const paths = { nodeReplPath: '/desktop/node_repl', nodeReplPathSource: 'env-override', codexCliPath: '/usr/local/bin/codex-termux' };
  assert.equal(termuxRuntimePaths(paths, { CODEX_TERMUX: '0' }), paths);
  assert.equal(termuxRuntimePaths(paths, { CODEX_TERMUX: '1' }).nodeReplPath, null);
  assert.equal(termuxRuntimePaths(paths, { CODEX_TERMUX: '1' }).codexCliPath, paths.codexCliPath);
  assert.equal(paths.nodeReplPath, '/desktop/node_repl');
});

test('Termux retains upstream validation without running obsolete GNU dependency checks', async () => {
  const previous = { ...process.env };
  const arch = Object.getOwnPropertyDescriptor(process, 'arch');
  const platform = Object.getOwnPropertyDescriptor(process, 'platform');
  try {
    Object.defineProperty(process, 'arch', { value: 'arm64' });
    Object.defineProperty(process, 'platform', { value: 'linux' });
    Object.assign(process.env, { CODEX_WORKSPACE_PROVIDER: '1', CODEX_TERMUX: '1', CODEX_TERMUX_PREFIX: '/data/data/com.ai.ncode/env/usr' });
    let validated = 0, diagnosed = 0;
    const paths = { runtimeRoot: '/fixture/does-not-exist' };
    const status = { installed: true, problems: [] };
    const provider = integrate({
      validatePaths: async () => { validated++; return paths; },
      diagnose: async () => { diagnosed++; return status; },
      instructions: () => 'wrong Linux runtime'
    });
    assert.equal(await provider.validatePaths({ targetPlatform: 'linux', runtimeRoot: paths.runtimeRoot }), paths);
    assert.equal(await provider.diagnose({}), status);
    assert.equal(validated, 1);
    assert.equal(diagnosed, 1);
    // No runtime.json exists: obsolete native Linux checks must not run here.
    assert.match(provider.instructions({}, {}), /embedded Android Termux/);
    const failure = integrate({ validatePaths: async () => { throw Error('upstream rejected payload'); } });
    await assert.rejects(failure.validatePaths({}), /upstream rejected payload/);
  } finally {
    Object.defineProperty(process, 'arch', arch);
    Object.defineProperty(process, 'platform', platform);
    for (const key of Object.keys(process.env)) if (!(key in previous)) delete process.env[key];
    Object.assign(process.env, previous);
  }
});
