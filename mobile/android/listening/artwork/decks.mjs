// Rebuild the baked surfaces for Android or Apple from the shared 1000-unit design.
// Requires ImageMagick with WebP, C++17, Cairo, librsvg, DejaVu Sans and Noto Sans CJK JP.
import { copyFileSync, existsSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { execFileSync } from 'node:child_process'
const here = dirname(fileURLToPath(import.meta.url))
const root = resolve(here, '../../../..')
const android = existsSync(resolve(here, '../build.gradle'))
const dest = resolve(here, android ? '../src/main/res/drawable-nodpi' : '../Sources/OtoHariListening/Finishes')
const tmp = mkdtempSync(join(tmpdir(), 'otohari-decks-'))
const run = (command, args) => execFileSync(command, args, {cwd: tmp, stdio: 'inherit'})
try {
  const flags = execFileSync('pkg-config', ['--cflags','--libs','cairo'], {encoding:'utf8'}).trim().split(/\s+/)
  run('rsvg-convert', ['-w','512','-o','cd-logo.png',join(root,'mobile/brand/compact-disc-digital-audio.svg')])
  run('c++', ['-O2','-std=c++17',join(root,'design/MediaDeck.cpp'),...flags,'-o','render'])
  run(join(tmp,'render'), [])
  const models = ['tape_original','tape_portable','tape_deck','cd_clear','cd_portable']
  const names = [...models, ...models.map(name=>name+'_housing'), 'tape_shell', 'tape_hub', 'tape_wind']
  for (const name of names) {
    const master = join(tmp,name+'.png')
    if (models.includes(name)) {
      run('magick', [master, '-strip', '-quality', '84', '-define', 'webp:method=6', join(dest,name+'.webp')])
    } else copyFileSync(master, join(dest,name+'.png'))
  }
} finally {
  rmSync(tmp, {recursive:true,force:true})
}
