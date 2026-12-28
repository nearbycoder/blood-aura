// Cross-stack single-source-of-truth conformance suite for Blood Aura.
//
// Verifies that the canonical protocol (`shared/protocol/aura_commands.json`),
// Kotlin command models, OpenAI tool definitions, the web mirror/assets,
// documentation, XREAL Aura hardware constants, the NeuTTS Mini 1 catalog,
// and secret hygiene all agree.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { extname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as siteProtocol from '../site/js/protocol-data.js';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const read = (rel) => readFileSync(join(ROOT, rel), 'utf8');
const protocol = JSON.parse(read('shared/protocol/aura_commands.json'));
const protocolCommandNames = protocol.commands.map((command) => command.name);
const protocolModeIds = protocol.modes.map((mode) => mode.id);

const sorted = (values) => [...values].sort();

// ═══════════════════════════════════════════════════════════════════════════
// 1. Canonical protocol
// ═══════════════════════════════════════════════════════════════════════════

test('Android account requests identify the published app version', () => {
  const { version } = JSON.parse(read('package.json'));
  const auth = read('android/feature-openai/src/main/kotlin/com/bloodaura/openai/OpenAiAuthConfig.kt');
  const userAgent = auth.match(/const val USER_AGENT = "([^"]+)"/)?.[1];
  assert.equal(userAgent?.split(' ')[0], `blood-aura/${version}`);
});

test('canonical shared protocol defines 24 commands and 5 modes', () => {
  assert.equal(protocol.schemaVersion, '1.0.0');
  assert.equal(protocol.commands.length, 24);
  assert.equal(protocol.modes.length, 5);
  assert.equal(new Set(protocolCommandNames).size, 24);
  assert.equal(new Set(protocolModeIds).size, 5);
  assert.deepEqual(protocolModeIds, [
    'command_center',
    'imax_cinema',
    'hyper_gaming',
    'focus_pod',
    'spatial_party',
  ]);
});

// ═══════════════════════════════════════════════════════════════════════════
// 2. Kotlin source of truth (AuraCommand.kt + AuraEnums.kt)
// ═══════════════════════════════════════════════════════════════════════════

function parseKotlinCommandClasses(source) {
  const parsed = [];
  const sectionRe = /\/\*\*\s*(\d+)\.\s*`([a-z0-9_]+)`\s*\*\/\s*([\s\S]*?)(?=\/\*\*)/g;
  let match;
  while ((match = sectionRe.exec(source))) {
    const [, indexText, documentedName, block] = match;
    const nameMatch = block.match(/override val name: String get\(\) = "([^"]+)"/);
    const paramsMatch = block.match(/data class \w+\(([\s\S]*?)\)\s*:\s*AuraCommand/);
    const properties = [];
    if (paramsMatch) {
      const paramRe = /(?:@kotlinx\.serialization\.SerialName\("([^"]+)"\)\s*)?val\s+(\w+)\s*:\s*([A-Za-z0-9_?.<>]+)(\s*=\s*[^,\n]+)?/g;
      let param;
      while ((param = paramRe.exec(paramsMatch[1]))) {
        properties.push({
          name: param[1] ?? param[2],
          required: !param[4],
        });
      }
    }
    parsed.push({
      index: Number(indexText),
      documentedName,
      name: nameMatch?.[1] ?? null,
      properties,
    });
  }
  return parsed;
}

test('Kotlin AuraCommand.kt catalog, @SerialName models, parameters and modes match the canonical protocol', () => {
  const source = read('android/core-xr/src/main/kotlin/com/bloodaura/core/protocol/AuraCommand.kt');
  const enums = read('android/core-xr/src/main/kotlin/com/bloodaura/core/protocol/AuraEnums.kt');

  const catalogStart = source.indexOf('object AuraCommandCatalog');
  assert.ok(catalogStart >= 0, 'AuraCommandCatalog exists');
  const catalog = source.slice(catalogStart);
  const namesBlock = catalog.match(/val NAMES: List<String> = listOf\(([\s\S]*?)\n\s*\)/);
  assert.ok(namesBlock, 'AuraCommandCatalog.NAMES list exists');
  const catalogNames = [...namesBlock[1].matchAll(/"([^"]+)"/g)].map((match) => match[1]);
  assert.equal(catalogNames.length, 24);
  assert.deepEqual(catalogNames, protocolCommandNames);

  assert.ok(
    catalog.includes(`const val SCHEMA_VERSION: String = "${protocol.schemaVersion}"`),
    'AuraCommandCatalog.SCHEMA_VERSION equals protocol.schemaVersion',
  );

  const classes = parseKotlinCommandClasses(source);
  assert.equal(classes.length, 24, 'one modeled Kotlin command per protocol command');
  assert.deepEqual(classes.map((entry) => entry.index), Array.from({ length: 24 }, (_, i) => i + 1));

  for (const command of protocol.commands) {
    const entry = classes.find((candidate) => candidate.documentedName === command.name);
    assert.ok(entry, `Kotlin command model for ${command.name}`);
    assert.equal(entry.name, command.name, `${command.name} override val name`);
    const expectedProps = Object.keys(command.parameters.properties);
    assert.deepEqual(
      entry.properties.map((prop) => prop.name),
      expectedProps,
      `${command.name} serialized parameter keys`,
    );
    const expectedRequired = command.parameters.required ?? [];
    assert.deepEqual(
      entry.properties.filter((prop) => prop.required).map((prop) => prop.name),
      expectedRequired,
      `${command.name} required constructor parameters`,
    );
  }

  // AuraMode enum in AuraEnums.kt owns the 5 mode @SerialName/wire values.
  const modeStart = enums.indexOf('enum class AuraMode');
  assert.ok(modeStart >= 0, 'AuraMode enum exists');
  const modeEnd = enums.indexOf('companion object', modeStart);
  const modeBlock = enums.slice(modeStart, modeEnd);
  const serialNames = [...modeBlock.matchAll(/@SerialName\("([^"]+)"\)/g)].map((match) => match[1]);
  const wireNames = [...modeBlock.matchAll(/wire = "([^"]+)"/g)].map((match) => match[1]);
  assert.deepEqual(serialNames, protocolModeIds);
  assert.deepEqual(wireNames, protocolModeIds);
  assert.deepEqual(
    [...modeBlock.matchAll(/label = "([^"]+)"/g)].map((match) => match[1]),
    protocol.modes.map((mode) => mode.label),
  );
  assert.deepEqual(
    [...modeBlock.matchAll(/defaultDimming = (\d+)/g)].map((match) => Number(match[1])),
    protocol.modes.map((mode) => mode.defaultDimming),
  );
  assert.deepEqual(
    [...modeBlock.matchAll(/targetRefreshHz = (\d+)/g)].map((match) => Number(match[1])),
    protocol.modes.map((mode) => mode.targetRefreshHz),
  );
  assert.deepEqual(
    [...modeBlock.matchAll(/curvatureDeg = ([\d.]+)f/g)].map((match) => Number(match[1])),
    protocol.modes.map((mode) => mode.curvatureDeg),
  );
});

// ═══════════════════════════════════════════════════════════════════════════
// 3. OpenAI tool definitions (Android feature-openai)
// ═══════════════════════════════════════════════════════════════════════════

test('Kotlin AuraToolDefinitions.kt embeds the exact canonical protocol and exposes all 24 tools', () => {
  const source = read('android/feature-openai/src/main/kotlin/com/bloodaura/openai/AuraToolDefinitions.kt');

  const countMatch = source.match(/const val COMMAND_COUNT: Int = (\d+)/);
  assert.ok(countMatch, 'COMMAND_COUNT constant exists');
  assert.equal(Number(countMatch[1]), protocol.commands.length);

  const embeddedMatch = source.match(/internal const val COMMANDS_JSON: String = """([\s\S]*?)"""/);
  assert.ok(embeddedMatch, 'COMMANDS_JSON embedded protocol exists');
  const embedded = JSON.parse(embeddedMatch[1]);
  assert.deepEqual(embedded, protocol, 'embedded JSON matches shared/protocol/aura_commands.json verbatim');

  const promptMatch = source.match(/const val SYSTEM_PROMPT_BASE: String = """([\s\S]*?)"""/);
  assert.ok(promptMatch, 'SYSTEM_PROMPT_BASE exists');
  for (const name of protocolCommandNames) {
    assert.ok(
      promptMatch[1].includes(name),
      `system prompt references protocol command ${name}`,
    );
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 4. Web mirror, static asset and live simulator data
// ═══════════════════════════════════════════════════════════════════════════

test('web protocol-data.js and site/assets/aura_commands.json mirror the canonical protocol', () => {
  const asset = JSON.parse(read('site/assets/aura_commands.json'));
  assert.deepEqual(asset, protocol, 'site/assets/aura_commands.json matches canonical JSON');

  assert.equal(siteProtocol.PROTOCOL_VERSION, protocol.schemaVersion);
  assert.equal(siteProtocol.COMMANDS.length, 24);
  assert.deepEqual(siteProtocol.COMMAND_NAMES, protocolCommandNames);
  for (const command of protocol.commands) {
    const local = siteProtocol.COMMAND_BY_NAME[command.name];
    assert.ok(local, `site command ${command.name} exists`);
    assert.equal(local.category, command.category, `${command.name} category`);
    assert.equal(local.description, command.description, `${command.name} description`);
  }

  assert.equal(siteProtocol.MODES.length, 5);
  assert.deepEqual(siteProtocol.MODES.map((mode) => mode.id), protocolModeIds);
  for (const mode of protocol.modes) {
    const local = siteProtocol.MODE_BY_ID[mode.id];
    assert.ok(local, `site mode ${mode.id} exists`);
    assert.equal(local.label, mode.label, `${mode.id} label`);
    assert.equal(local.defaultDimming, mode.defaultDimming, `${mode.id} defaultDimming`);
    assert.equal(local.targetRefreshHz, mode.targetRefreshHz, `${mode.id} targetRefreshHz`);
    assert.equal(local.curvatureDeg, mode.curvatureDeg, `${mode.id} curvatureDeg`);
    assert.equal(local.description, mode.description, `${mode.id} description`);
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 5. Documentation & Blood XR command engine references
// ═══════════════════════════════════════════════════════════════════════════

test('documentation and xr-engine reference the 24 commands, 5 modes and canonical protocol', () => {
  const readme = read('README.md');
  const architecture = read('docs/ARCHITECTURE.md');
  const specs = read('docs/SPECS_XREAL_AURA.md');
  const voiceGuide = read('docs/VOICE_AND_OPENAI.md');

  assert.match(readme, /aura_commands\.json/, 'README links canonical protocol');
  assert.match(readme, /24 spatial tool commands/, 'README states 24 commands');
  assert.match(readme, /5 Instant Spatial Modes/, 'README states 5 modes');
  for (const mode of protocol.modes) {
    assert.ok(readme.includes(`**${mode.label}**`), `README documents mode ${mode.label}`);
  }

  assert.match(architecture, /shared\/protocol\/aura_commands\.json/, 'architecture names canonical protocol');
  assert.match(architecture, /5 workspace modes/, 'architecture states 5 modes');
  assert.match(architecture, /24 AI\/voice\/hand spatial commands/, 'architecture states 24 commands');

  assert.match(specs, /XREAL Aura/, 'hardware spec doc names XREAL Aura');
  assert.match(voiceGuide, /24 Blood Aura commands/, 'voice guide states 24 commands');
  assert.match(voiceGuide, /AuraCommandBus \(24 commands\)/, 'voice guide diagram states 24 commands');

  // The live Blood XR command parser understands all 5 protocol mode ids.
  const commandsBlood = read('xr-engine/commands.blood');
  for (const modeId of protocolModeIds) {
    assert.ok(commandsBlood.includes(`"${modeId}"`), `xr-engine/commands.blood recognizes mode ${modeId}`);
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 6. XREAL Aura real hardware specs
// ═══════════════════════════════════════════════════════════════════════════

function kotlinNumericConst(source, name) {
  const match = source.match(
    new RegExp(`const val\\s+${name}\\s*:\\s*[A-Za-z]+\\s*=\\s*([0-9_]+(?:\\.[0-9]+)?)f?`),
  );
  assert.ok(match, `Kotlin constant ${name} exists`);
  return Number(match[1].replace(/_/g, ''));
}

test('XREAL Aura hardware specs (70°, 1920×1200, 120 Hz, 1050 nits, 48 TOPS, 32 PPD) agree across Kotlin, docs and site', () => {
  const profile = read('android/core-xr/src/main/kotlin/com/bloodaura/core/hardware/AuraHardwareProfile.kt');
  const kotlin = {
    fovDeg: kotlinNumericConst(profile, 'FOV_DIAGONAL_DEG'),
    width: kotlinNumericConst(profile, 'RESOLUTION_PER_EYE_W'),
    height: kotlinNumericConst(profile, 'RESOLUTION_PER_EYE_H'),
    refreshHz: kotlinNumericConst(profile, 'MAX_REFRESH_HZ'),
    peakNits: kotlinNumericConst(profile, 'PEAK_NITS'),
    tops: kotlinNumericConst(profile, 'SNAPDRAGON_TOPS'),
    ppd: kotlinNumericConst(profile, 'PPD'),
  };
  assert.deepEqual(kotlin, {
    fovDeg: 70,
    width: 1920,
    height: 1200,
    refreshHz: 120,
    peakNits: 1050,
    tops: 48,
    ppd: 32,
  });

  const docs = read('docs/SPECS_XREAL_AURA.md');
  assert.match(docs, /70\s*°\s*diagonal FOV/i);
  assert.match(docs, /1920\s*[×xX]\s*1200/);
  assert.match(docs, /120\s*Hz/);
  assert.match(docs, /1050\s*nits/i);
  assert.match(docs, /48\s*TOPS/);
  assert.match(docs, /32\s*PPD/);

  const site = read('site/index.html');
  assert.match(site, /70\s*°\s*FOV/);
  assert.match(site, /1920\s*[×xX]\s*1200/);
  assert.match(site, /120\s*Hz/);
  assert.match(site, /1050\s*nits/i);
  assert.match(site, /48\s*TOPS/);
  assert.match(site, /32\s*PPD/);
});

// ═══════════════════════════════════════════════════════════════════════════
// 7. NeuTTS Mini 1 catalog (22 voices / 9 languages / 24000 Hz)
// ═══════════════════════════════════════════════════════════════════════════

test('NeuTTS Mini 1 catalog agrees between NeuTtsCatalog.kt and site/js/protocol-data.js (22 voices, 9 languages, 24000 Hz)', () => {
  const catalogSource = read('android/native-neutts/src/main/kotlin/com/bloodaura/neutts/NeuTtsCatalog.kt');

  const kotlinVoices = [...catalogSource.matchAll(/NeuTtsVoice\("([^"]+)",\s*"([^"]+)",\s*"([^"]+)"/g)].map(
    (match) => ({ id: match[1], displayName: match[2], language: match[3] }),
  );
  assert.equal(kotlinVoices.length, 22, 'NeuTtsCatalog.kt defines 22 stock voices');
  assert.equal(new Set(kotlinVoices.map((voice) => voice.id)).size, 22, 'Kotlin voice ids are unique');

  const kotlinLanguages = [...catalogSource.matchAll(/NeuTtsLanguage\("([^"]+)",\s*"([^"]+)"/g)].map(
    (match) => ({ code: match[1], base: match[2] }),
  );
  assert.equal(kotlinLanguages.length, 10, 'NeuTtsCatalog.kt defines 9 languages + en-GB locale');

  const baseListMatch = catalogSource.match(/val baseLanguageCodes: List<String> = listOf\(([\s\S]*?)\)/);
  assert.ok(baseListMatch, 'baseLanguageCodes list exists');
  const baseCodes = [...baseListMatch[1].matchAll(/"([^"]+)"/g)].map((match) => match[1]);
  assert.equal(baseCodes.length, 9);
  assert.equal(new Set(baseCodes).size, 9, '9 unique base-language codes');
  assert.ok(catalogSource.includes('fun availableStockVoiceCount(): Int = voices.size'));
  assert.ok(catalogSource.includes('fun supportedLanguageCount(): Int = baseLanguageCodes.size'));

  // Site mirror: 22 unique voices across the same 9 languages / 10 locales.
  assert.equal(siteProtocol.VOICES.length, 22, 'site exposes 22 NeuTTS voices');
  assert.equal(new Set(siteProtocol.VOICES.map((voice) => voice.id)).size, 22, 'site voice ids are unique');
  assert.equal(siteProtocol.LANGUAGES.length, 9, 'site exposes 9 languages');
  assert.equal(siteProtocol.LOCALES.length, 10, 'site exposes 10 locales');
  assert.deepEqual(sorted(baseCodes), sorted(siteProtocol.LANGUAGES.map((language) => language.id)));

  const kotlinLocales = kotlinLanguages.map((language) => language.code);
  assert.deepEqual(sorted(kotlinLocales), sorted(siteProtocol.LOCALES));

  for (const voice of kotlinVoices) {
    assert.ok(baseCodes.includes(voice.language), `Kotlin voice ${voice.id} uses a supported base language`);
  }
  for (const voice of siteProtocol.VOICES) {
    assert.ok(siteProtocol.LOCALES.includes(voice.locale), `site voice ${voice.id} uses a supported locale`);
  }
  assert.deepEqual(
    sorted([...new Set(kotlinVoices.map((voice) => voice.language))]),
    sorted([...new Set(siteProtocol.VOICES.map((voice) => siteProtocol.voiceLanguage(voice)))]),
  );

  // Signature voices shared by both catalogs.
  for (const id of ['amelia', 'oscar', 'camille', 'haruka', 'lena', 'minji', 'mei']) {
    assert.ok(kotlinVoices.some((voice) => voice.id === id), `Kotlin catalog includes ${id}`);
    assert.ok(siteProtocol.VOICE_BY_ID[id], `site catalog includes ${id}`);
  }

  // 24000 Hz mono PCM sample rate across native bridge, C ABI fallback and docs.
  const bridge = read('android/native-neutts/src/main/kotlin/com/bloodaura/neutts/NeuTtsNativeBridge.kt');
  const fallbackHeader = read('android/native-neutts/src/main/cpp/fallback_include/neutts.h');
  const bridgeRateMatch = bridge.match(/const val SAMPLE_RATE: Int = ([\d_]+)/);
  assert.ok(bridgeRateMatch, 'NeuTtsNativeBridge.SAMPLE_RATE exists');
  assert.equal(Number(bridgeRateMatch[1].replace(/_/g, '')), 24000);
  const cRateMatch = fallbackHeader.match(/#define\s+NEUTTS_SAMPLE_RATE\s+(\d+)/);
  assert.ok(cRateMatch, 'NEUTTS_SAMPLE_RATE macro exists');
  assert.equal(Number(cRateMatch[1]), 24000);
  assert.match(read('README.md'), /24\s*kHz/i);
  assert.match(read('docs/ARCHITECTURE.md'), /24\s*kHz/i);
  assert.match(read('docs/VOICE_AND_OPENAI.md'), /24\s*kHz/i);

  // Site marketing copy matches the 22 voices / 9 languages catalog.
  const siteHtml = read('site/index.html');
  assert.match(siteHtml, /22 built-in NeuTTS Mini 1 voices/i);
  assert.match(siteHtml, /9 languages/i);
});

// ═══════════════════════════════════════════════════════════════════════════
// 8. Secret hygiene — no hardcoded API keys / HF tokens / OpenAI secrets
// ═══════════════════════════════════════════════════════════════════════════

const BINARY_EXTENSIONS = new Set([
  '.wasm', '.so', '.a', '.o', '.bin', '.jar', '.aar', '.gguf', '.mtv',
  '.png', '.jpg', '.jpeg', '.gif', '.webp', '.ico', '.svgz',
  '.ttf', '.otf', '.woff', '.woff2', '.mp3', '.ogg', '.wav', '.pdf', '.zip', '.gz',
]);

const SECRET_PATTERNS = [
  { label: 'OpenAI API key (sk-)', re: /\bsk-[A-Za-z0-9_-]{10,}\b/g },
  { label: 'Hugging Face token (hf_)', re: /\bhf_[A-Za-z0-9]{8,}\b/g },
  { label: 'GitHub token', re: /\bgh[pousr]_[A-Za-z0-9]{20,}\b/g },
  { label: 'AWS access key', re: /\bAKIA[0-9A-Z]{16}\b/g },
  { label: 'Google API key', re: /\bAIza[0-9A-Za-z_-]{35}\b/g },
  { label: 'Slack token', re: /\bxox[baprs]-[A-Za-z0-9-]{10,}\b/g },
];

function walkFiles(dir) {
  const files = [];
  if (!existsSync(dir)) return files;
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    if (entry.name === 'node_modules' || entry.name === '.git' || entry.name === 'build') continue;
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      files.push(...walkFiles(full));
    } else if (entry.isFile()) {
      files.push(full);
    }
  }
  return files;
}

test('no hardcoded API keys, Hugging Face tokens (hf_) or OpenAI secrets (sk-) exist in source trees', () => {
  const scanRoots = ['android', 'site', 'xr-engine', 'tools', 'scripts'];
  for (const required of ['android', 'site', 'xr-engine', 'tools']) {
    assert.ok(existsSync(join(ROOT, required)), `${required}/ exists`);
  }

  const findings = [];
  let scanned = 0;
  for (const rootName of scanRoots) {
    for (const file of walkFiles(join(ROOT, rootName))) {
      if (BINARY_EXTENSIONS.has(extname(file).toLowerCase())) continue;
      const content = readFileSync(file, 'utf8');
      if (content.includes('\u0000')) continue;
      scanned += 1;
      for (const { label, re } of SECRET_PATTERNS) {
        re.lastIndex = 0;
        let match;
        while ((match = re.exec(content))) {
          const line = content.slice(0, match.index).split('\n').length;
          findings.push(`${relative(ROOT, file)}:${line} ${label}: ${match[0].slice(0, 12)}…`);
        }
      }
    }
  }
  assert.ok(scanned > 100, `expected to scan source trees (scanned ${scanned} files)`);
  assert.deepEqual(findings, [], `hardcoded secrets found:\n${findings.join('\n')}`);
});
