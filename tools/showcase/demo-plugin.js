// Loaded only by the isolated Android capture. All art is served on loopback.
const { records, playlists, accounts, platforms, source, base } = DEMO_DATA
const art = n => base + n + (n ? '.png' : '.webp')
const songs = records.map(([title, artist, album], i) => ({
  id: String(i), title, artist, album, artwork: art(i), duration: i ? 180 + i * 11 : 201
}))
const page = data => ({data, isEnd:true})
const sheets = titles => titles.map((title, i) => ({
  title, id: String(i), artist: accounts[source], worksNum: 22 + i * 8,
  artwork: art((i + source * 5) % songs.length)
}))
module.exports = {
  platform: platforms[source], version: '1.0.0',
  supportedSearchType: ['music','lyric'],
  search(query, number, type) {
    return page(['微风细雨 (Live)', '微风细雨', '微风细雨 (现场版)'].map((title,i) => ({
      ...songs[0], title, id: 'live' + i, album: ['微风细雨','菲靡靡之音','音乐现场'][i], duration: 201+i*9
    })))
  },
  getLyric() { return {rawLrc:'[00:10]微风吹着浮云'} },
  getRecommendPlaylistTags() { return { pinned: [{id:'hot',title:'热门'}],data:[] } },
  getRecommendPlaylistsByTag() { return page(sheets(playlists[source % 2])) },
  getPlaylistInfo() { return {musicList:songs, isEnd:true} },
  getTopLists() { return [{title:'音乐榜单', data:sheets(['热歌榜','新歌榜','飙升榜','原创榜','流行榜'])}] },
  getTopListDetail() { return {musicList:songs, isEnd:true} },
  ...(source < 2 ? {
    getAccountInfo() { return {status:'authenticated', profile:{nickname:accounts[source]}} },
    getUserPlaylists() { return page(sheets(playlists[source])) },
    getDailyRecommendations() { return page(songs) },
    getPersonalRadar() { return page(songs.slice().reverse()) },
  } : {})
}
