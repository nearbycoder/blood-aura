#!/usr/bin/env node
// Blood Aura — zero-dependency static preview server for site/.
// Mirrors the GitHub Pages layout (including .nojekyll, WASM MIME, nested site/xr assets).
//
//   node tools/serve-site.mjs [--port 4173] [--host 127.0.0.1]
//
// Also exported for tests: createStaticServer({ root }) -> http.Server

import { createServer } from 'node:http';
import { createReadStream, existsSync, statSync } from 'node:fs';
import { extname, join, normalize, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

export const DEFAULT_ROOT = resolve(fileURLToPath(new URL('../site', import.meta.url)));
export const DEFAULT_PORT = Number(process.env.PORT || 4173);
export const DEFAULT_HOST = process.env.HOST || '127.0.0.1';

export const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.htm': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.map': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.gif': 'image/gif',
  '.ico': 'image/x-icon',
  '.wasm': 'application/wasm',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.txt': 'text/plain; charset=utf-8',
  '.md': 'text/markdown; charset=utf-8',
  '.xml': 'application/xml; charset=utf-8',
  '.mp4': 'video/mp4',
  '.webm': 'video/webm',
  '.mp3': 'audio/mpeg',
  '.ogg': 'audio/ogg',
  '.wav': 'audio/wav',
};

function sendText(res, status, body, extraHeaders = {}) {
  const payload = Buffer.from(body, 'utf8');
  res.writeHead(status, {
    'Content-Type': 'text/plain; charset=utf-8',
    'Content-Length': payload.length,
    'X-Content-Type-Options': 'nosniff',
    'Cache-Control': 'no-store',
    ...extraHeaders,
  });
  res.end(payload);
}

function sendNotFound(res, method, pathname) {
  const payload = Buffer.from(
    `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>404 · Blood Aura</title><style>body{margin:0;min-height:100vh;display:grid;place-items:center;background:#05050a;color:#f8f6fb;font:15px/1.6 ui-monospace,monospace}a{color:#ff5b7c}</style></head><body><main><p>404 — nothing floating at <code>${pathname.replace(/[<>&"]/g, '')}</code></p><p><a href="/">← Blood Aura</a></p></main></body></html>`,
    'utf8',
  );
  res.writeHead(404, {
    'Content-Type': 'text/html; charset=utf-8',
    'Content-Length': payload.length,
    'X-Content-Type-Options': 'nosniff',
    'Cache-Control': 'no-store',
  });
  if (method === 'HEAD') res.end();
  else res.end(payload);
}

/**
 * Creates (but does not start) a static file server for the site directory.
 * @param {{root?: string, headers?: Record<string,string>}} [options]
 */
export function createStaticServer(options = {}) {
  const root = resolve(options.root || DEFAULT_ROOT);
  const extraHeaders = options.headers || {};

  return createServer((req, res) => {
    const method = (req.method || 'GET').toUpperCase();
    if (method !== 'GET' && method !== 'HEAD') {
      sendText(res, 405, 'Method Not Allowed', { Allow: 'GET, HEAD' });
      return;
    }

    let pathname;
    try {
      pathname = decodeURIComponent(new URL(req.url || '/', 'http://localhost').pathname);
    } catch {
      sendText(res, 400, 'Bad Request');
      return;
    }
    if (pathname.includes('\0')) {
      sendText(res, 400, 'Bad Request');
      return;
    }

    const clean = normalize(pathname).replace(/^([/\\])+/, '');
    let filePath = resolve(root, clean);
    if (filePath !== root && !filePath.startsWith(root + sep)) {
      sendText(res, 403, 'Forbidden');
      return;
    }

    try {
      if (existsSync(filePath) && statSync(filePath).isDirectory()) {
        filePath = join(filePath, 'index.html');
      } else if (!existsSync(filePath) && !extname(filePath) && existsSync(`${filePath}.html`)) {
        filePath = `${filePath}.html`;
      }
    } catch {
      sendNotFound(res, method, pathname);
      return;
    }

    let stats;
    try {
      stats = statSync(filePath);
    } catch {
      sendNotFound(res, method, pathname);
      return;
    }
    if (!stats.isFile()) {
      sendNotFound(res, method, pathname);
      return;
    }

    const type = MIME_TYPES[extname(filePath).toLowerCase()] || 'application/octet-stream';
    const headers = {
      'Content-Type': type,
      'Content-Length': stats.size,
      'Last-Modified': stats.mtime.toUTCString(),
      // Revalidate static files on each network request, while allowing the
      // service worker to keep a copy for the offline player.
      'Cache-Control': 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...extraHeaders,
    };

    res.writeHead(200, headers);
    if (method === 'HEAD') {
      res.end();
      return;
    }
    const stream = createReadStream(filePath);
    stream.on('error', () => {
      if (!res.headersSent) sendText(res, 500, 'Internal Server Error');
      else res.destroy();
    });
    stream.pipe(res);
  });
}

function parseArgs(argv) {
  const options = { port: DEFAULT_PORT, host: DEFAULT_HOST };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--port' || arg === '-p') options.port = Number(argv[i + 1]), (i += 1);
    else if (arg.startsWith('--port=')) options.port = Number(arg.slice(7));
    else if (arg === '--host') options.host = argv[i + 1], (i += 1);
    else if (arg.startsWith('--host=')) options.host = arg.slice(7);
    else if (arg === '--help' || arg === '-h') options.help = true;
    else if (arg === '--version' || arg === '-v') options.version = true;
  }
  return options;
}

function main() {
  const options = parseArgs(process.argv.slice(2));
  if (options.help) {
    console.log(`Blood Aura static preview server

Usage: node tools/serve-site.mjs [options]

Options:
  -p, --port <number>   Port to listen on (default ${DEFAULT_PORT}, 0 picks a free port)
      --host <address>  Host to bind (default ${DEFAULT_HOST})
  -h, --help            Show this help
  -v, --version         Print version
`);
    return;
  }
  if (options.version) {
    console.log('Blood Aura serve-site 0.1.0');
    return;
  }
  if (!Number.isInteger(options.port) || options.port < 0 || options.port > 65535) {
    console.error(`Invalid port: ${options.port}`);
    process.exitCode = 1;
    return;
  }

  const server = createStaticServer();
  server.on('error', (error) => {
    if (error.code === 'EADDRINUSE') {
      console.error(`Port ${options.port} is already in use. Try: node tools/serve-site.mjs --port ${options.port + 1}`);
    } else {
      console.error(error.message);
    }
    process.exitCode = 1;
  });
  server.listen(options.port, options.host, () => {
    const address = server.address();
    const port = typeof address === 'object' && address ? address.port : options.port;
    const shownHost = options.host === '0.0.0.0' ? 'localhost' : options.host;
    console.log(`\n  ▲ Blood Aura — local preview\n`);
    console.log(`  Local:   http://${shownHost}:${port}/`);
    console.log(`  Serving: ${DEFAULT_ROOT}\n`);
    console.log('  Press Ctrl+C to stop.\n');
  });

  const shutdown = () => {
    server.close(() => process.exit(0));
    setTimeout(() => process.exit(0), 800).unref();
  };
  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);
}

const invokedPath = process.argv[1] ? resolve(process.argv[1]) : '';
if (invokedPath && invokedPath === fileURLToPath(import.meta.url)) main();
