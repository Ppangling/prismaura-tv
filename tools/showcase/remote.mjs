import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { sample } from '../phone-remote/src/api/preview.ts'
import { accounts, platforms, playlists, records } from './catalog.mjs'

export async function remote(browser, dir) {
  const html = readFileSync('app/src/main/assets/phone_remote.html', 'utf8')
    .replace('{{base}}', '"/local"').replaceAll('{{nonce}}', 'showcase')
  const page = await browser.newPage({
    viewport: {width: 440, height: 810}, deviceScaleFactor: 2, isMobile: true, hasTouch: true,
  })
  page.setDefaultTimeout(5000)
  const [title, artist] = records[0]
  const artwork = 'https://art.invalid/cover'
  const candidates = [title, '逆光而行', '逆光而行 (现场版)'].map((name, i) => ({
    title: name, artist, album: ['逆光而行', '暮色放映', '音乐现场'][i], duration: ['3:21','3:30','3:39'][i],
  }))
  const state = Object.assign(structuredClone(sample), {
    title, artist, artwork, nextTitle: records[1][0], nextArtist: records[1][1], quality: 'super',
    qualityLabel: '无损', status: '正在播放', position: 16000, duration: 201000,
    playerOpen: true, page: '首页', source: platforms[0], hasMv: true,
    queueSize: 9, queueIndex: 0, advancing: false,
  })
  state.sources.forEach((s, i) => {
    s.name = platforms[i]
    if (s.accountInfo) s.accountInfo.profile.nickname = accounts[i]
  })
  await page.route('**/*', route => {
    const url = route.request().url()
    if (url === 'http://localhost/') return route.fulfill({contentType:'text/html', body:html})
    if (url.startsWith('http://localhost/local/state')) return route.fulfill({json:state})
    if (url === artwork) return route.fulfill({path:resolve('site/images/covers/light.webp')})
    if (url === 'http://localhost/local/action') {
      const {type, value} = route.request().postDataJSON()
      if (type === 'searchQuery') return route.fulfill({json:{ok:true, generation:state.searchGeneration}})
      if (type === 'lyricSearch') return route.fulfill({json:{ok:true, candidates}})
      if (type === 'accountFeed') {
        const source = state.sources.findIndex(s => s.id === JSON.parse(value).id)
        const items = playlists[source].map((name,index) => ({
          title:name, index, artist:accounts[source], worksNum:22+index*8,
          artwork:!index && !source ? artwork : '',
        }))
        return route.fulfill({json:{ok:true, page:1, isEnd:true, items}})
      }
    }
    return route.abort()
  })
  const shoot = async name => {
    await page.waitForTimeout(600)
    await page.screenshot({path:resolve(dir, name+'.png')})
  }
  await page.goto('http://localhost/')
  await page.locator('#panel-play').getByText(title, {exact:true}).first().waitFor()
  await shoot('remote')
  await page.locator('#tab-cloud').click()
  for (const i of [1,0]) {
    await page.locator('#cloud-switch').click()
    await page.locator('[data-cloud-source]').nth(i).click()
    await page.getByText(playlists[i][0], {exact:true}).waitFor()
    await shoot('cloud'+i)
  }
  await page.locator('#tab-settings').click()
  await page.locator('[data-open=settings-playback]').click()
  await page.locator('#lyric-search-btn').click()
  await page.locator('#lyric-lookup button[type=submit]').click()
  await page.locator('[data-candidate]').first().waitFor()
  await shoot('lookup')
  Object.assign(state, {
    partyMode:true, searchTerm:artist, searchGeneration:1, searchResultCount:5,
    searchResults:[title,'夏日公路','月光潮汐','漫游月球','穿过松林'].map((name,i)=>({
      key:'request'+i, artist, title:name, duration:['3:21','4:19','4:26','4:04','3:56'][i],
      qualityBadge:'无损', artwork:i===0?artwork:'',
    })),
  })
  await page.evaluate(() => localStorage.setItem('prism-party-guest','小林'))
  await page.goto('http://localhost/')
  await page.locator('#search-input').fill(artist)
  await page.locator('#search-form button[type=submit]').click()
  await page.getByText('漫游月球', {exact:true}).first().waitFor()
  await shoot('party')
  await page.close()
}
