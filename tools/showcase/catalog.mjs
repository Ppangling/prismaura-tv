import { execFileSync } from 'node:child_process'
import { chromium } from 'playwright-core'
import { writeFileSync, copyFileSync } from 'node:fs'
import { resolve } from 'node:path'

// Fictional releases and local artwork for the isolated plugin and the remote.
export const records = [
  ['逆光而行 (Live)', '林晚', '逆光而行'],
  ['月光潮汐', '屿蓝', '月光潮汐'],
  ['夏日公路', '南岸来信', '夏日公路'],
  ['漫游月球', '阿远', 'LUNAR', '#e8dfc9', '#211b31'],
  ['穿过松林', '林间乐团', 'FOREST', '#e3e6ac', '#0a3938'],
  ['爵士电台', '小满', 'JAZZ', '#f6cdd6', '#932734'],
  ['心跳频率', '星际旅行', 'PULSE', '#c1a3ff', '#352073'],
  ['白日梦', '夏至', 'DREAM', '#f3c480', '#b73f1d'],
  ['城市夜航', '风铃', 'NIGHT', '#8bb0ed', '#181931'],
]
export const platforms = ['云海音乐', '星河音乐', '声场现场']
export const playlists = [
  ['我的现场收藏', '傍晚的公路', '雨天的民谣', '睡前一刻', '森林来信', '深夜爵士'],
  ['周日的爵士唱片', '咖啡与钢琴', '海边散步', '月光放映室', '森林电台', '心跳节拍'],
]
export const accounts = ['极光听众', '小满']

export async function makeCatalog(dir) {
  const browser = await chromium.launch({ channel: 'chrome' })
  try {
    const page = await browser.newPage({ viewport: {width: 480, height: 480} })
    const covers = ['light', 'ocean', 'road']
    for (const [i, [title, artist, album, a, b]] of records.entries()) {
      if (i < covers.length) {
        copyFileSync(resolve('site/images/covers', covers[i]+'.webp'), resolve(dir, i+'.webp'))
        continue
      }
      const motif = [
        '<circle cx="240" cy="220" r="132" fill="url(#g)"/>' +
          Array.from({length:14}, (_,k)=>`<path d="M0 ${300+k*12} Q120 ${160+k*13} 255 ${283+k*9} T510 ${245+k*14}" stroke="${b}" fill="none" stroke-width="8"/>`).join(''),
        Array.from({length:28}, (_,k)=>`<ellipse cx="240" cy="240" rx="${60+k*4}" ry="185" transform="rotate(${k*5} 240 240)" fill="none" stroke="${a}" stroke-width="2"/>`).join(''),
        Array.from({length:8}, (_,k)=>`<circle cx="${90+45*k}" cy="${330-28*k}" r="${80+k*3}" fill="url(#g)"/>`).join(''),
        Array.from({length:8}, (_,k)=>`<path d="M-10 ${385-k*20} L${210+k*11} ${75+k*23} L490 390 V490 H-10Z" fill="url(#g)" opacity=".85" transform="translate(0 ${k*25})"/>`).join(''),
      ][(i-1)%4]
      await page.setContent(`<body style="margin:0;background:${b}"><svg viewBox="0 0 480 480">
        <defs><linearGradient id="g" x2="35%" y2="100%"><stop stop-color="${a}"/><stop offset="1" stop-color="${b}"/></linearGradient></defs>
        ${motif}<g fill="white" font-family="sans-serif"><text x="25" y="51" font-size="23" letter-spacing="6">AURA　0${i}</text>
        <text x="22" y="444" font-size="58" font-weight="bold">${album}</text></g></svg>`)
      const png = resolve(dir, i+'.png')
      await page.screenshot({path: png})
      execFileSync('cwebp', ['-quiet', '-lossless', png, '-o', resolve(dir, i+'.webp')])
    }
    writeFileSync(resolve(dir, 'catalog.json'), JSON.stringify({records, platforms, playlists, accounts}))
  } finally { await browser.close() }
}
