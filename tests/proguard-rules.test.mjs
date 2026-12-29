import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '..');
const androidRoot = path.join(repoRoot, 'android');

const LIBRARY_MODULES = [
  'core-ui',
  'core-xr',
  'feature-workspace',
  'feature-openai',
  'feature-voice',
  'native-neutts',
  'native-bloodxr',
];

const EXPECTED_PRO_FILES = [
  path.join('app', 'proguard-rules.pro'),
  ...LIBRARY_MODULES.map((module) => path.join(module, 'consumer-rules.pro')),
].sort();

// ProGuard / R8 directives (without the leading dash). A rule may carry
// comma-separated modifiers (e.g. -keep,includedescriptorclasses), so callers
// validate the first token only.
const VALID_DIRECTIVES = new Set([
  'keep',
  'keepclassmembers',
  'keepclasseswithmembers',
  'keepnames',
  'keepclassmembernames',
  'keepclasseswithmembernames',
  'keepcodemembers',
  'keepdirectories',
  'keepattributes',
  'keeppackagenames',
  'keepparameternames',
  'dontwarn',
  'dontnote',
  'dontobfuscate',
  'dontoptimize',
  'dontshrink',
  'dontpreverify',
  'dontcompress',
  'dontusemixedcaseclassnames',
  'dontskipnonpubliclibraryclasses',
  'dontskipnonpubliclibraryclassmembers',
  'assumenosideeffects',
  'assumenoexternalsideeffects',
  'assumenoescapingparameters',
  'assumenoexternalreturnvalues',
  'assumevalues',
  'renamesourcefileattribute',
  'optimizations',
  'optimizationpasses',
  'allowaccessmodification',
  'mergeinterfacesaggressively',
  'repackageclasses',
  'flattenpackagehierarchy',
  'adaptresourcefilenames',
  'adaptresourcefilecontents',
  'include',
  'basedirectory',
  'injars',
  'outjars',
  'libraryjars',
  'dynamic',
  'printmapping',
  'printseeds',
  'printusage',
  'printconfiguration',
  'verbose',
  'ignorewarnings',
  'skipnonpubliclibraryclasses',
  'skipnonpubliclibraryclassmembers',
  'overloadaggressively',
  'useuniqueclassmembernames',
  'target',
  'android',
  'addconfigurationdebugging',
]);

function walkProFiles(dir) {
  const results = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.name === 'build' || entry.name === '.gradle') continue;
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      results.push(...walkProFiles(full));
    } else if (entry.isFile() && entry.name.endsWith('.pro')) {
      results.push(full);
    }
  }
  return results;
}

function stripComments(source) {
  return source
    .split(/\r?\n/)
    .map((line) => {
      const hash = line.indexOf('#');
      return hash === -1 ? line : line.slice(0, hash);
    })
    .join('\n');
}

function readPro(relPath) {
  const full = path.join(androidRoot, relPath);
  assert.ok(fs.existsSync(full), `missing ProGuard file: android/${relPath}`);
  const text = fs.readFileSync(full, 'utf8');
  assert.ok(text.trim().length > 0, `ProGuard file is empty: android/${relPath}`);
  return { full, text };
}

const allProFiles = walkProFiles(androidRoot);
const relProFiles = allProFiles
  .map((full) => path.relative(androidRoot, full))
  .sort();

test('all 8 ProGuard/R8 files exist and are non-empty', () => {
  assert.deepEqual(relProFiles, EXPECTED_PRO_FILES);
  assert.equal(relProFiles.length, 8);
  for (const rel of relProFiles) {
    readPro(rel);
  }
});

test('every .pro file has balanced braces', () => {
  for (const rel of relProFiles) {
    const { text } = readPro(rel);
    const cleaned = stripComments(text);
    let depth = 0;
    for (let i = 0; i < cleaned.length; i += 1) {
      const ch = cleaned[i];
      if (ch === '{') depth += 1;
      if (ch === '}') {
        depth -= 1;
        assert.ok(depth >= 0, `unmatched '}' in android/${rel} at offset ${i}`);
      }
    }
    assert.equal(depth, 0, `unbalanced braces in android/${rel} (final depth ${depth})`);
  }
});

test('directives outside blocks use valid ProGuard/R8 prefixes', () => {
  for (const rel of relProFiles) {
    const { text } = readPro(rel);
    const lines = stripComments(text).split(/\r?\n/);
    let depth = 0;
    lines.forEach((rawLine, index) => {
      const line = rawLine.trim();
      if (line.length > 0 && depth === 0) {
        assert.ok(
          line.startsWith('-'),
          `android/${rel}:${index + 1} outside block must start with a directive: ${line}`,
        );
        const token = line.split(/\s+/)[0];
        const directive = token.slice(1).split(',')[0];
        assert.ok(
          VALID_DIRECTIVES.has(directive),
          `android/${rel}:${index + 1} invalid directive prefix: ${token}`,
        );
      }
      for (const ch of line) {
        if (ch === '{') depth += 1;
        if (ch === '}') depth -= 1;
      }
    });
  }
});

function assertPreservesNativeMethods(relPath, jniClass) {
  const { text } = readPro(relPath);
  const cleaned = stripComments(text);
  assert.match(
    cleaned,
    new RegExp(`-keep[\\w,]*\\s+(?:class|interface)\\s+${jniClass.replace(/\./g, '\\.')}\\b`),
    `android/${relPath} must keep JNI class ${jniClass}`,
  );
  const explicitNative = /native\s+<methods>\s*;/.test(cleaned);
  const wildcardKeep = new RegExp(
    `-keep[\\w,]*\\s+(?:class|interface)\\s+${jniClass.replace(/\./g, '\\.')}\\s*\\{\\s*\\*\\s*;`,
  ).test(cleaned);
  assert.ok(
    explicitNative || wildcardKeep,
    `android/${relPath} must preserve native methods (native <methods>; or wildcard { *; })`,
  );
}

test('native-neutts and native-bloodxr consumer rules preserve native methods', () => {
  assertPreservesNativeMethods(
    path.join('native-neutts', 'consumer-rules.pro'),
    'com.bloodaura.neutts.NeuTtsJni',
  );
  assertPreservesNativeMethods(
    path.join('native-bloodxr', 'consumer-rules.pro'),
    'com.bloodaura.bloodxr.BloodXrEngineBridge',
  );
});

test('workspace keeps persisted data without exposing the whole implementation to R8 as entry points', () => {
  const { text } = readPro(path.join('feature-workspace', 'consumer-rules.pro'));
  const rules = stripComments(text);
  assert.match(rules, /-keep\s+@kotlinx\.serialization\.Serializable\s+class\s+com\.bloodaura\.workspace\.\*\*/);
  assert.match(rules, /com\.bloodaura\.workspace\.\*\*\$\$serializer/);
  assert.doesNotMatch(rules, /-keep\s+class\s+com\.bloodaura\.workspace\.\*\*\s*\{/);
});

test('app/proguard-rules.pro keeps app manifest components', () => {
  const { text } = readPro(path.join('app', 'proguard-rules.pro'));
  const cleaned = stripComments(text);
  assert.match(cleaned, /-keep\b[^\n]*\bcom\.bloodaura\.app\.MainActivity\b/);
  assert.match(cleaned, /-keep\b[^\n]*\bcom\.bloodaura\.app\.BloodAuraApplication\b/);
  for (const base of [
    'android.app.Activity',
    'android.app.Service',
    'android.content.BroadcastReceiver',
    'android.content.ContentProvider',
  ]) {
    assert.match(
      cleaned,
      new RegExp(
        `-keep\\b[^\\n]*com\\.bloodaura\\.app\\.\\*\\*\\s+extends\\s+${base.replace(/\./g, '\\.')}`,
      ),
      `app rules must keep com.bloodaura.app.** extending ${base}`,
    );
  }
});

test('app/proguard-rules.pro strips verbose Log.v and Log.d in release', () => {
  const { text } = readPro(path.join('app', 'proguard-rules.pro'));
  const cleaned = stripComments(text);
  const blockMatch = cleaned.match(
    /-assumenosideeffects\s+class\s+android\.util\.Log\s*\{([\s\S]*?)\}/,
  );
  assert.ok(blockMatch, 'app rules must contain an -assumenosideeffects block for android.util.Log');
  const block = blockMatch[1];
  assert.match(block, /\bv\s*\(\.\.\.\)\s*;/, 'must strip Log.v');
  assert.match(block, /\bd\s*\(\.\.\.\)\s*;/, 'must strip Log.d');
  assert.doesNotMatch(cleaned, /-dontoptimize\b/, 'Log stripping requires optimization');
});

test('app/proguard-rules.pro keeps crash attributes, serialization, XR and JNI rules', () => {
  const { text } = readPro(path.join('app', 'proguard-rules.pro'));
  const cleaned = stripComments(text);

  const keepAttributes = [...cleaned.matchAll(/^-keepattributes\s+(.+)$/gm)]
    .map((match) => match[1])
    .join(',');
  assert.match(keepAttributes, /\bSourceFile\b/);
  assert.match(keepAttributes, /\bLineNumberTable\b/);

  assert.match(cleaned, /-keep[^\n]*kotlinx\.serialization\.(Serializable|Serializer|KSerializer)/);
  assert.match(cleaned, /-keep[^\n]*\$\$serializer\b/);
  assert.match(cleaned, /KSerializer serializer\(\.\.\.\);/);

  assert.match(cleaned, /-keep[^\n]*\bandroidx\.xr\.\*\*/);
  assert.match(cleaned, /-keep[^\n]*\borg\.khronos\.openxr\.\*\*/);
  assert.match(cleaned, /-keep[^\n]*\bcom\.android\.extensions\.xr\.\*\*/);

  assert.match(
    cleaned,
    /-keepclasseswithmembernames\s+class\s+com\.bloodaura\.\*\*\s*\{\s*native\s+<methods>\s*;\s*\}/,
  );
});

test('all library modules declare consumerProguardFiles in build.gradle.kts', () => {
  for (const module of LIBRARY_MODULES) {
    const gradlePath = path.join(androidRoot, module, 'build.gradle.kts');
    assert.ok(fs.existsSync(gradlePath), `missing build.gradle.kts for :${module}`);
    const gradle = fs.readFileSync(gradlePath, 'utf8');
    assert.match(
      gradle,
      /consumerProguardFiles\s*\(\s*["']consumer-rules\.pro["']\s*\)/,
      `:${module} build.gradle.kts must declare consumerProguardFiles("consumer-rules.pro")`,
    );
    const consumerPath = path.join(androidRoot, module, 'consumer-rules.pro');
    assert.ok(fs.existsSync(consumerPath), `missing consumer-rules.pro for :${module}`);
  }
});
