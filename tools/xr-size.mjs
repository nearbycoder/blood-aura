// Use the same compression level and decimal KB in every published world measurement.
import { readFileSync } from 'node:fs';
import { gzipSync } from 'node:zlib';

export function gzipLength(bytes) {
  return gzipSync(bytes, { level: 9 }).length;
}

export function sizeReport(label, file) {
  const raw = readFileSync(file);
  const bytes = raw.length;
  const gzip = gzipLength(raw);
  const kb = n => `${(n / 1000).toFixed(1)} KB`;
  console.log(`${label}: ${file}`);
  console.log(`  uncompressed: ${bytes} bytes (${kb(bytes)})`);
  console.log(`  gzipped:      ${gzip} bytes (${kb(gzip)})`);
  return { bytes, gzip };
}
