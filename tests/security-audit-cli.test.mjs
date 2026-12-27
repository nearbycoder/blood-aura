// Blood Aura — Security, Privacy & Supply-Chain audit CLI test suite.
// Audits the live repository, exercises the CLI flags, and verifies synthetic
// temp-repo failure detection (leaked secret, corrupted WASM header).

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  REPO_ROOT,
  runSecurityAudit,
} from '../tools/security-audit-cli.mjs';

const TOOL_PATH = join(REPO_ROOT, 'tools', 'security-audit-cli.mjs');

const WASM_NAMES = [
  'aura-beats',
  'aura-cinema',
  'aura-cyberdeck',
  'aura-earth',
  'aura-pulse',
  'aura-solar',
  'aura-studio3d',
  'aura-synth',
  'aura-tabletop',
  'aura-whiteboard',
  'aura-zen',
  'blood-aura',
];

const ANDROID_MODULES = [
  'app',
  'core-ui',
  'core-xr',
  'feature-openai',
  'feature-voice',
  'feature-workspace',
  'native-bloodxr',
  'native-neutts',
];

function runCli(args = [], options = {}) {
  return spawnSync(process.execPath, [TOOL_PATH, ...args], {
    cwd: REPO_ROOT,
    encoding: 'utf8',
    timeout: 30000,
    ...options,
  });
}

function writeFixtureFile(root, rel, content) {
  const full = join(root, rel);
  mkdirSync(dirname(full), { recursive: true });
  writeFileSync(full, content);
  return full;
}

function makePassingFixture(t) {
  const root = mkdtempSync(join(tmpdir(), 'blood-aura-security-audit-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));

  writeFixtureFile(
    root,
    'package.json',
    JSON.stringify({ name: 'security-audit-fixture', version: '0.0.0', type: 'module', license: 'MIT' }, null, 2),
  );

  writeFixtureFile(
    root,
    'LICENSE',
    [
      'MIT License',
      '',
      'Copyright (c) 2026 Blood Aura Fixture',
      '',
      'Permission is hereby granted, free of charge, to any person obtaining a copy',
      'of this software and associated documentation files (the "Software"), to deal',
      'in the Software without restriction.',
      '',
      'THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND.',
      '',
    ].join('\n'),
  );

  const protocol = `${JSON.stringify({ schemaVersion: '1.0.0', commands: [] }, null, 2)}\n`;
  writeFixtureFile(root, 'shared/protocol/aura_commands.json', protocol);
  writeFixtureFile(root, 'site/assets/aura_commands.json', protocol);

  const wasmWorlds = [];
  for (const name of WASM_NAMES) {
    const file = `${name}.wasm`;
    const bytes = Buffer.concat([
      Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]),
      Buffer.from(`fixture-world:${name}`),
    ]);
    writeFixtureFile(root, `site/xr/${file}`, bytes);
    wasmWorlds.push({
      id: name,
      file,
      rawBytes: bytes.length,
      gzipBytes: bytes.length,
      sha256: createHash('sha256').update(bytes).digest('hex'),
    });
  }
  writeFixtureFile(
    root,
    'site/assets/site-stats.json',
    `${JSON.stringify({ schemaVersion: '1.0.0', wasmWorldsCount: WASM_NAMES.length, wasmWorlds }, null, 2)}\n`,
  );

  writeFixtureFile(root, 'site/js/site.js', 'export const fixtureReady = true;\n');
  writeFixtureFile(root, 'scripts/fixture.mjs', 'export const fixtureScript = true;\n');
  writeFixtureFile(root, 'tools/fixture.mjs', 'export const fixtureTool = true;\n');

  for (const moduleName of ANDROID_MODULES) {
    writeFixtureFile(root, `android/${moduleName}/src/main/fixture.txt`, 'fixture module\n');
    if (moduleName === 'app') {
      writeFixtureFile(
        root,
        'android/app/proguard-rules.pro',
        '-keep class com.bloodaura.app.** { *; }\n',
      );
      writeFixtureFile(
        root,
        'android/app/build.gradle.kts',
        'android { buildTypes { release { isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") } } }\n',
      );
    } else {
      writeFixtureFile(
        root,
        `android/${moduleName}/consumer-rules.pro`,
        '-keep class com.bloodaura.** { *; }\n',
      );
      writeFixtureFile(
        root,
        `android/${moduleName}/build.gradle.kts`,
        'android { defaultConfig { consumerProguardFiles("consumer-rules.pro") } }\n',
      );
    }
  }

  writeFixtureFile(
    root,
    'android/feature-openai/src/main/kotlin/com/bloodaura/openai/PkceHelper.kt',
    [
      'package com.bloodaura.openai',
      '// PKCE S256 authorization flow',
      'class PkceHelper {',
      '    fun codeChallengeS256(codeVerifier: String): String = codeVerifier',
      '    const val CODE_CHALLENGE_METHOD = "S256"',
      '    const val CODE_CHALLENGE_FIELD = "code_challenge_method=S256"',
      '}',
      '',
    ].join('\n'),
  );

  writeFixtureFile(
    root,
    'android/core-xr/src/main/kotlin/com/bloodaura/core/connectivity/LanClipboardSync.kt',
    'class LanClipboardSync {\n    val transformation = "AES/GCM/NoPadding" // AES-256-GCM\n}\n',
  );
  writeFixtureFile(
    root,
    'android/core-xr/src/main/kotlin/com/bloodaura/core/connectivity/LanRemoteControlProtocol.kt',
    'class LanRemoteControlProtocol {\n    const val ALGORITHM = "HmacSHA256"\n}\n',
  );
  writeFixtureFile(
    root,
    'android/core-xr/src/main/kotlin/com/bloodaura/core/security/AuraProfileBackupEngine.kt',
    'class AuraProfileBackupEngine {\n    data class SecretExclusionAudit(val scrubbed: Int)\n    fun scrubSecrets(sections: Map<String, String>): Int = sections.size // scrub secret values\n}\n',
  );
  writeFixtureFile(
    root,
    'android/core-xr/src/main/kotlin/com/bloodaura/core/security/MultiUserBiometricVault.kt',
    '// BiometricPrompt integration\nclass MultiUserBiometricVault {\n    enum class BiometricLockState { UNLOCKED, BIOMETRIC_PENDING }\n}\n',
  );
  writeFixtureFile(
    root,
    'android/core-xr/src/main/kotlin/com/bloodaura/core/security/AuraPrivacyShield.kt',
    'class CameraPrivacyController {\n    val privacyLedActive = false\n    fun enforcePrivacyLed() = Unit // LED shield\n}\n',
  );
  writeFixtureFile(
    root,
    'android/feature-voice/src/main/kotlin/com/bloodaura/voice/journal/VoiceTranscriptJournal.kt',
    'class VoiceTranscriptJournal {\n    object TranscriptRedactor {\n        const val EMAIL_MASK = "[REDACTED_EMAIL]"\n        const val SSN_MASK = "[REDACTED_SSN]"\n    }\n}\n',
  );

  return root;
}

function failureMessage(result) {
  return result.checks
    .filter((check) => !check.passed)
    .map((check) => `${check.id}: ${check.detail}`)
    .join('; ');
}

test('live repository passes the security, privacy and supply-chain audit at 100/A+', () => {
  const result = runSecurityAudit();

  assert.equal(result.ok, true, `audit failed: ${failureMessage(result)}`);
  assert.equal(result.score, 100);
  assert.equal(result.grade, 'A+');
  assert.equal(result.checks.length, 16);
  assert.ok(result.checks.every((check) => check.ok && check.passed && check.status === 'pass'));

  assert.equal(result.summary.totalChecks, 16);
  assert.equal(result.summary.passedChecks, 16);
  assert.equal(result.summary.failedChecks, 0);
  assert.equal(result.summary.totalWeight, 100);
  assert.equal(result.summary.earnedWeight, 100);
  assert.equal(result.summary.ok, true);
  assert.equal(result.summary.grade, 'A+');
  assert.equal(Object.keys(result.summary.categories).length, 4);
  for (const category of Object.values(result.summary.categories)) {
    assert.equal(category.score, 100);
    assert.equal(category.failed, 0);
  }

  assert.equal(result.stats.npmRuntimeDeps, 0);
  assert.equal(result.stats.license, 'MIT');
  assert.equal(result.stats.wasmFiles, 12);
  assert.equal(result.stats.wasmMagicValid, 12);
  assert.equal(result.stats.wasmChecksumsVerified, 12);
  assert.equal(result.stats.androidModules, 8);
  assert.equal(result.stats.proguardModules, 8);
  assert.equal(result.stats.cryptoControlsPresent, 7);
  assert.equal(result.stats.secretHits, 0);
  assert.equal(result.stats.dynamicExecHits, 0);
  assert.equal(result.stats.strayBinaries, 0);
  assert.ok(result.stats.productionFilesScanned > 100);
  assert.ok(result.stats.siteJsFilesScanned > 10);
});

test('CLI --json prints a parseable 100/A+ report and --help/--strict work', () => {
  const jsonRun = runCli(['--json']);
  assert.equal(jsonRun.status, 0, `stderr: ${jsonRun.stderr}`);
  assert.equal(jsonRun.stderr, '');
  const parsed = JSON.parse(jsonRun.stdout);
  assert.equal(parsed.ok, true);
  assert.equal(parsed.score, 100);
  assert.equal(parsed.grade, 'A+');
  assert.equal(parsed.checks.length, 16);
  assert.equal(parsed.summary.passedChecks, 16);
  assert.equal(parsed.stats.wasmChecksumsVerified, 12);

  const helpRun = runCli(['--help']);
  assert.equal(helpRun.status, 0);
  assert.match(helpRun.stdout, /Usage:/);
  assert.match(helpRun.stdout, /--json/);
  assert.match(helpRun.stdout, /--strict/);
  assert.match(helpRun.stdout, /--help/);

  const strictRun = runCli(['--strict']);
  assert.equal(strictRun.status, 0, `stderr: ${strictRun.stderr}`);
  assert.match(strictRun.stdout, /100\/100/);
  assert.match(strictRun.stdout, /Grade A\+/);
  assert.match(strictRun.stdout, /16\/16 checks passed/);

  const badFlagRun = runCli(['--not-a-flag']);
  assert.equal(badFlagRun.status, 2);
});

test('synthetic fixture passes and injected hardcoded secret drops score and fails audit', (t) => {
  const root = makePassingFixture(t);
  const baseline = runSecurityAudit({ root });
  assert.equal(baseline.ok, true, `fixture baseline failed: ${failureMessage(baseline)}`);
  assert.equal(baseline.score, 100);
  assert.equal(baseline.grade, 'A+');

  const fakeSecret = ['sk', 'proj', 'AbCdEfGhIjKlMnOpQrStUvWxYz012345'].join('-');
  writeFixtureFile(
    root,
    'site/js/leaked.js',
    `export const leakedCredential = ${JSON.stringify(fakeSecret)};\n`,
  );

  const result = runSecurityAudit({ root });
  assert.equal(result.ok, false);
  assert.ok(result.score < baseline.score, `expected score drop from ${baseline.score}, got ${result.score}`);
  assert.ok(result.score >= 0 && result.score <= 100);
  assert.notEqual(result.grade, 'A+');
  const secretCheck = result.checks.find((check) => check.id === 'hygiene.no-hardcoded-secrets');
  assert.ok(secretCheck);
  assert.equal(secretCheck.passed, false);
  assert.equal(result.stats.secretHits, 1);
  assert.match(secretCheck.detail, /site\/js\/leaked\.js:1/);

  const cliRun = runCli(['--root', root, '--json']);
  assert.equal(cliRun.status, 1);
  const parsed = JSON.parse(cliRun.stdout);
  assert.equal(parsed.ok, false);
  assert.equal(parsed.score, result.score);
  assert.equal(parsed.stats.secretHits, 1);
});

test('corrupted WASM magic drops score and fails audit', (t) => {
  const root = makePassingFixture(t);
  const baseline = runSecurityAudit({ root });
  assert.equal(baseline.ok, true, `fixture baseline failed: ${failureMessage(baseline)}`);
  assert.equal(baseline.score, 100);

  const wasmPath = join(root, 'site', 'xr', 'aura-beats.wasm');
  const bytes = readFileSync(wasmPath);
  bytes[0] = 0x01; // break the \0asm magic while leaving file size unchanged
  writeFileSync(wasmPath, bytes);

  const result = runSecurityAudit({ root });
  assert.equal(result.ok, false);
  assert.ok(result.score < baseline.score, `expected score drop from ${baseline.score}, got ${result.score}`);
  assert.notEqual(result.grade, 'A+');
  assert.equal(result.stats.wasmMagicValid, 11);
  assert.equal(result.stats.wasmChecksumsVerified, 11);

  const headerCheck = result.checks.find((check) => check.id === 'supply.wasm-headers');
  const checksumCheck = result.checks.find((check) => check.id === 'supply.wasm-checksums');
  assert.ok(headerCheck);
  assert.ok(checksumCheck);
  assert.equal(headerCheck.passed, false);
  assert.equal(checksumCheck.passed, false);
  assert.match(headerCheck.detail, /aura-beats\.wasm/);
});
