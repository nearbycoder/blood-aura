// Invoked once per site verification with --experimental-vm-modules.
import { readFileSync } from 'node:fs';
import { SourceTextModule } from 'node:vm';

const sources = JSON.parse(readFileSync(0, 'utf8'));
const errors = [];
for (const [file, source] of Object.entries(sources)) {
  try {
    // Each module has its own scope. Never link imports or run site code.
    new SourceTextModule(source, { identifier: file });
  } catch (error) {
    errors.push(`${file}: ${error.message}`);
  }
}
process.stdout.write(JSON.stringify(errors));
