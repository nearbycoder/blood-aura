// Android and Cinema build outside the checkout. Keep their compiler and math
// package identical to the root workspace even when the user's default differs.
import { copyFileSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

export function readBloodVersion(root) {
  const workspace = readFileSync(join(root, 'workspace.blood'), 'utf8');
  const version = workspace.match(/^\s*toolchain:\s*"([^"]+)"/m)?.[1];
  if (!version) throw new Error('Missing toolchain in workspace.blood');
  return version;
}

export const BLOOD_VERSION = readBloodVersion(fileURLToPath(new URL('..', import.meta.url)));

export function stageBloodWorkspace(directory, member) {
  writeFileSync(join(directory, 'workspace.blood'), `Workspace {
    members: ["vendor/blood-xr/engine/*", "${member}"]
    toolchain: "${BLOOD_VERSION}"
}
`);
  copyFileSync(new URL('../package.lock', import.meta.url), join(directory, 'package.lock'));
}
