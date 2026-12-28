#!/usr/bin/env node
// Blood Aura — zero-dependency Chrome CDP + FFmpeg live demo video capture engine.
// Launches an ephemeral local HTTP server for site/, drives headless Chrome 154
// over DevTools Protocol (native Node WebSocket), executes a choreography spec,
// captures crisp frames, and encodes a web-optimized H.264 MP4 + WebP poster.
//
// Usage:
//   node tools/capture-demo-clip.mjs --spec tools/video-specs/01-hero.mjs
//
// Spec module exports:
//   export default {
//     id: '01-hero-spatial-stage',
//     title: 'Everyday Horizon Spatial OS',
//     category: 'Spatial OS',
//     path: '/index.html',
//     width: 1280,
//     height: 720,
//     fps: 15,
//     durationSec: 4.5,
//     setupScript: `...`,      // optional async IIFE run after page load
//     stepScript: `(t, frame, total) => { ... }`, // optional per-frame action
//     posterFrameIndex: 25,    // optional frame index for .webp poster
//   }

import { spawn, spawnSync } from 'node:child_process';
import {
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  statSync,
  writeFileSync,
} from 'node:fs';
import { once } from 'node:events';
import { rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { extname, join, normalize, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

export const REPO_ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const SITE_DIR = join(REPO_ROOT, 'site');

const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.webmanifest': 'application/manifest+json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.wasm': 'application/wasm',
  '.mp4': 'video/mp4',
  '.webm': 'video/webm',
  '.txt': 'text/plain; charset=utf-8',
  '.xml': 'application/xml; charset=utf-8',
};

function buildStudioHtml(title = 'Blood Aura Studio Capture') {
  return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>${String(title).replace(/</g, '&lt;')}</title>
  <link rel="stylesheet" href="./styles/tokens.css" />
  <link rel="stylesheet" href="./styles/base.css" />
  <link rel="stylesheet" href="./styles/site.css" />
  <link rel="stylesheet" href="./styles/labs-hub.css" />
  <link rel="stylesheet" href="./styles/voice-studio.css" />
  <link rel="stylesheet" href="./styles/gesture-lab.css" />
  <link rel="stylesheet" href="./styles/experience-demos.css" />
  <link rel="stylesheet" href="./styles/architecture-explorer.css" />
  <style>
    html, body {
      margin: 0;
      padding: 0;
      background: radial-gradient(circle at 20% 0%, rgba(220,38,38,0.14), transparent 45%),
                  radial-gradient(circle at 85% 15%, rgba(56,189,248,0.12), transparent 45%),
                  #05070d;
      color: #f1f5f9;
      min-height: 100vh;
      overflow-x: hidden;
      font-family: Inter, system-ui, -apple-system, sans-serif;
    }
    #studio-stage {
      width: 1240px;
      margin: 18px auto;
      padding: 0;
    }
  </style>
</head>
<body>
  <main id="studio-stage"></main>
</body>
</html>`;
}

function startStaticServer(rootDir = SITE_DIR) {
  return new Promise((resolvePromise, rejectPromise) => {
    const server = createServer((req, res) => {
      try {
        const urlObj = new URL(req.url || '/', 'http://127.0.0.1');
        let relPath = decodeURIComponent(urlObj.pathname);
        if (relPath === '/__studio.html') {
          res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
          res.end(buildStudioHtml(urlObj.searchParams.get('title') || 'Blood Aura Studio'));
          return;
        }
        if (relPath === '/' || relPath === '') relPath = '/index.html';
        const safePath = normalize(relPath).replace(/^(\.\.(\/|\\|$))+/, '');
        const fullPath = join(rootDir, safePath);
        if (!fullPath.startsWith(rootDir) || !existsSync(fullPath) || statSync(fullPath).isDirectory()) {
          res.writeHead(404, { 'Content-Type': 'text/plain' });
          res.end('Not Found');
          return;
        }
        const ext = extname(fullPath).toLowerCase();
        res.writeHead(200, {
          'Content-Type': MIME_TYPES[ext] || 'application/octet-stream',
          'Cache-Control': 'no-store',
        });
        res.end(readFileSync(fullPath));
      } catch (err) {
        res.writeHead(500, { 'Content-Type': 'text/plain' });
        res.end(String(err));
      }
    });
    server.on('error', rejectPromise);
    server.listen(0, '127.0.0.1', () => {
      const addr = server.address();
      resolvePromise({ server, port: addr.port, baseUrl: `http://127.0.0.1:${addr.port}` });
    });
  });
}

function findChromeBinary() {
  for (const bin of ['google-chrome-stable', 'google-chrome', 'chromium', 'chromium-browser']) {
    const r = spawnSync('which', [bin], { encoding: 'utf8' });
    if (r.status === 0 && r.stdout.trim()) return r.stdout.trim();
  }
  throw new Error('No Chrome/Chromium binary found on PATH');
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
}

export async function launchChrome({ width, height, userDataDir }) {
  const chromeBin = process.env.CHROME_BIN || findChromeBinary();
  const args = [
    '--headless=new',
    '--remote-debugging-port=0',
    `--user-data-dir=${userDataDir}`,
    `--window-size=${width},${height}`,
    '--hide-scrollbars',
    '--no-sandbox',
    '--disable-gpu-sandbox',
    '--disable-dev-shm-usage',
    '--disable-background-timer-throttling',
    '--disable-backgrounding-occluded-windows',
    '--disable-renderer-backgrounding',
    '--force-device-scale-factor=1',
    '--use-gl=angle',
    '--use-angle=swiftshader-webgl',
    '--enable-unsafe-swiftshader',
    '--mute-audio',
    '--no-first-run',
    '--no-default-browser-check',
    'about:blank',
  ];

  const proc = spawn(chromeBin, args, { stdio: ['ignore', 'pipe', 'pipe'] });
  let stderrBuf = '';

  const wsUrl = await new Promise((resolvePromise, rejectPromise) => {
    const timer = setTimeout(() => {
      rejectPromise(new Error(`Timed out waiting for Chrome DevTools WS URL. stderr:\n${stderrBuf.slice(-1500)}`));
    }, 20000);

    proc.stderr.on('data', (chunk) => {
      stderrBuf = (stderrBuf + chunk.toString('utf8')).slice(-4096);
      const match = /DevTools listening on (ws:\/\/[^\s]+)/.exec(stderrBuf);
      if (match) {
        clearTimeout(timer);
        resolvePromise(match[1]);
      }
    });
    proc.once('error', (error) => {
      clearTimeout(timer);
      rejectPromise(error);
    });
    proc.once('exit', (code) => {
      clearTimeout(timer);
      rejectPromise(new Error(`Chrome exited early (${code}). stderr:\n${stderrBuf.slice(-1500)}`));
    });
  }).catch(async (error) => {
    await closeChrome(proc);
    throw error;
  });

  // Fetch page target WS URL from DevTools HTTP endpoint
  const debugPort = new URL(wsUrl).port;
  let pageWsUrl = null;
  for (let attempt = 0; attempt < 25; attempt += 1) {
    try {
      const resp = await fetch(`http://127.0.0.1:${debugPort}/json/list`, { signal: AbortSignal.timeout(1500) });
      const targets = await resp.json();
      const pageTarget = targets.find((t) => t.type === 'page' && t.webSocketDebuggerUrl);
      if (pageTarget) {
        pageWsUrl = pageTarget.webSocketDebuggerUrl;
        break;
      }
    } catch {
      // retry
    }
    await sleep(100);
  }
  if (!pageWsUrl) {
    await closeChrome(proc);
    throw new Error('Could not acquire Chrome page WebSocket URL');
  }
  return { proc, pageWsUrl };
}

// A SIGTERM can leave Chrome helpers writing into Default after the parent exits.
// Let the browser flush the profile first, with a bounded fallback for broken CDP.
export async function closeChrome(proc, cdp) {
  try {
    if (!proc?.pid || proc.exitCode !== null || proc.signalCode !== null) return;
    const exited = once(proc, 'exit');
    const force = setTimeout(() => proc.kill('SIGKILL'), 5000);
    try {
      if (cdp?.ws && cdp.ws.readyState === WebSocket.OPEN) {
        cdp.send('Browser.close').catch(() => proc.kill());
      } else {
        proc.kill();
      }
      await exited;
    } finally {
      clearTimeout(force);
    }
  } finally {
    cdp?.close();
  }
}

export class CdpClient {
  constructor(wsUrl) {
    this.wsUrl = wsUrl;
    this.nextId = 1;
    this.pending = new Map();
    this.listeners = new Map();
  }

  async connect() {
    this.ws = new WebSocket(this.wsUrl);
    this.ws.addEventListener('close', () => {
      for (const request of this.pending.values()) request.reject(new Error('Chrome disconnected'));
      this.pending.clear();
    }, { once: true });
    await new Promise((res, rej) => {
      this.ws.addEventListener('open', res, { once: true });
      this.ws.addEventListener('error', (e) => rej(new Error(`WS error: ${e.message || e}`)), { once: true });
    });
    this.ws.addEventListener('message', (event) => {
      const msg = JSON.parse(String(event.data));
      if (msg.id && this.pending.has(msg.id)) {
        const { resolve, reject } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) reject(new Error(`CDP ${msg.error.code}: ${msg.error.message}`));
        else resolve(msg.result);
      } else if (msg.method && this.listeners.has(msg.method)) {
        for (const fn of this.listeners.get(msg.method)) fn(msg.params);
      }
    });
  }

  on(method, fn) {
    if (!this.listeners.has(method)) this.listeners.set(method, []);
    this.listeners.get(method).push(fn);
  }

  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolvePromise, rejectPromise) => {
      const timer = setTimeout(() => {
        if (this.pending.has(id)) {
          this.pending.delete(id);
          rejectPromise(new Error(`CDP timeout on ${method}`));
        }
      }, 25000);
      this.pending.set(id, {
        resolve: (val) => {
          clearTimeout(timer);
          resolvePromise(val);
        },
        reject: (err) => {
          clearTimeout(timer);
          rejectPromise(err);
        },
      });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }

  async evalJs(expression) {
    const res = await this.send('Runtime.evaluate', {
      expression,
      awaitPromise: true,
      returnByValue: true,
    });
    if (res.exceptionDetails) {
      const text = res.exceptionDetails.exception?.description || res.exceptionDetails.text || 'JS error';
      throw new Error(`Page eval error: ${text}`);
    }
    return res.result?.value;
  }

  close() {
    try {
      this.ws?.close();
    } catch {
      // ignore
    }
  }
}

export async function captureDemoClip(spec, options = {}) {
  const {
    id,
    title = id,
    path: pagePath = '/index.html',
    width = 1280,
    height = 720,
    fps = 12,
    durationSec = 4.0,
    settleMs = 700,
    setupScript = '',
    stepScript = '',
    posterFrameIndex = null,
    crf = 25,
  } = spec;

  if (!id || !/^[a-z0-9-]+$/.test(id)) {
    throw new Error(`Invalid clip id: ${id}`);
  }

  const outClipsDir = options.outClipsDir || join(REPO_ROOT, 'site/media/clips');
  const outPostersDir = options.outPostersDir || join(REPO_ROOT, 'site/media/posters');
  mkdirSync(outClipsDir, { recursive: true });
  mkdirSync(outPostersDir, { recursive: true });

  const workDir = mkdtempSync(join(tmpdir(), `ba-clip-${id}-`));
  const framesDir = join(workDir, 'frames');
  const profileDir = join(workDir, 'chrome-profile');
  mkdirSync(framesDir, { recursive: true });
  mkdirSync(profileDir, { recursive: true });

  const { server, baseUrl } = await startStaticServer(options.siteDir || SITE_DIR);
  let chromeProc = null;
  let cdp = null;
  const consoleErrors = [];

  try {
    const launched = await launchChrome({ width, height, userDataDir: profileDir });
    chromeProc = launched.proc;
    cdp = new CdpClient(launched.pageWsUrl);
    await cdp.connect();

    await cdp.send('Page.enable');
    await cdp.send('Runtime.enable');
    await cdp.send('Emulation.setDeviceMetricsOverride', {
      width,
      height,
      deviceScaleFactor: 1,
      mobile: Boolean(spec.mobile),
    });

    cdp.on('Runtime.exceptionThrown', (params) => {
      consoleErrors.push(params.exceptionDetails?.text || 'Runtime exception');
    });

    const loadDone = new Promise((resolveLoad) => {
      cdp.on('Page.loadEventFired', resolveLoad);
    });
    const targetUrl = `${baseUrl}${pagePath.startsWith('/') ? pagePath : `/${pagePath}`}`;
    await cdp.send('Page.navigate', { url: targetUrl });
    await Promise.race([loadDone, sleep(12000)]);
    await sleep(settleMs);

    if (spec.mountLab) {
      const { modulePath, exportName, options: labOpts = {} } = spec.mountLab;
      await cdp.evalJs(`(async () => {
        const mod = await import(${JSON.stringify(modulePath)});
        const host = document.getElementById('studio-stage');
        const fn = mod[${JSON.stringify(exportName)}];
        if (typeof fn !== 'function') throw new Error('Missing export ${exportName}');
        window.__studioController = fn(host, ${JSON.stringify(labOpts)});
      })()`);
      await sleep(500);
    }

    if (setupScript && setupScript.trim()) {
      await cdp.evalJs(`(async () => { ${setupScript} })()`);
      await sleep(350);
    }

    const totalFrames = Math.max(8, Math.round(durationSec * fps));
    const frameIntervalMs = Math.max(20, Math.round(1000 / fps));

    for (let i = 0; i < totalFrames; i += 1) {
      const t0 = Date.now();
      const tNorm = totalFrames > 1 ? i / (totalFrames - 1) : 0;
      if (stepScript && stepScript.trim()) {
        await cdp.evalJs(`(async () => { const fn = (${stepScript}); await fn(${tNorm}, ${i}, ${totalFrames}); })()`);
      }
      // Yield one animation frame so canvas/DOM renders cleanly
      await cdp.evalJs('new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)))');
      const shot = await cdp.send('Page.captureScreenshot', {
        format: 'jpeg',
        quality: 88,
        fromSurface: true,
      });
      const frameFile = join(framesDir, `frame_${String(i).padStart(4, '0')}.jpg`);
      writeFileSync(frameFile, Buffer.from(shot.data, 'base64'));
      const elapsed = Date.now() - t0;
      if (elapsed < frameIntervalMs) {
        await sleep(Math.min(frameIntervalMs - elapsed, 60));
      }
    }

    const mp4Path = join(outClipsDir, `${id}.mp4`);
    const posterPath = join(outPostersDir, `${id}.webp`);
    const chosenPosterIdx = Math.max(
      0,
      Math.min(totalFrames - 1, posterFrameIndex ?? Math.floor(totalFrames * 0.45)),
    );
    const chosenPosterFrame = join(framesDir, `frame_${String(chosenPosterIdx).padStart(4, '0')}.jpg`);

    const ffMp4 = spawnSync(
      'ffmpeg',
      [
        '-y',
        '-framerate', String(fps),
        '-i', join(framesDir, 'frame_%04d.jpg'),
        '-vf', `scale=${width}:${height}:flags=lanczos,format=yuv420p`,
        '-c:v', 'libx264',
        '-preset', 'medium',
        '-crf', String(crf),
        '-movflags', '+faststart',
        '-an',
        mp4Path,
      ],
      { encoding: 'utf8' },
    );
    if (ffMp4.status !== 0) {
      throw new Error(`ffmpeg mp4 encode failed:\n${ffMp4.stderr}`);
    }

    const ffPoster = spawnSync(
      'ffmpeg',
      [
        '-y',
        '-i', chosenPosterFrame,
        '-vf', `scale=${Math.min(width, 960)}:-2:flags=lanczos`,
        '-c:v', 'libwebp',
        '-quality', '82',
        posterPath,
      ],
      { encoding: 'utf8' },
    );
    if (ffPoster.status !== 0) {
      throw new Error(`ffmpeg poster encode failed:\n${ffPoster.stderr}`);
    }

    const mp4Bytes = statSync(mp4Path).size;
    const posterBytes = statSync(posterPath).size;

    return {
      id,
      title,
      mp4Path,
      posterPath,
      width,
      height,
      fps,
      frames: totalFrames,
      durationSec: Number((totalFrames / fps).toFixed(2)),
      mp4Bytes,
      posterBytes,
      consoleErrors,
    };
  } finally {
    await closeChrome(chromeProc, cdp);
    await new Promise((r) => server.close(r));
    await rm(workDir, { recursive: true, force: true, maxRetries: 8, retryDelay: 150 });
  }
}

async function main() {
  const args = process.argv.slice(2);
  let specPath = null;
  for (let i = 0; i < args.length; i += 1) {
    if (args[i] === '--spec' && args[i + 1]) {
      specPath = resolve(args[i + 1]);
      i += 1;
    } else if (args[i].startsWith('--spec=')) {
      specPath = resolve(args[i].slice('--spec='.length));
    }
  }
  if (!specPath) {
    console.error('Usage: node tools/capture-demo-clip.mjs --spec <path-to-spec.mjs>');
    process.exit(2);
  }
  const mod = await import(pathToFileURL(specPath).href);
  const spec = mod.default || mod.spec;
  const result = await captureDemoClip(spec);
  console.log(JSON.stringify(result, null, 2));
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch((err) => {
    console.error(err.stack || err.message);
    process.exit(1);
  });
}
