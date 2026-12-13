import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const dist = path.join(
  root,
  'node_modules',
  '@pascal-app',
  'ifc-converter',
  'dist',
);

if (!fs.existsSync(dist)) {
  process.exit(0);
}

let patched = 0;

function patchFile(file) {
  const source = fs.readFileSync(file, 'utf8');
  const next = source
    .replace(/(from\s*['"])(\.{1,2}\/[^'"]+)(['"])/g, (match, before, specifier, after) => {
      if (/\.(?:js|mjs|cjs|json|wasm)$/.test(specifier)) {
        return match;
      }
      return `${before}${specifier}.js${after}`;
    })
    .replace(/(import\s*\(\s*['"])(\.{1,2}\/[^'"]+)(['"]\s*\))/g, (match, before, specifier, after) => {
      if (/\.(?:js|mjs|cjs|json|wasm)$/.test(specifier)) {
        return match;
      }
      return `${before}${specifier}.js${after}`;
    });

  if (next !== source) {
    fs.writeFileSync(file, next, 'utf8');
    patched++;
  }
}

function walk(directory) {
  for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
    const file = path.join(directory, entry.name);
    if (entry.isDirectory()) {
      walk(file);
    } else if (entry.isFile() && entry.name.endsWith('.js')) {
      patchFile(file);
    }
  }
}

walk(dist);
process.stdout.write(`[pascal-sidecar] patched ${patched} ESM files\n`);
