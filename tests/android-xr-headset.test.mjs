// OpenXR lifecycle of the native Android headset renderer, checked against a mock runtime.
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cpSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const has = (command) => spawnSync(command, ['--version'], { stdio: 'ignore' }).status === 0;

test('headset OpenXR lifecycle keeps session state, recenter spaces and aborted frames correct',
  (t) => {
    const required = process.env.AURA_REQUIRE_RENDERER === '1';
    const unavailable = (reason) => required ? assert.fail(reason) : t.skip(reason);
    if (!has('g++')) return unavailable('needs g++');
    const work = mkdtempSync(path.join(tmpdir(), 'aura-xr-lifecycle-'));
    t.after(() => rmSync(work, { recursive: true, force: true }));

    const probe = spawnSync('g++', ['-std=c++20', '-x', 'c++', '-', '-o', path.join(work, 'probe')], {
      input: `#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>
#if !defined(XR_EXT_hand_interaction) || !defined(XR_EXT_local_floor)
#error OpenXR headers need XR_EXT_hand_interaction and XR_EXT_local_floor
#endif
int main() {}`,
      encoding: 'utf8',
    });
    if (probe.status !== 0) return unavailable(`needs EGL, GLES and OpenXR headers: ${probe.stderr}`);

    const cpp = path.join(ROOT, 'android/native-bloodxr/src/main/cpp');
    cpSync(path.join(cpp, 'abi.h'), path.join(work, 'abi.h'));
    cpSync(path.join(cpp, 'render/xr_headset.hpp'), path.join(work, 'render/xr_headset.hpp'));
    cpSync(path.join(cpp, 'render/xr_headset.cpp'), path.join(work, 'render/xr_headset.cpp'));
    writeFileSync(path.join(work, 'render/world_module.hpp'), `#pragma once
#include <cstdint>
#include <string>
namespace aura::render {
class WorldRenderer;
class WorldModule {
 public:
  float *input();
  void clear_events();
  bool step(double dt);
  bool sync(WorldRenderer &renderer);
  const std::string &error() const;
  uint32_t event_count() const;
  const uint32_t *events() const;
};
}
`);
    writeFileSync(path.join(work, 'render/world_renderer.hpp'), `#pragma once
#include <EGL/egl.h>
#include <GLES3/gl3.h>
namespace aura::render {
class WorldModule;
class WorldRenderer {
 public:
  struct View { GLuint framebuffer; int x, y, width, height; };
  void begin(const WorldModule &world, uint32_t eyes);
  void draw(const WorldModule &world, uint32_t eye, View view);
};
}
`);

    const check = path.join(ROOT, 'android/native-bloodxr/src/test/cpp/xr_headset_lifecycle_check.cpp');
    const program = path.join(work, 'check');
    const built = spawnSync('g++', ['-std=c++20', '-O1', '-Wall', '-Wextra', '-Werror',
      '-Wno-missing-field-initializers', '-I', work,
      path.join(work, 'render/xr_headset.cpp'), check, '-o', program], { encoding: 'utf8' });
    assert.equal(built.status, 0, built.stderr);
    const ran = spawnSync(program, { encoding: 'utf8' });
    assert.equal(ran.status, 0, ran.stdout + ran.stderr);
    assert.match(ran.stdout, /xr_headset lifecycle checks passed/);
  });
