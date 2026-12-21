// Run with node Artwork/navigation.mjs and librsvg when the navigation vectors change.
// Keep PNG templates separate from the compiled vector catalog. No device-specific renditions.
import { execFileSync } from 'node:child_process';
import { mkdirSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../Sources/OtoHariListening/', import.meta.url));
const catalog = root + 'Navigation.xcassets/';
const out = root + 'NavigationPNG/';
mkdirSync(out, { recursive: true });
for (const entry of readdirSync(catalog)) {
    if (!entry.endsWith('.imageset')) continue;
    const name = entry.slice(0, -'.imageset'.length);
    const width = name === 'oh_symbol' ? 216 : 96;
    execFileSync('rsvg-convert', ['-w', String(width), '-o', out + name + '_template.png',
        catalog + entry + '/' + name + '.svg']);
}
