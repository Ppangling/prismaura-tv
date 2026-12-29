;(() => {
  'use strict'
  const $ = (s) => document.querySelector(s),
    all = (s) => [...document.querySelectorAll(s)]
  const paths = {
    sun: 'M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5M17 12a5 5 0 1 1-10 0 5 5 0 1 1 10 0',
    git: 'M9 22v-3c-4 1-4-2-6-2m12 5v-4c0-1-.3-1.5-1-2 4-.5 7-2 7-7 0-1.5-.5-3-1.6-4 .3-1 .3-2.4-.1-3-1.5 0-3 1-4 1.6a13 13 0 0 0-6.6 0C7.5 2.8 6 2 4.7 2c-.4.8-.5 2-.1 3A5 5 0 0 0 3 9c0 5 3 6.5 7 7-.7.5-1 1-1 2v1',
    external: 'M5 19 19 5M6 5h13v13',
    download: 'M12 3v12m-5-5 5 5 5-5M4 15v5h16v-5',
    play: 'M7 4 20 12 7 20Z',
    pause: 'M7 5v14M17 5v14',
    menu: 'M3 6h18M3 12h18M3 18h18',
    prev: 'M18 5 8 12l10 7ZM5 5v14',
    next: 'M6 5l10 7-10 7ZM19 5v14',
    left: 'M15 5l-7 7 7 7',
    right: 'M9 5l7 7-7 7',
    close: 'M5 5l14 14M19 5 5 19',
    zoom: 'M4 10V4h6m4 0h6v6m0 4v6h-6m-4 0H4v-6',
    cast: 'M3 8V4h18v16h-6M3 12a8 8 0 0 1 8 8M3 16a4 4 0 0 1 4 4M3 20h.1',
    phone: 'M8 2h8q2 0 2 2v16q0 2-2 2H8q-2 0-2-2V4q0-2 2-2M11 18h2',
    wave: 'M2 10v4m4-8v12m4-15v18m4-13v8m4-11v14m4-9v4',
    disc: 'M22 12a10 10 0 1 0-20 0 10 10 0 1 0 20 0M14 12a2 2 0 1 0-4 0 2 2 0 1 0 4 0M6 12a6 6 0 0 1 6-6m0 12a6 6 0 0 0 6-6',
    layers: 'M2 7l10-5 10 5-10 5zM2 12l10 5 10-5M2 17l10 5 10-5',
  }
  function icon(name) {
    return (
      '<svg aria-hidden="true" viewBox="0 0 24 24" fill="' +
      (['play', 'prev', 'next'].includes(name) ? 'currentColor' : 'none') +
      '" stroke="currentColor" stroke-width="' +
      (name === 'pause' ? 3 : 1.65) +
      '" stroke-linejoin="round" stroke-linecap="round"><path d="' +
      paths[name] +
      '"/></svg>'
    )
  }
  all('[data-icon]').forEach((el) => (el.innerHTML = icon(el.dataset.icon)))
  $('.signal').innerHTML = [6, 15, 22, 11, 17, 6].map((n) => '<b style="height:' + n + 'px"></b>').join('')
  $('.waves g').innerHTML = Array.from(
    { length: 54 },
    (_, i) =>
      '<path d="M-80 ' +
      (540 + i * 2.8) +
      ' C410 ' +
      (880 - i * 6) +
      ' 634 ' +
      (470 - i * 3) +
      ' 928 ' +
      (537 - i * 2) +
      ' S1480 ' +
      (687 + i * 2.8) +
      ' 1710 ' +
      (172 + i * 3) +
      '" stroke-width="' +
      (i === 30 ? 1.6 : 0.72) +
      '" opacity="' +
      (0.03 + 0.23 * Math.exp(-(((i - 30) / 9) ** 2))) +
      '"/>',
  ).join('')
  $('.benefits').innerHTML = [
    ['phone', '扫码点歌', '无需安装手机应用', 'remote'],
    ['wave', '逐字歌词', '对唱分列 · 双语显示', 'remote'],
    ['disc', '氛围画框', '黑胶唱机与静夜画报', 'stage'],
    ['layers', '多音源接入', '兼容 MusicFree 插件', 'start'],
  ]
    .map(
      ([ic, t, d, id]) =>
        '<a href="#' + id + '">' + icon(ic) + '<div><b>' + t + '</b><small>' + d + '</small></div></a>',
    )
    .join('')
  const menu = $('#menu')
  menu.onclick = () => menu.setAttribute('aria-expanded', $('nav').classList.toggle('open'))
  $('nav').onclick = () => {
    if ($('nav').classList.contains('open')) menu.click()
  }

  const pad = (n) => String(n).padStart(2, '0'),
    wrap = (n, len) => (n + len) % len,
    src = (id) =>
      'images/' + (id.includes('/') || id === 'preview-immersive' ? id : 'experience-' + id) + '.webp'
  function choices(selector, names, change) {
    const box = $(selector)
    box.setAttribute('role', 'group')
    box.innerHTML = names.map((label) => '<button>' + label + '</button>').join('')
    const buttons = [...box.children]
    let index = 0
    function set(i, focus = false) {
      index = wrap(i, names.length)
      buttons.forEach((button, j) => button.setAttribute('aria-pressed', j === index))
      const b = buttons[index]
      if (focus) b.focus({ preventScroll: true })
      if (box.scrollWidth > box.clientWidth)
        box.scrollLeft = b.offsetLeft - box.firstChild.offsetLeft - box.clientWidth / 2 + b.offsetWidth / 2
      change(index)
    }
    buttons.forEach((b, i) => (b.onclick = () => set(i)))
    box.onkeydown = (e) => {
      if (['ArrowRight', 'ArrowLeft'].includes(e.key)) {
        e.preventDefault()
        e.stopPropagation()
        set(index + (e.key === 'ArrowLeft' ? -1 : 1), true)
      }
    }
    set(0)
    return (delta) => set(index + delta)
  }
  function swipe(el, fn) {
    let start
    el.addEventListener('touchstart', (e) => (start = e.touches.length === 1 ? e.touches[0] : null), {
      passive: true,
    })
    el.addEventListener(
      'touchend',
      (e) => {
        if (!start) return
        let x = e.changedTouches[0].clientX - start.clientX,
          y = e.changedTouches[0].clientY - start.clientY
        if (Math.abs(x) > Math.max(42, Math.abs(y) * 1.6)) fn(x < 0 ? 1 : -1)
      },
      { passive: true },
    )
  }
  function arrows(box, fn) {
    $(box + ' [data-icon=left]').onclick = () => fn(-1)
    $(box + ' [data-icon=right]').onclick = () => fn(1)
  }
  // Shared lightbox for screenshots, posters and the playback recording.
  const zoom = $('#zoom')
  let album = [],
    position = 0,
    reel
  function view(delta) {
    if (reel) return
    position = wrap(position + delta, album.length)
    const [file, title] = album[position]
    $('.media').innerHTML = '<img src="' + src(file) + '" alt="' + title + '">'
    $('#zoom .caption span').textContent = title
    $('#zoom .row span').textContent = pad(position + 1) + ' / ' + pad(album.length)
  }
  function openGallery(items, i) {
    album = items
    position = i
    view(0)
    zoom.showModal()
  }
  arrows('#zoom', view)
  swipe($('.media'), view)
  $('#zoom [data-icon=close]').onclick = () => zoom.close()
  zoom.onclick = (e) => {
    if (e.target === zoom) zoom.close()
  }
  const scenes = [
    ['home', '首页'],
    ['player', '播放器'],
    ['preview-immersive', '沉浸歌词'],
    ['vinyl', '黑胶唱机'],
  ]
  let scene = 0
  const cycle = choices(
    '.scenes',
    scenes.map((s) => s[1]),
    (i) => {
      scene = i
      $('.hero').dataset.art = i === 0 ? scenes[0][0] : 'home'
      $('.covers').style.opacity = i === 0 ? '1' : '.65'
      const img = $('.tv img')
      img.src = src(scenes[i][0])
      img.alt = scenes[i][1]
    },
  )
  $('.tv').onclick = () => openGallery(scenes, scene)
  swipe($('.tv'), cycle)
  const themeNames = ['极夜暖金', '晨光白瓷', '静谧黑白']
  const theme = choices(
    '.themes',
    themeNames.map((s, i) => '<i style="background:' + ['#f7bf70', '#fff6e8', '#111'][i] + '"></i>' + s),
    (i) => {
      document.documentElement.dataset.theme = i
      $('#theme').title = themeNames[i] + ' · 切换到' + themeNames[(i + 1) % 3]
      $('#theme').setAttribute('aria-label', $('#theme').title)
    },
  )
  $('#theme').onclick = () => theme(1)

  // Silent browser simulation. Only the phone controls and lyric stage share this clock.
  const tracks = [
    [
      'images/covers/light',
      '逆光而行',
      '林晚',
      ['风吹散了最后的云', '我迎着光向你走去', '穿过黄昏的缝隙', '再听见你的呼吸', '暮色落在我掌心'],
      [
        'The last cloud drifts away',
        'I walk to you into the light',
        'Through a crack in the dusk',
        'I hear you breathe again',
        'Dusk rests in my palm',
      ],
    ],
    [
      'images/covers/ocean',
      '月光潮汐',
      '屿蓝',
      ['月光停在窗边', '一封没有寄出的信', '潮汐替我念给你听', '在深蓝色的夜里', '等一声回音'],
      [
        'Moonlight by the window',
        'A letter I never sent',
        'The tide reads it to you',
        'In the deep blue night',
        'Waiting for an echo',
      ],
    ],
    [
      'images/covers/road',
      '夏日公路',
      '南岸来信',
      ['山路拐过清晨', '一片叶子落下来', '听见远方的回声', '穿过雾里的松林', '轻轻落在肩上'],
      [
        'A turn into morning',
        'A leaf falls',
        'An echo in the distance',
        'Through pines in the mist',
        'Softly on my shoulder',
      ],
    ],
  ]
  const art = ['home', 'ocean', 'road']
  choices(
    '.covers',
    tracks.map(
      ([img, name]) =>
        '<img src="' + img + '.webp" title="首页 · ' + name + '" alt="切换到' + name + '的首页">',
    ),
    (i) => {
      scenes[0] = [art[i], '首页 · ' + tracks[i][1]]
      cycle(-scene)
    },
  )
  let track = 0,
    t = 18,
    mode = 0,
    playing = false,
    last,
    raf,
    prev = ''
  const range = $('input'),
    mock = $('.mock'),
    toggle = $('.toggle')
  function draw() {
    const index = Math.floor(t / 4),
      key = [track, index, mode].join()
    if (key !== prev) {
      prev = key
      const [, , , lines, translation] = tracks[track]
      $('.words').classList.toggle('duet', mode === 1)
      $('.words').innerHTML = lines
        .map((_, j) => {
          const k = (j + index) % 5
          const role = ['first', 'second', 'first', 'second', 'both'][k]
          return (
            '<div class="' +
            role +
            '">' +
            (j === 2 ? '<span>' + lines[k] + '</span>' : lines[k]) +
            (mode === 2 ? '<small>' + translation[k] + '</small>' : '') +
            '</div>'
          )
        })
        .join('')
    }
    $('.words').style.setProperty('--fill', (t % 4) * 25 + '%')
    $('.time span').textContent = pad(Math.floor(t / 60)) + ':' + pad(Math.floor(t % 60))
    range.value = Math.floor(t)
  }
  function frame(now) {
    t += (now - last) / 1000
    last = now
    if (t >= 201) selectTrack(1)
    draw()
    if (playing) raf = requestAnimationFrame(frame)
  }
  function play(on) {
    playing = on
    toggle.innerHTML = icon(on ? 'pause' : 'play')
    toggle.setAttribute('aria-label', on ? '暂停模拟播放' : '开始模拟播放')
    $('.status').textContent = on ? '▮▮　正在播放' : '▶　已暂停'
    cancelAnimationFrame(raf)
    if (on) {
      last = performance.now()
      raf = requestAnimationFrame(frame)
    }
    draw()
  }
  const selectTrack = choices(
    '.tracks',
    tracks.map(([img, name]) => '<img alt="" src="' + img + '.webp">' + name),
    (i) => {
      track = i
      t = 18
      const [img, name, artist] = tracks[i]
      all('.cover').forEach((x) => (x.src = img + '.webp'))
      mock.style.setProperty('--photo', 'url(' + img + '.webp)')
      all('.song').forEach((el) => (el.textContent = name))
      all('.artist').forEach((el) => (el.textContent = artist))
      draw()
    },
  )
  choices('.modes', ['逐字歌词', '对唱分列', '双语歌词'], (i) => {
    mode = i
    draw()
  })
  play(false)
  toggle.onclick = () => play(!playing)
  $('.controls [data-icon=next]').onclick = () => selectTrack(1)
  $('.controls [data-icon=prev]').onclick = () => selectTrack(-1)
  range.oninput = () => {
    t = Number(range.value)
    draw()
  }
  // Android recordings and stills retain the app's original colors.
  const film = $('.film video'),
    still = $('.film img'),
    pb = $('.playback')
  function updateFilm() {
    pb.innerHTML = icon(film.paused ? 'play' : 'pause')
    pb.setAttribute('aria-label', film.paused ? '播放实录' : '暂停实录')
  }
  film.onplay = film.onpause = updateFilm
  pb.onclick = () => (film.paused ? film.play().catch(updateFilm) : film.pause())
  const moods = [
    ['vinyl', '黑胶唱机'],
    ['architect', '建筑画框'],
    ['poster', '静夜画报'],
    ['quiet', '纯音乐'],
  ]
  choices(
    '.moods',
    moods.map((m) => m[1]),
    (i) => {
      const [id, name] = moods[i],
        motion = i === 0 || i === 3
      film.pause()
      film.hidden = pb.hidden = !motion
      still.hidden = motion
      if (motion) {
        film.src = 'media/' + id + '.webm'
        film.poster = src(id)
        film.load()
        updateFilm()
      } else {
        still.src = src(id)
        still.alt = name
      }
    },
  )
  $('#watch').onclick = () => {
    zoom.showModal()
    $('#zoom .row').hidden = true
    $('#zoom .caption span').textContent = '逐字歌词 · 沉浸模式 · 黑胶唱机 · 纯音乐（无声实录）'
    $('.media').innerHTML =
      '<video controls autoplay playsinline muted poster="images/experience-player.webp"></video>'
    reel = $('.media video')
    reel.src = 'media/demo.mp4'
  }
  zoom.onclose = () => {
    reel = null
    $('.media').replaceChildren()
    $('#zoom .row').hidden = false
  }
  // Screenshot tour.
  const shots = [
    ['home', '首页', '从上次听到的地方继续。'],
    ['discover', '发现', '浏览歌单、榜单与推荐。'],
    ['library', '我的', '回到收藏、歌单和最近播放。'],
    ['cloud', '云端', '查看已登录音源的歌单和推荐。'],
    ['radio', '电台', '极光电台从收藏、最近播放和音源推荐中自动选歌。'],
    ['search', '搜索', '一次搜索，查看多个音源的结果。'],
    ['player', '播放', '看封面、读歌词，随时调出播放控制。'],
    ['queue', '队列', '查看接下来要听的歌和预计剩余时间。'],
    ['alternates', '换源', '为同一首歌选择其他音源。'],
    ['lyrics', '找歌词', '手动挑选匹配当前录音的歌词。'],
    ['quiet', '纯音乐', '没有歌词时，让封面留在画面中央。'],
    ['sources', '音源', '管理已安装的插件。'],
    ['settings', '设置', '调整外观、护屏与播放偏好。'],
    ['phone', '遥控', '在手机上管理播放和歌单。'],
  ]
  let active = 0
  const browse = choices(
    '.tabs',
    shots.map((s) => s[1]),
    (i) => {
      active = i
      const [id, title, desc] = shots[i]
      $('.shot img').src = src(id)
      $('.shot img').alt = title + ' · 放大截图'
      $('.viewer .caption span').textContent = desc
      $('.viewer small').textContent = pad(i + 1) + ' / ' + shots.length
    },
  )
  arrows('.viewer', browse)
  swipe($('.shot'), browse)
  $('.shot').onclick = () => openGallery(shots, active)
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && $('nav').classList.contains('open')) menu.click()
    if (!['ArrowLeft', 'ArrowRight'].includes(e.key) || e.target.matches('input,video') || reel) return
    const delta = e.key === 'ArrowLeft' ? -1 : 1
    if (zoom.open) view(delta)
    else {
      const rect = $('.shot').getBoundingClientRect()
      if (rect.top < innerHeight * 0.65 && rect.bottom > innerHeight * 0.35) browse(delta)
      else if ($('.tv').getBoundingClientRect().bottom > 100) cycle(delta)
      else return
    }
    e.preventDefault()
  })
  function cards(selector, data) {
    const box = $(selector)
    data.forEach(([id, title], i) => {
      const b = document.createElement('button')
      b.innerHTML =
        (selector === '.devices' ? '<b>' + title + '　↗</b>' : '') +
        '<img loading="lazy" src="' +
        src(id) +
        '" alt="' +
        title +
        '">'
      b.onclick = () => openGallery(data, i)
      box.append(b)
    })
  }
  cards('.devices', [
    ['devices/tablet', '平板'],
    ['devices/car', '车机'],
    ['devices/phone', '安卓手机'],
    ['devices/remote', '网页遥控'],
  ])
  cards(
    '.posters',
    [
      '多端听歌',
      '逐字歌词',
      '氛围画框',
      '聚会点歌',
      '手机遥控',
      '插件接入',
      '云端歌单',
      '极光电台',
      '其他音源',
      '搜索歌词',
    ].map((s, i) => ['posters/' + pad(i + 1), s]),
  )
  arrows('#posters', (delta) => {
    const el = $('.posters'),
      max = el.scrollWidth - el.clientWidth
    const pos = el.scrollLeft + delta * (el.children[1].offsetLeft - el.children[0].offsetLeft)
    el.scrollTo({
      left: pos < -1 ? max : pos > max + 1 ? 0 : pos,
      behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth',
    })
  })
})()
