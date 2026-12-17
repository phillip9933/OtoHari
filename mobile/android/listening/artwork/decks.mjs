// Rebuild the native artwork with node decks.mjs, librsvg, DejaVu Sans and Noto Sans CJK JP.
// These are static faceplates. Native views supply the transport, record, metadata and reels.
import { tmpdir } from 'node:os'
import { readFileSync, mkdirSync, existsSync, mkdtempSync, writeFileSync, unlinkSync, rmdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { resolve, dirname } from 'node:path'
import { execFileSync } from 'node:child_process'

const here = dirname(fileURLToPath(import.meta.url))
const android = existsSync(resolve(here, '../build.gradle'))
const assets = resolve(here, android ? '../src/main/res/drawable-nodpi' : '../Sources/OtoHariListening/Finishes')
const logo = readFileSync(resolve(here, '../../../src/lib/player/compact-disc-digital-audio.svg'), 'utf8')
const compactDisc = logo.slice(logo.indexOf('<g\n'), logo.lastIndexOf('</svg>'))
if (!compactDisc.startsWith('<g')) throw new Error('Check the compact disc logo SVG structure')
mkdirSync(assets, {recursive:true})

const repeat = (n, render) => Array.from({length:n}, (_,i) => render(i)).join('')
const grad = (id, colors, across = false) =>
  '<linearGradient id="'+id+'" x2="'+(across ? 1 : 0)+'" y2="'+(across ? 0 : 1)+'">'+
  colors.map((color,i) => '<stop offset="'+i/(colors.length-1)+'" stop-color="#'+color+'"/>').join('')+'</linearGradient>'
const label = (x,y,size,fill,text,anchor='middle',weight=700,spacing=2) =>
  '<text x="'+x+'" y="'+y+'" text-anchor="'+anchor+'" font-family="DejaVu Sans,Noto Sans CJK JP" font-weight="'+weight+'" font-size="'+size+'" letter-spacing="'+spacing+'" fill="#'+fill+'">'+text+'</text>'
const screw = (x,y) => '<g transform="translate('+x+' '+y+')"><circle r="10" fill="#101315"/><circle r="8" fill="url(#metal)"/><path d="M-5 0H5M0 -5V5" stroke="#383838" stroke-width="3" transform="rotate(28)"/></g>'

function render(name,defs,body) {
  const svg = '<svg xmlns="http://www.w3.org/2000/svg" width="1080" height="1080" viewBox="0 0 1000 1000">'+
   '<defs>'+grad('metal',['535353','ebece6','a29f99','615f5a'],true)+
   grad('key',['4b4d4c','292b2d','222426','343635'])+grad('amber',['ffb568','f98132','d94a14','fb7025'])+
   '<pattern id="brush" patternUnits="userSpaceOnUse" width="4" height="4"><path d="M0 1H4" stroke="white" opacity=".044"/></pattern>'+
   '<pattern id="vents" patternUnits="userSpaceOnUse" width="17" height="17"><circle cx="8" cy="9" r="5" fill="#fff" opacity=".22"/><circle cx="8" cy="7" r="5" fill="#101112"/></pattern>'+
   defs+'</defs>'+body+'</svg>'
  const save = (file, input) => {
    const dir = mkdtempSync(resolve(tmpdir(), 'otohari-deck-'))
    const source = resolve(dir, file+'.svg')
    try {
      writeFileSync(source, input)
      execFileSync('rsvg-convert', ['-o', resolve(assets,file+'.png'), source], {stdio:'inherit'})
    } finally {
      if (existsSync(source)) unlinkSync(source)
      rmdirSync(dir)
    }
  }
  save(name, svg)

  // Derive an alpha stencil from the same vector geometry. Knock out lettering, glass,
  // controls and hardware before applying a listener's color on the native player.
  function stencil(file, material) {
    const layers = body.replaceAll(/(fill|stroke)="([^"]+)"/g, (_, attr, paint) => {
      if (['none', 'url(#brush)', 'url(#vents)'].includes(paint)) return attr+'="'+paint+'"'
      const surface = paint === 'url(#'+material+')' || (material === 'case' && paint === '#303032')
      return attr+'="'+(surface ? 'white' : 'black')+'"'
    }).replaceAll(/fill:#[0-9a-f]{6}/gi, 'fill:black')
    const definition = svg.slice(0,svg.indexOf('</defs>'))
      .replace('stroke="white" opacity=".044"', 'stroke="black" opacity=".044"')
      .replace('fill="#fff" opacity=".22"', 'fill="black" opacity=".22"')
      .replace('fill="#101112"', 'fill="black"')
    save(file, definition+'<mask id="material">'+layers+'</mask></defs>'+
      '<rect width="1000" height="1000" mask="url(#material)" fill="white"/></svg>')
  }
  stencil(name+'_housing', 'body')
  // All three cassette designs share the same shell, screws and transport window.
  if (name === 'tape_original') stencil('tape_shell', 'case')
}

// Three recessed keys at 27%, 50%, 73%. Put real transport glyphs on them at runtime.
function keys(pill) {
  const corners = pill ? 62 : 15
  return repeat(3,i => '<g transform="translate('+(270+i*230)+' 893)">'+
    '<rect x="-103" y="-66" width="206" height="141" rx="'+corners+'" fill="#fff" opacity=".3"/>'+
    '<rect x="-103" y="-68" width="206" height="140" rx="'+corners+'" fill="#101112"/>'+
    '<rect x="-95" y="-59" width="190" height="122" rx="'+(corners-5)+'" fill="'+(i===1?'#93391a':'#171819')+'"/>'+
    '<rect x="-94" y="-60" width="188" height="112" rx="'+(corners-6)+'" stroke="#ffffff" stroke-opacity=".32" stroke-width="2" fill="url(#'+(i===1?'amber':'key')+')"/>'+
    (pill?'':repeat(3,j=>'<circle cx="'+(-18+18*j)+'" cy="39" r="4" fill="#000" opacity=".3"/>'))+'</g>').toString()
}

function cd(portable) {
  // The spindle stays at (500, 443). The upper 15% of the portable window is covered.
  const opening = portable ? 'M290 198H710Q753.75 198 780 233 A350 350 0 1 1 220 233 Q246.25 198 290 198 Z'
      : 'M150 443a350 350 0 1 0 700 0a350 350 0 1 0 -700 0Z'
  const mark = portable ? 'f1d89e' : '30302c'
  const defs = grad('body',portable ? ['676969','424649','303338','27292c','383a3d','202225'] :
    ['fff6dc','efe9d7','e6dfcd','cac4b5','dfd9c8','bdb4a2'])+
    '<mask id="glass"><rect width="1000" height="1000" fill="white"/><path d="'+opening+'" fill="black"/></mask>'+
    '<clipPath id="aperture"><path d="'+opening+'"/></clipPath>'+
    '<linearGradient id="sheen" x2=".75" y2="1"><stop stop-color="#fff" stop-opacity=".5"/><stop offset=".29" stop-color="#fff" stop-opacity=".10"/><stop offset=".295" stop-color="#fff" stop-opacity="0"/><stop offset=".85" stop-color="#121925" stop-opacity=".16"/><stop offset="1" stop-color="#020309" stop-opacity=".67"/></linearGradient>'
  const body = '<g mask="url(#glass)"><rect width="1000" height="1000" fill="url(#body)"/><rect width="1000" height="1000" fill="url(#brush)"/>'+
    '<path d="'+opening+'" stroke="#fff" stroke-opacity=".32" stroke-width="38"/><path d="'+opening+'" stroke="#121418" stroke-width="31" fill="none"/>'+
    '<path d="'+opening+'" stroke="#393c40" stroke-width="14" fill="none"/>'+
    (portable ? label(500,86,56,mark,'オトハリ','middle',800,7) :
      label(125,119,28,mark,'オトハリ')+'<path d="M52 138H201" stroke="#ef6c27" stroke-width="8"/><path d="M52 151H201" stroke="#288783" stroke-width="8"/>')+
    '<g transform="translate('+(portable?'443 107':'790 72')+') scale(.26)">'+compactDisc.replaceAll('#d8ded6','#'+mark)+'</g>'+
    '<rect x="40" y="842" width="88" height="106" rx="10" fill="url(#vents)"/><rect x="872" y="842" width="88" height="106" rx="10" fill="url(#vents)"/>'+
    '<path d="M-5 699 Q500 938 1005 699" stroke="#000" opacity=".48" stroke-width="4" fill="none"/>'+
    label(926,554,20,mark,'DAC')+label(926,583,15,mark,'1 BIT')+
    (portable ? '' : screw(58,59)+screw(942,59)+screw(58,747)+screw(942,747))+
    keys(true)+'</g>'+
    '<g clip-path="url(#aperture)"><circle cx="500" cy="443" r="341" fill="none" stroke="#111315" stroke-width="21"/>'+
    '<circle cx="500" cy="443" r="324" fill="none" stroke="url(#metal)" stroke-width="16"/>'+
    '<circle cx="500" cy="443" r="313" fill="none" stroke="#fff" stroke-opacity=".65" stroke-width="3"/>'+
    '<circle cx="500" cy="443" r="80" fill="#c4c7ca" fill-opacity=".76" stroke="#424243" stroke-width="3"/>'+
    '<circle cx="500" cy="443" r="63" fill="url(#metal)"/><circle cx="500" cy="443" r="46" fill="#191a1f"/>'+
    repeat(3,i=>'<circle transform="rotate('+(120*i)+' 500 443)" cx="500" cy="418" r="6" fill="#9a9d9f"/>')+
    '<rect width="1000" height="1000" fill="url(#sheen)"/></g>'
  render(portable ? 'cd_portable':'cd_clear',defs,body)
}
cd(true)
cd(false)

function cassette(style, colors, accent, stripes) {
  const deck = style === 'deck'
  const light = style !== 'portable'
  const ink = light ? '252421' : 'e7eef5'
  const defs = grad('body',colors,true)+grad('case',['403f3d','191919','2b2b2b','121317'])+
    grad('paper',deck?['e3e0d4','f4f4ec']:['fff4d9','efe3bd'])+
    grad('well',['0d0f11','393739','18181a'])+
    '<pattern id="ribs" width="4" height="11" patternUnits="userSpaceOnUse"><path d="M0 4H4" stroke="#636362" stroke-width="3"/></pattern>'
  const body = '<rect width="1000" height="1000" fill="url(#body)"/><rect width="1000" height="1000" fill="url(#brush)"/>'+
    label(54,80,46,ink,'オトハリ','start',900,5)+
    label(942,76,24,ink,deck ? 'STEREO  /  TC-90' : light ? 'ANALOG  /  TYPE I' : 'STEREO  /  P-80','end',700,4)+
    '<rect x="44" y="120" width="912" height="656" rx="42" fill="#fff" opacity=".45"/>'+
    '<rect x="44" y="113" width="912" height="656" rx="42" fill="#161718"/>'+
    '<rect x="60" y="130" width="880" height="619" rx="29" stroke="#050508" stroke-width="9" fill="url(#case)"/>'+
    '<rect x="105" y="158" width="790" height="486" rx="24" fill="url(#paper)"/>'+
    '<rect x="105" y="316" width="790" height="287" fill="url(#well)"/>'+
    '<rect x="105" y="333" width="790" height="264" fill="url(#ribs)"/>'+
    '<rect x="137" y="337" width="726" height="244" rx="117" stroke="#585957" stroke-width="5" fill="#141515"/>'+
    '<rect x="447" y="395" width="106" height="122" rx="11" fill="url(#well)" stroke="#43454a" stroke-width="4"/>'+
    '<path d="M460 454H538M516 435L538 454L516 473" fill="none" stroke="#dad7cc" stroke-width="5" opacity=".72"/>'+
    repeat(9,i=>'<rect x="'+(450+i*12)+'" y="535" width="3" height="'+(i%2===0?16:9)+'" fill="#b9b4ac"/>')+
    '<rect x="119" y="173" width="126" height="126" rx="7" fill="#2c2d2e"/>'+
    '<path d="M266 241H779" stroke="#b1a58c" stroke-width="2"/>'+
    '<rect x="800" y="183" width="70" height="58" fill="#222223"/>'+label(836,229,44,'fff6da','A')+
    label(838,286,33,accent,'90','middle',800,1)+
    stripes.map((color,i)=>'<rect x="105" y="'+(302+i*10)+'" width="790" height="10" fill="#'+color+'"/>').join('')+
    label(129,631,22,'313033',deck?'HIGH BIAS   ·   70 μs':'NORMAL   ·   120 μs','start')+
    label(863,631,22,'313033','STEREO','end')+
    '<path d="M200 746L231 662H769L800 746Z" fill="#303032" stroke="#0c0d0d" stroke-width="4"/>'+
    repeat(4,i=>'<circle cx="'+[284,380,620,716][i]+'" cy="705" r="'+(i===0||i===3?15:10)+'" fill="#0a0b0c" stroke="#555" stroke-width="2"/>')+
    screw(88,157)+screw(912,157)+screw(88,720)+screw(912,720)+screw(500,701)+
    '<path d="M0 794H1000" stroke="#000" stroke-opacity=".58" stroke-width="5"/>'+
    '<path d="M0 798H1000" stroke="#fff" stroke-opacity=".31" stroke-width="3"/>'+
    '<rect x="43" y="830" width="92" height="134" rx="8" fill="url(#vents)"/>'+
    '<rect x="866" y="830" width="92" height="134" rx="8" fill="url(#vents)"/>'+keys(deck?false:true)
  render('tape_'+style,defs,body)
}
cassette('original',['bfb596','fff4dc','f7ead0','e0cfab'],'ae3927',['f5b229','e26d23','148982'])
cassette('portable',['2b4461','6990b6','4c729e','244366'],'24607f',['2a4660','5093ad','ff8a23'])
cassette('deck',['747676','f2f1ed','dadad8','90918f','d4d4d4'],'a41732',['a41333','4b4948','242426'])
