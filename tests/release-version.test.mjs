import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = name => readFileSync(new URL('../' + name, import.meta.url), 'utf8');
const { version } = JSON.parse(read('package.json'));

test('Android, account requests, offline caches and release notes identify the same build', () => {
  const gradle = read('android/app/build.gradle.kts');
  assert.equal(gradle.match(/versionName = "([^"]+)"/)?.[1], version);
  assert.ok(Number(gradle.match(/versionCode = (\d+)/)?.[1]) >= 3, 'must upgrade Android build 2');
  const auth = read('android/feature-openai/src/main/kotlin/com/bloodaura/openai/OpenAiAuthConfig.kt');
  assert.ok(auth.includes('blood-aura/' + version + ' (Android XR)'));
  assert.ok(read('site/sw.js').includes("const RELEASE = 'v" + version + "'"));
  assert.ok(read('CHANGELOG.md').includes('## [' + version + ']'));
  assert.ok(read('docs/RELEASE_NOTES_V1.md').startsWith('# Blood Aura v' + version + '\n'));
});
