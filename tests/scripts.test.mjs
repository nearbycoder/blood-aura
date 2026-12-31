// Blood Aura — Developer CLI tooling test suite.
// Exercises scripts/doctor.mjs, scripts/setup-neutts.mjs, and
// scripts/sideload-aura.mjs without requiring ADB, an Android device, network
// access, or a Hugging Face token.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
  chmodSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  VOICES,
  LANGUAGES,
  parseSha256Sums,
  isGgufFile,
  downloadFile,
} from '../scripts/setup-neutts.mjs';
import { checkBlood, checkNeuttsAar } from '../scripts/doctor.mjs';
import { collectModelFiles } from '../scripts/sideload-aura.mjs';
import { BLOOD_VERSION } from '../tools/blood-workspace.mjs';

const root = resolve(fileURLToPath(new URL('..', import.meta.url)));
const scriptPath = (name) => join(root, 'scripts', name);

function baseEnv(overrides = {}, remove = []) {
  const env = { ...process.env, NO_COLOR: '1', ...overrides };
  for (const key of remove) delete env[key];
  return env;
}

function cleanTokenEnv(overrides = {}) {
  const env = { ...process.env, NO_COLOR: '1', ...overrides };
  if (!Object.prototype.hasOwnProperty.call(overrides, 'HF_TOKEN')) delete env.HF_TOKEN;
  return env;
}

function runCli(name, args = [], { env = baseEnv(), cwd = root } = {}) {
  return spawnSync(process.execPath, [scriptPath(name), ...args], {
    cwd,
    env,
    encoding: 'utf8',
    timeout: 30000,
  });
}

function tempDir(t, prefix = 'blood-aura-cli-') {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function makeFakeAdb(t, env) {
  const sdk = tempDir(t, 'blood-aura-sdk-');
  const platformTools = join(sdk, 'platform-tools');
  mkdirSync(platformTools, { recursive: true });
  const marker = join(sdk, 'adb-called.marker');
  const adb = join(platformTools, 'adb');
  writeFileSync(
    adb,
    `#!/bin/sh\necho "called" >> ${JSON.stringify(marker)}\necho "fake adb should not run in dry-run" >&2\nexit 1\n`,
  );
  chmodSync(adb, 0o755);
  return { sdk, adb, marker, env: { ...env, ANDROID_HOME: sdk } };
}

test('all three CLI scripts expose --help with their documented flags', () => {
  const doctor = runCli('doctor.mjs', ['--help']);
  assert.equal(doctor.status, 0);
  for (const text of [
    'Usage',
    '--json',
    '--strict',
    'Node.js',
    'Blood compiler',
    'JDK 21',
    'Android SDK 36',
    'NDK r28+',
    'CMake 3.22.1',
    'ADB',
    'blood-aura.wasm',
    'aura_commands.json',
    'neutts.aar',
  ]) {
    assert.ok(doctor.stdout.includes(text), `doctor --help should mention ${text}`);
  }

  const setup = runCli('setup-neutts.mjs', ['--help']);
  assert.equal(setup.status, 0);
  for (const text of [
    'Usage',
    '--dry-run',
    '--help',
    '--voices',
    '--out',
    '--list-voices',
    'HF_TOKEN',
    'SHA256SUMS',
    'GGUF',
    'neutts.aar',
    '22',
  ]) {
    assert.ok(setup.stdout.includes(text), `setup-neutts --help should mention ${text}`);
  }

  const sideload = runCli('sideload-aura.mjs', ['--help']);
  assert.equal(sideload.status, 0);
  for (const text of [
    'Usage',
    '--dry-run',
    '--wireless',
    '--apk',
    '--push-models',
    '--logs',
    'com.bloodaura.app/.MainActivity',
    'arm64-v8a',
    'filesDir/neutts',
  ]) {
    assert.ok(sideload.stdout.includes(text), `sideload-aura --help should mention ${text}`);
  }
});

test('doctor --json emits a structured report with all environment checks', () => {
  const result = runCli('doctor.mjs', ['--json']);
  assert.equal(result.status, 0);
  assert.ok(!result.stdout.includes('\x1b['), '--json output must not contain ANSI escapes');
  const report = JSON.parse(result.stdout);

  assert.equal(report.project, 'Blood Aura');
  assert.equal(typeof report.ok, 'boolean');
  assert.ok(Array.isArray(report.checks));
  const ids = report.checks.map((check) => check.id);
  assert.deepEqual(ids, [
    'node',
    'blood',
    'jdk',
    'android-sdk',
    'ndk',
    'cmake',
    'adb',
    'wasm',
    'protocol',
    'neutts-aar',
  ]);

  for (const check of report.checks) {
    assert.equal(typeof check.name, 'string');
    assert.ok(['pass', 'warn', 'fail'].includes(check.status), `unexpected status ${check.status}`);
    assert.equal(typeof check.detail, 'string');
    assert.ok(check.detail.length > 0);
    if (check.status === 'fail') assert.equal(typeof check.fix, 'string', `${check.id} should include a fix command`);
  }

  assert.equal(report.summary.total, report.checks.length);
  assert.equal(report.summary.failed, report.checks.filter((check) => check.status === 'fail').length);
  assert.equal(report.summary.warnings, report.checks.filter((check) => check.status === 'warn').length);
  assert.equal(report.summary.passed, report.checks.filter((check) => check.status === 'pass').length);
  assert.equal(report.ok, report.summary.failed === 0);

  const aar = report.checks.find((check) => check.id === 'neutts-aar');
  assert.equal(aar.required, false);

  const strict = runCli('doctor.mjs', ['--json', '--strict']);
  assert.equal(strict.status, report.ok ? 0 : 1);
});

test('doctor checks the requested Blood compiler even when the default matches the pin', (t) => {
  const home = tempDir(t);
  const bin = join(home, '.blood/bin');
  mkdirSync(bin, { recursive: true });
  const env = { HOME: home, PATH: bin };
  const override = join(home, 'custom-blood');
  writeFileSync(join(bin, 'blood'), `#!/bin/sh\necho "blood ${BLOOD_VERSION} (test)"\n`, { mode: 0o755 });
  assert.equal(checkBlood(env).status, 'pass');
  const missing = checkBlood({ ...env, BLOOD_BIN: override });
  assert.equal(missing.status, 'fail');
  assert.equal(missing.path, override);
  writeFileSync(override, '#!/bin/sh\necho "blood 0.0.0 (test)"\n', { mode: 0o755 });
  const mismatch = checkBlood({ ...env, BLOOD_BIN: override });
  assert.equal(mismatch.status, 'fail');
  assert.equal(mismatch.version, '0.0.0');
  assert.ok(mismatch.detail.includes(BLOOD_VERSION));
});

test('doctor reports missing tools with copy-paste fixes when environment is empty', (t) => {
  const emptyHome = tempDir(t, 'blood-aura-empty-home-');
  const strippedEnv = { HOME: emptyHome, PATH: '', NO_COLOR: '1' };

  const jsonResult = runCli('doctor.mjs', ['--json'], { env: strippedEnv });
  assert.equal(jsonResult.status, 0);
  const report = JSON.parse(jsonResult.stdout);
  assert.equal(report.ok, false);

  const byId = Object.fromEntries(report.checks.map((check) => [check.id, check]));
  assert.equal(byId.node.status, 'pass');
  assert.equal(byId.blood.status, 'fail');
  assert.match(byId.blood.fix, /install\.sh/);
  assert.equal(byId.jdk.status, 'fail');
  assert.match(byId.jdk.fix, /openjdk-21|temurin@21/);
  assert.equal(byId['android-sdk'].status, 'fail');
  assert.match(byId['android-sdk'].fix, /android-36/);
  assert.equal(byId.ndk.status, 'fail');
  assert.match(byId.ndk.fix, /ndk;28/);
  assert.equal(byId.adb.status, 'fail');
  assert.match(byId.adb.fix, /platform-tools/);
  assert.equal(byId.wasm.status, 'pass');
  assert.match(byId.wasm.detail, /^12\/12 ready/);
  assert.equal(byId.protocol.status, 'pass');
  assert.equal(byId['neutts-aar'].required, false);
  const missing = checkNeuttsAar(join(tempDir(t), 'neutts.aar'));
  assert.equal(missing.status, 'warn');
  assert.match(missing.detail, /Android voice/);
  assert.match(missing.fix, /android\/native-neutts\/libs\/neutts\.aar/);
  assert.match(missing.fix, /--abi arm64-v8a,x86_64/);

  const textResult = runCli('doctor.mjs', [], { env: strippedEnv });
  assert.equal(textResult.status, 0);
  assert.ok(textResult.stdout.includes('Fix commands'));
  assert.ok(textResult.stdout.includes('Blood compiler'));
  assert.ok(textResult.stdout.includes('sdkmanager'));
  assert.ok(!textResult.stdout.includes('\x1b['), 'NO_COLOR should disable ANSI');

  const colorResult = runCli('doctor.mjs', ['--color'], { env: strippedEnv });
  assert.equal(colorResult.status, 0);
  assert.ok(colorResult.stdout.includes('\x1b['), '--color should emit ANSI status colors');

  const strictResult = runCli('doctor.mjs', ['--strict'], { env: strippedEnv });
  assert.equal(strictResult.status, 1);
});

test('setup-neutts catalog and verification helpers cover 22 voices and GGUF/SHA parsing', (t) => {
  assert.equal(VOICES.length, 22);
  assert.equal(new Set(VOICES.map((voice) => voice.id)).size, 22);
  assert.equal(LANGUAGES.length, 9);
  assert.deepEqual(
    [...LANGUAGES].sort(),
    ['de', 'en', 'es', 'fr', 'it', 'ja', 'ko', 'pt', 'zh'],
  );
  for (const voice of VOICES) {
    assert.match(voice.id, /^[a-z]+$/);
    assert.equal(voice.fileName, `${voice.id}.mtv`);
    assert.ok(voice.transcript.length > 0);
  }

  const hashA = 'a'.repeat(64);
  const hashB = 'b'.repeat(64);
  const manifest = parseSha256Sums(
    [
      '# comment',
      `${hashA}  neutts-backbone-q8_0.gguf`,
      `${hashB} *./japanese/char.bin`,
      '',
      'not-a-hash line',
    ].join('\n'),
  );
  assert.equal(manifest.size, 2);
  assert.equal(manifest.get('neutts-backbone-q8_0.gguf'), hashA);
  assert.equal(manifest.get('japanese/char.bin'), hashB);

  const dir = tempDir(t, 'blood-aura-gguf-');
  const good = join(dir, 'good.gguf');
  const bad = join(dir, 'bad.gguf');
  writeFileSync(good, Buffer.concat([Buffer.from('GGUF'), Buffer.alloc(16)]));
  writeFileSync(bad, 'not a gguf file');
  assert.equal(isGgufFile(good), true);
  assert.equal(isGgufFile(bad), false);
  assert.equal(isGgufFile(join(dir, 'missing.gguf')), false);
});

test('setup-neutts --list-voices prints the 22-voice catalog in text and JSON', () => {
  const text = runCli('setup-neutts.mjs', ['--list-voices'], { env: cleanTokenEnv() });
  assert.equal(text.status, 0);
  assert.ok(text.stdout.includes('22 voices'));
  assert.ok(text.stdout.includes('9 languages'));
  for (const voice of VOICES) {
    assert.ok(text.stdout.includes(voice.id), `list should include ${voice.id}`);
    assert.ok(text.stdout.includes(voice.fileName));
  }

  const json = runCli('setup-neutts.mjs', ['--list-voices', '--json'], { env: cleanTokenEnv() });
  assert.equal(json.status, 0);
  const data = JSON.parse(json.stdout);
  assert.equal(data.count, 22);
  assert.equal(data.voices.length, 22);
  assert.equal(data.languages.length, 9);
});

test('setup-neutts --dry-run makes no requests, writes nothing, and never prints HF_TOKEN', (t) => {
  const tmp = tempDir(t);
  const outDir = join(tmp, 'never-created');
  const secret = 'hf_test_secret_token_must_never_leak_987654321';

  const noToken = runCli('setup-neutts.mjs', ['--dry-run', '--out', outDir], {
    env: cleanTokenEnv(),
  });
  assert.equal(noToken.status, 0);
  assert.ok(noToken.stdout.includes('dry run'));
  assert.ok(noToken.stdout.includes('neutts-backbone-q8_0.gguf'));
  assert.ok(noToken.stdout.includes('neutts-decoder-q8_0.gguf'));
  assert.ok(noToken.stdout.includes('SHA256SUMS'));
  assert.ok(noToken.stdout.includes('android/native-neutts/libs/neutts.aar'));
  assert.ok(noToken.stdout.includes('no network requests were made'));
  assert.ok(noToken.stdout.includes('not set'));

  const withToken = runCli('setup-neutts.mjs', ['--dry-run', '--voices', '--out', outDir], {
    env: cleanTokenEnv({ HF_TOKEN: secret }),
  });
  assert.equal(withToken.status, 0);
  assert.ok(withToken.stdout.includes('set (hidden'));
  assert.ok(!withToken.stdout.includes(secret), 'dry-run output must never contain HF_TOKEN');
  assert.ok(!withToken.stderr.includes(secret), 'dry-run stderr must never contain HF_TOKEN');
  for (const voice of VOICES) {
    assert.ok(withToken.stdout.includes(`${voice.fileName}`), `--voices should plan ${voice.fileName}`);
  }
  assert.ok(withToken.stdout.includes('voices/amelia.mtv'));
  assert.ok(!existsSync(outDir), '--dry-run must not create the output directory');

  const jsonResult = runCli(
    'setup-neutts.mjs',
    ['--dry-run', '--voices', '--json', '--out', outDir],
    { env: cleanTokenEnv({ HF_TOKEN: secret }) },
  );
  assert.equal(jsonResult.status, 0);
  assert.ok(!jsonResult.stdout.includes(secret));
  const plan = JSON.parse(jsonResult.stdout);
  assert.equal(plan.dryRun, true);
  assert.equal(plan.hfTokenPresent, true);
  assert.equal('token' in plan, false);
  assert.equal(plan.files.length, 3 + 9 + 22);
  assert.equal(plan.voices.length, 22);
  assert.equal(Math.round(plan.files.reduce((n, file) => n + file.approxBytes, 0) / 1e6), 238);
  assert.ok(plan.aar.instructions.some(line => line.includes('NEUTTS_TELEMETRY_URL=') && line.includes('--abi arm64-v8a,x86_64')));
  assert.ok(plan.files.some((file) => file.remotePath === 'neutts-backbone-q8_0.gguf'));
  assert.ok(plan.files.some((file) => file.remotePath === 'japanese/COPYING'));
  assert.ok(plan.files.some((file) => file.url.startsWith('https://raw.githubusercontent.com/neuphonic/neutts/')));
  assert.ok(plan.aar.target.endsWith('android/native-neutts/libs/neutts.aar'));
  assert.ok(plan.manifest.url.endsWith('/SHA256SUMS'));
  assert.ok(!existsSync(outDir));
});

test('setup-neutts supports individual voices and rejects unknown ones', (t) => {
  const outDir = join(tempDir(t), 'models');
  const single = runCli(
    'setup-neutts.mjs',
    ['--dry-run', '--voice', 'amelia', '--no-japanese', '--no-encoder', '--json', '--out', outDir],
    { env: cleanTokenEnv() },
  );
  assert.equal(single.status, 0);
  const plan = JSON.parse(single.stdout);
  assert.deepEqual(
    plan.files.map((file) => file.remotePath),
    ['neutts-backbone-q8_0.gguf', 'neutts-decoder-q8_0.gguf', 'amelia.mtv'],
  );
  assert.deepEqual(plan.voices, ['amelia']);

  const text = runCli(
    'setup-neutts.mjs',
    ['--dry-run', '--voice', 'amelia', '--no-japanese', '--no-encoder', '--out', outDir],
    { env: cleanTokenEnv() },
  );
  assert.equal(text.status, 0);
  assert.ok(text.stdout.includes('amelia.mtv'));
  assert.ok(!text.stdout.includes('oscar.mtv'));
  assert.ok(!text.stdout.includes('neutts-voice-encoder-q8_0.gguf'));
  assert.ok(!text.stdout.includes('japanese/char.bin'));

  const selectedList = runCli(
    'setup-neutts.mjs',
    ['--dry-run', '--voices=amelia,oscar', '--no-japanese', '--no-encoder', '--json', '--out', outDir],
    { env: cleanTokenEnv() },
  );
  assert.equal(selectedList.status, 0);
  assert.deepEqual(JSON.parse(selectedList.stdout).voices, ['amelia', 'oscar']);

  const unknown = runCli('setup-neutts.mjs', ['--dry-run', '--voice', 'nobody'], {
    env: cleanTokenEnv(),
  });
  assert.equal(unknown.status, 2);
  assert.match(unknown.stderr, /Unknown NeuTTS voice "nobody"/);
  assert.ok(unknown.stderr.includes('amelia'));

  const missingOut = runCli('setup-neutts.mjs', ['--dry-run', '--out'], { env: cleanTokenEnv() });
  assert.equal(missingOut.status, 2);
  assert.match(missingOut.stderr, /--out requires/);
});

test('setup-neutts refuses real downloads without HF_TOKEN', () => {
  const result = runCli('setup-neutts.mjs', ['--voice', 'amelia', '--out', join(tmpdir(), 'never-used')], {
    env: cleanTokenEnv(),
  });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /HF_TOKEN is not set/);
  assert.match(result.stderr, /huggingface\.co\/neuphonic\/neutts-mini-1/);
  assert.match(result.stderr, /--dry-run/);
});

function mtvBytes() {
  const data = Buffer.alloc(16 + 512 * 4 + 4);
  data.write('MTV1');
  data.writeUInt32LE(1, 4);
  data.writeUInt32LE(512, 8);
  data.writeUInt32LE(1, 12);
  data.writeInt32LE(-1, data.length - 4);
  return data;
}

test('public voice repair needs no token or gated model and can target one voice', () => {
  const run = (...args) => {
    const result = runCli('setup-neutts.mjs', ['--json', '--dry-run', '--voices-only', ...args],
      { env: cleanTokenEnv({ HF_TOKEN: 'should_not_be_read' }) });
    assert.equal(result.status, 0, result.stderr);
    const plan = JSON.parse(result.stdout);
    assert.equal(plan.hfTokenPresent, false);
    assert.equal(plan.manifest, null);
    assert.ok(plan.files.every(file => file.source === 'github' && file.kind === 'mtv'));
    return plan;
  };
  assert.equal(run().files.length, 22);
  assert.deepEqual(run('--voice', 'oscar').voices, ['oscar']);
});

test('public voice downloads validate MTV1 length and preserve working files on failure', async (t) => {
  const dest = join(tempDir(t), 'amelia.mtv');
  const file = { kind: 'mtv', source: 'github', remotePath: 'amelia.mtv', dest, url: 'https://raw.githubusercontent.com/example' };
  const valid = mtvBytes();
  writeFileSync(dest, valid);
  const options = { file, force: true, token: 'unit-test', manifest: new Map(), log() {} };
  for (const bad of [Buffer.alloc(4096), valid.subarray(0, -1), ...[4, 8, 12].map(offset => {
    const data = Buffer.from(valid);
    data.writeUInt32LE(0xffffffff, offset);
    return data;
  })]) {
    await assert.rejects(downloadFile({ ...options, fetchImpl: async () => new Response(bad) }), /MTV1/);
    assert.deepEqual(readFileSync(dest), valid);
  }
  const redirected = [];
  await assert.rejects(downloadFile({ ...options, fetchImpl: async (url, opts) => {
    redirected.push(opts.headers.Authorization);
    if (redirected.length === 1) return new Response(null, { status: 302, headers: { location: 'https://huggingface.co/mirror' } });
    return new Response(valid, { headers: { 'content-length': String(valid.length + 12) } });
  } }), /length/i);
  assert.deepEqual(redirected, [undefined, undefined]);
  assert.deepEqual(readFileSync(dest), valid);
});

test('setup-neutts downloadFile verifies GGUF magic, SHA256SUMS, and token headers', async (t) => {
  const dir = tempDir(t, 'blood-aura-download-');
  const ggufBytes = Buffer.concat([Buffer.from('GGUF'), Buffer.alloc(64, 7)]);
  const ggufHash = createHash('sha256').update(ggufBytes).digest('hex');

  const file = {
    id: 'backbone',
    source: 'huggingface',
    kind: 'gguf',
    remotePath: 'neutts-backbone-q8_0.gguf',
    fileName: 'neutts-backbone-q8_0.gguf',
    url: 'https://huggingface.co/neuphonic/neutts-mini-1/resolve/main/neutts-backbone-q8_0.gguf',
    dest: join(dir, 'neutts-backbone-q8_0.gguf'),
  };
  const manifest = new Map([['neutts-backbone-q8_0.gguf', ggufHash]]);
  const token = 'hf_unit_test_token_not_saved';
  const seen = [];

  const fakeFetch = async (url, options) => {
    seen.push({ url: String(url), headers: options.headers });
    return new Response(ggufBytes, { status: 200, headers: { 'content-type': 'application/octet-stream' } });
  };

  const first = await downloadFile({
    file,
    token,
    manifest,
    log: () => {},
    fetchImpl: fakeFetch,
  });
  assert.equal(first.status, 'downloaded');
  assert.equal(first.size, ggufBytes.length);
  assert.deepEqual(readFileSync(file.dest), ggufBytes);
  assert.equal(seen.length, 1);
  assert.equal(seen[0].headers.Authorization, `Bearer ${token}`);

  const second = await downloadFile({
    file,
    token,
    manifest,
    log: () => {},
    fetchImpl: async () => {
      throw new Error('should not fetch an already-valid file');
    },
  });
  assert.equal(second.status, 'skipped');

  {
    const badDir = tempDir(t, 'blood-aura-bad-magic-');
    const badFile = { ...file, dest: join(badDir, file.fileName) };
    await assert.rejects(
      downloadFile({
        file: badFile,
        token,
        manifest: new Map(),
        log: () => {},
        fetchImpl: async () => new Response('not a gguf', { status: 200 }),
      }),
      /bad GGUF magic/,
    );
    assert.equal(existsSync(badFile.dest), false);
  }

  {
    const mismatchDir = tempDir(t, 'blood-aura-sha-mismatch-');
    const mismatchFile = { ...file, dest: join(mismatchDir, file.fileName) };
    await assert.rejects(
      downloadFile({
        file: mismatchFile,
        token,
        manifest: new Map([['neutts-backbone-q8_0.gguf', 'f'.repeat(64)]]),
        log: () => {},
        fetchImpl: async () => new Response(ggufBytes, { status: 200 }),
      }),
      /SHA-256 mismatch/,
    );
    assert.equal(existsSync(mismatchFile.dest), false);
  }

  {
    const redirectDir = tempDir(t, 'blood-aura-redirect-');
    const redirectFile = {
      id: 'voice:amelia',
      source: 'github',
      kind: 'mtv',
      remotePath: 'amelia.mtv',
      fileName: 'amelia.mtv',
      url: 'https://raw.githubusercontent.com/neuphonic/neutts/main/neutts/voices/amelia.mtv',
      dest: join(redirectDir, 'amelia.mtv'),
    };
    const voiceBytes = mtvBytes();
    const redirectSeen = [];
    const redirectFetch = async (url, options) => {
      redirectSeen.push({ url: String(url), headers: options.headers });
      if (String(url).includes('githubusercontent')) {
        return new Response(null, {
          status: 302,
          headers: { location: 'https://cdn.example.test/amelia.mtv' },
        });
      }
      return new Response(voiceBytes, { status: 200 });
    };
    const result = await downloadFile({
      file: redirectFile,
      token,
      manifest: new Map(),
      log: () => {},
      fetchImpl: redirectFetch,
    });
    assert.equal(result.status, 'downloaded');
    assert.equal(redirectSeen.length, 2);
    assert.equal(redirectSeen[0].headers.Authorization, undefined);
    assert.equal(redirectSeen[1].headers.Authorization, undefined);
  }
});

test('sideload-aura --dry-run never executes adb and prints the deploy plan', (t) => {
  const env = cleanTokenEnv();
  const fake = makeFakeAdb(t, env);
  const result = runCli('sideload-aura.mjs', ['--dry-run'], { env: fake.env });
  assert.equal(result.status, 0);
  assert.equal(existsSync(fake.marker), false, 'dry-run must never invoke adb');

  for (const text of [
    'dry run',
    'getprop ro.product.cpu.abi',
    'install -r',
    'app-debug.apk',
    'pm grant com.bloodaura.app android.permission.RECORD_AUDIO',
    'pm grant com.bloodaura.app android.permission.CAMERA',
    'pm grant com.bloodaura.app android.permission.HAND_TRACKING',
    'am start -n com.bloodaura.app/.MainActivity',
    'Dry run only',
  ]) {
    assert.ok(result.stdout.includes(text), `dry-run should include ${text}`);
  }
  assert.ok(!result.stdout.includes('logcat'), 'logcat is opt-in via --logs');
});

test('sideload-aura --dry-run handles wireless, apk, models, logs, and JSON plan', (t) => {
  const env = cleanTokenEnv();
  const fake = makeFakeAdb(t, env);
  const tmp = tempDir(t, 'blood-aura-models-');
  const modelsDir = join(tmp, 'neutts');
  mkdirSync(join(modelsDir, 'voices'), { recursive: true });
  mkdirSync(join(modelsDir, 'japanese'), { recursive: true });
  writeFileSync(join(modelsDir, 'neutts-backbone-q8_0.gguf'), Buffer.concat([Buffer.from('GGUF'), Buffer.alloc(16)]));
  writeFileSync(join(modelsDir, 'voices', 'amelia.mtv'), Buffer.alloc(1024, 1));
  writeFileSync(join(modelsDir, 'oscar.mtv'), Buffer.alloc(1024, 2));
  writeFileSync(join(modelsDir, 'japanese', 'char.bin'), Buffer.alloc(64, 4));
  const apkPath = join(tmp, 'app-debug.apk');
  writeFileSync(apkPath, Buffer.from('PK\x03\x04fake-apk-archive'));

  const mapped = Object.fromEntries(
    collectModelFiles(modelsDir).map((file) => [file.relative, file.remoteRelative]),
  );
  assert.equal(mapped['neutts-backbone-q8_0.gguf'], 'neutts-backbone-q8_0.gguf');
  assert.equal(mapped['voices/amelia.mtv'], 'voices/amelia.mtv');
  assert.equal(mapped['oscar.mtv'], 'voices/oscar.mtv');
  assert.equal(mapped['japanese/char.bin'], 'japanese/char.bin');

  const args = [
    '--dry-run',
    '--wireless',
    '192.168.1.42:5555',
    '--apk',
    apkPath,
    '--push-models',
    modelsDir,
    '--logs',
  ];
  const result = runCli('sideload-aura.mjs', args, { env: fake.env });
  assert.equal(result.status, 0);
  assert.equal(existsSync(fake.marker), false, 'dry-run must never invoke adb');
  assert.ok(result.stdout.includes('connect 192.168.1.42:5555'));
  assert.ok(result.stdout.includes('-s 192.168.1.42:5555 install -r'));
  assert.ok(result.stdout.includes(apkPath));
  assert.ok(result.stdout.includes('files/neutts/neutts-backbone-q8_0.gguf'));
  assert.ok(result.stdout.includes('files/neutts/voices/amelia.mtv'));
  assert.ok(result.stdout.includes('files/neutts/voices/oscar.mtv'));
  assert.ok(result.stdout.includes('files/neutts/japanese/char.bin'));
  assert.ok(result.stdout.includes('run-as com.bloodaura.app'));
  assert.ok(result.stdout.includes('am start -n com.bloodaura.app/.MainActivity'));
  assert.ok(result.stdout.includes('logcat'));
  assert.ok(result.stdout.includes('BloodAuraNeuTTS:V'));
  assert.ok(result.stdout.includes('4 file(s)'));

  const jsonResult = runCli('sideload-aura.mjs', [...args, '--json'], { env: fake.env });
  assert.equal(jsonResult.status, 0);
  const plan = JSON.parse(jsonResult.stdout);
  assert.equal(plan.dryRun, true);
  assert.equal(plan.adb, fake.adb);
  assert.equal(plan.target, '192.168.1.42:5555');
  assert.equal(plan.wireless, '192.168.1.42:5555');
  assert.equal(plan.apk.exists, true);
  assert.equal(plan.apk.valid, true);
  assert.equal(plan.pushModels.files, 4);
  assert.equal(plan.logs, true);
  assert.ok(Array.isArray(plan.commands));
  assert.ok(plan.commands.some((entry) => entry.command.includes('install -r')));
  assert.ok(plan.commands.some((entry) => entry.command.includes('RECORD_AUDIO')));
  assert.ok(plan.commands.some((entry) => entry.command.includes('files/neutts/voices/amelia.mtv')));
  assert.ok(plan.commands.some((entry) => entry.command.includes('logcat')));
  assert.equal(existsSync(fake.marker), false);
});

test('sideload-aura rejects malformed options and never calls adb during dry-run', (t) => {
  const env = cleanTokenEnv();
  const fake = makeFakeAdb(t, env);

  const badWireless = runCli('sideload-aura.mjs', ['--dry-run', '--wireless', 'not-an-ip'], {
    env: fake.env,
  });
  assert.equal(badWireless.status, 2);
  assert.match(badWireless.stderr, /Invalid --wireless/);

  const missingApkArg = runCli('sideload-aura.mjs', ['--dry-run', '--apk'], { env: fake.env });
  assert.equal(missingApkArg.status, 2);
  assert.match(missingApkArg.stderr, /--apk requires/);

  const unknown = runCli('sideload-aura.mjs', ['--dry-run', '--bogus'], { env: fake.env });
  assert.equal(unknown.status, 2);
  assert.match(unknown.stderr, /Unknown option/);
  assert.equal(existsSync(fake.marker), false);
});

test('sideload-aura dry-run tolerates missing model directories and missing APK', (t) => {
  const env = cleanTokenEnv();
  const fake = makeFakeAdb(t, env);
  const tmp = tempDir(t, 'blood-aura-missing-');
  const result = runCli(
    'sideload-aura.mjs',
    ['--dry-run', '--apk', join(tmp, 'nope.apk'), '--push-models', join(tmp, 'no-models')],
    { env: fake.env },
  );
  assert.equal(result.status, 0);
  assert.ok(result.stdout.includes('not found'));
  assert.ok(result.stdout.includes('directory not found yet'));
  assert.ok(result.stdout.includes('files/neutts/voices'));
  assert.equal(existsSync(fake.marker), false);
});
