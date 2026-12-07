// Generates Docs/design/tokens.json from the seed colours.
// Run: npm i @material/material-color-utilities esbuild
//      npx esbuild generate-tokens.mjs --bundle --platform=node --format=cjs --outfile=gen.cjs && node gen.cjs > tokens.json
// Note: the 'error' status keeps full chroma and is also the M3 error role (same meaning).
// (The package uses extensionless ESM imports, so it must be bundled to run on Node 22.)
import {Hct, SchemeFidelity, MaterialDynamicColors as M, TonalPalette, argbFromHex, hexFromArgb} from '@material/material-color-utilities';
const seed = '#006874', accent = '#C4581C';
const roles = ['primary','onPrimary','primaryContainer','onPrimaryContainer','secondary','onSecondary','secondaryContainer','onSecondaryContainer','tertiary','onTertiary','tertiaryContainer','onTertiaryContainer','error','onError','errorContainer','onErrorContainer','surface','onSurface','surfaceVariant','onSurfaceVariant','surfaceContainerLowest','surfaceContainerLow','surfaceContainer','surfaceContainerHigh','surfaceContainerHighest','outline','outlineVariant','inverseSurface','inverseOnSurface','inversePrimary','scrim'];
const lum = a => { const c=[16,8,0].map(s=>((a>>s)&255)/255).map(v=>v<=0.03928?v/12.92:((v+0.055)/1.055)**2.4); return 0.2126*c[0]+0.7152*c[1]+0.0722*c[2]; };
const ratio = (a,b) => { const [x,y]=[lum(a),lum(b)].sort((p,q)=>q-p); return +((x+0.05)/(y+0.05)).toFixed(2); };
const acc = TonalPalette.fromInt(argbFromHex(accent));
const out = {meta:{seed, accent, generator:'material-color-utilities 0.4.0, SchemeFidelity; tertiary = accent palette; status = tonal palettes'}, color:{}, checks:[]};
for (const dark of [false,true]) {
  const s = new SchemeFidelity(Hct.fromInt(argbFromHex(seed)), dark, 0);
  const set = {};
  for (const r of roles) set[r] = M[r].getArgb(s);
  // accent as tertiary
  const t = dark ? {tertiary:80,onTertiary:20,tertiaryContainer:30,onTertiaryContainer:90} : {tertiary:40,onTertiary:100,tertiaryContainer:90,onTertiaryContainer:10};
  for (const [k,v] of Object.entries(t)) set[k] = acc.tone(v);
  // status kinds
  const status = {taking:'#1E8E3E', returning:'#2F6FD0', warning:'#E8A317', error:'#BA1A1A', info:seed};
  for (const [k,hex] of Object.entries(status)) {
    const h0 = Hct.fromInt(argbFromHex(hex)); const p = TonalPalette.fromHueAndChroma(h0.hue, k==='error' ? h0.chroma : Math.min(h0.chroma, k==='info' ? 16 : 36));
    set[k+'Container'] = p.tone(dark?30:90); set['on'+k[0].toUpperCase()+k.slice(1)+'Container'] = p.tone(dark?90:10);
    set[k] = p.tone(dark?80:40);
  }
  const mode = dark?'dark':'light';
  out.color[mode] = Object.fromEntries(Object.entries(set).map(([k,v])=>[k,hexFromArgb(v).toUpperCase()]));
  const pairs = [['onPrimary','primary'],['onPrimaryContainer','primaryContainer'],['onTertiary','tertiary'],['onSurface','surface'],['onSurfaceVariant','surface'],['onSurfaceVariant','surfaceContainer'],['primary','surface'],['tertiary','surface'],['outline','surface'],
    ...['taking','returning','warning','error','info'].map(k=>['on'+k[0].toUpperCase()+k.slice(1)+'Container',k+'Container'])];
  for (const [a,b] of pairs) { const r = ratio(set[a],set[b]); out.checks.push({mode, fg:a, bg:b, ratio:r, pass: a==='outline' ? r>=3 : r>=4.5}); }
}
out.type = {family:'Atkinson Hyperlegible Next', fallback:'system-ui, sans-serif', weights:[400,600,700],
  scale:{displayLarge:[46,52,700], headlineLarge:[32,38,700], headlineMedium:[28,34,700], titleLarge:[26,32,700], titleMedium:[20,26,700], bodyLarge:[19,27,400], bodyMedium:[17,24,400], bodySmall:[15,21,400], labelLarge:[18,24,700], labelMedium:[15,20,700]},
  note:'[size px/sp, line height, weight]. Body never below 15; status labels 14 bold min.'};
out.spacing = {unit:4, scale:[4,8,12,16,20,24,32,40,48], screenPadding:16, minTouchTarget:48, primaryButtonHeight:56};
out.shape = {small:12, medium:16, large:20, extraLarge:24, full:999, note:'list rows 14-16, cards 20, hero/panels 24, buttons full'};
out.motion = {short:150, medium:250, long:400, easing:'emphasized (M3)', noticeVisibleMs:4000, resultAutoReturnMs:5000, reducedMotion:'cross-fade only'};
console.log(JSON.stringify(out,null,2));
