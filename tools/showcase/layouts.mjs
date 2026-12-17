// Two mirrored ribbons behind each product shot.
function wave(tall) {
  const [w, h] = tall ? [1200, 1600] : [1600, 830]
  const colors = tall ? ['#dd8e62', '#849bc6'] : ['#f2a45e', '#bba8f9']
  const path = i => tall
    ? `M${-145+i*2} -200 C${1150-i*10} 760 ${-630+i*8} 580 ${510-i*4} 1720`
    : `M-100 ${688+i*1.7} C 470 ${960-i*5} 900 ${-47+i*8} 1710 ${33+i*2}`
  const ribbons = colors.map((color, side) => {
    const transform = side ? `translate(${w} ${h}) scale(-1 -1)` : ''
    const lines = Array.from({length:75}, (_, i) => {
      const opacity = i === 25 ? 0.36 : (1 - Math.abs(i-28)/58) * (tall ? 0.13 : 0.115)
      return `<path d="${path(i)}" stroke-width="${i === 25 ? 1.5 : 0.65}" opacity="${opacity}"/>`
    })
    return `<g transform="${transform}" fill="none" stroke="${color}">
      <path class="haze" d="${path(26)}" opacity=".24" stroke-width="40"/>${lines.join('')}</g>`
  })
  return `<svg class="wave" viewBox="0 0 ${w} ${h}">${ribbons.join('')}</svg>`
}

function device(name, file) {
  const screen = `<img src="${file}">`
  const frame = name === 'tv'
    ? `<i class="leg left"></i><i class="leg right"></i>${screen}`
    : `<div class="glass">${screen}</div>`
  return `<div class="${name}">${frame}</div>`
}

const info = [
  ['MULTISCREEN','把音乐带回客厅','为客厅电视而生，一份 APK 适配电视、平板、车机与手机','Android TV 核心　 /　平板　 /　车机　 /　手机'],
  ['LIVE LYRICS','每一个字，都有节奏','跟着歌声逐字点亮，也能切换全屏沉浸','逐字效果取决于音源提供的歌词'],
  ['AMBIENT GALLERY','让电视成为一幅画','一张唱片，一方时钟，或是一幅静夜画报','建筑画框　 /　黑胶唱机　 /　静夜画报'],
  ['PARTY QUEUE','今晚，人人都是 DJ','打开聚会点歌，朋友扫码就能把歌加进队列','同一局域网　 /　浏览器点歌'],
  ['PHONE REMOTE','大屏听歌，手边点歌','大屏专心播放　·　手机扫码即刻点歌与管理','网页遥控　 /　无需安装'],
  ['OPEN ECOSYSTEM','你的音乐，由你决定','接入信任的 MusicFree 插件，发现更多音乐','不内置音源　 /　MIT 开源'],
  ['CLOUD LIBRARY','不同平台，同一个音乐空间','分别登录音源，切换查看各自的歌单与推荐','账号内容由所装音源提供'],
  ['AURA RADIO','下一首，交给极光电台','从收藏、常听和推荐里，找一首合你心意的歌','自动续曲　 /　多音源推荐'],
  ['MORE SOURCES','一首歌，更多选择','一次搜索多个音源，也能为同一首歌换个版本','音质与播放权限取决于音源'],
  ['LYRIC SEARCH','找到这首歌的歌词','按歌名搜索，选出与当前录音匹配的版本','需音源支持歌词搜索　 /　仅本次播放'],
]

const card = (slot, file) => `<div class="card ${slot}"><img src="${file}.webp"></div>`
const tv = device('tv','player.webp')
const mobile = (name) => device('mobile', name+'.png')
const tablet = device('pad','tablet.webp')
const layouts = [
  tv + tablet + device('mobile','phone.webp') + card('car','car'),
  card('primary','player') + card('secondary','immersion') + '<div class="subnote">沉浸模式<br>全屏看词　↗</div>',
  card('primary','vinyl') + card('secondary','architect') + card('third','poster'),
  tv + mobile('party') + '<div class="queue"><b>今晚的歌单</b><div><em>01</em> 夏日公路 <small>小林 点播</small></div><div><em>02</em> 月光潮汐 <small>阿源 点播</small></div><div><em>03</em> 漫游月球 <small>小满 点播</small></div></div>',
  tv + tablet + mobile('remote') + '<div class="label l">手机网页遥控</div><div class="label r">平板触控播放</div>',
  card('primary','sources') + card('secondary','discover'),
  device('tv','cloud.webp') + mobile('cloud1') + '<div class="detail">账号歌单<br>每日推荐<br>私人雷达</div>',
  card('primary','radio') + card('secondary','queue'),
  card('primary','search') + card('secondary','alternates'),
  device('tv','lyrics.webp') + mobile('lookup') + '<div class="detail">选择音源<br>搜索歌名<br>匹配版本</div>',
]
const brand = '<div class="brand"><img src="icon.png">PrismAura <span>极光音乐</span></div>'
export const banner = `<main class="wide">${wave(false)}<div class="floor"></div>${brand}
  <h1>把客厅变成<br><b>音乐现场。</b></h1><p>手机扫码点歌，大屏逐字看词。<br>为 Android TV 打造的开源音乐播放器。</p>
  <footer>Android TV 6.0+<i></i>无广告<i></i>MIT 开源</footer>${device('tv','home.webp')}${mobile('remote')}</main>`
export const phones = `<main class="phones">${mobile('remote')}${mobile('party')}</main>`
export const posters = info.map(([tag,title,sub,foot], i) => {
  const name = String(i+1).padStart(2,'0')
  return { name, html: `<main class="tall s${i+1}${i%2?' dark':''}">${wave(true)}${brand}
    <header>PRISMAURA　·　${tag}</header><h1>${title}</h1><p>${sub}</p>
    <footer>${foot} <em>${name} / ${info.length}</em></footer>${layouts[i]}</main>` }
})
