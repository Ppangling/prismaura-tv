import { chromium } from 'playwright-core'
import { copyFileSync, writeFileSync, readFileSync, mkdirSync } from 'node:fs'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { execFileSync } from 'node:child_process'
import { banner, posters, phones } from './layouts.mjs'
import { remote } from './remote.mjs'

const dir = resolve(process.argv[2])
const css = pathToFileURL(resolve('tools/showcase/posters.css'))
const outputs = new Map()
const browser = await chromium.launch({channel:'chrome'})
try {
  await remote(browser, dir)
  copyFileSync('site/images/icon.png',resolve(dir,'icon.png'))
  const page = await browser.newPage()
  async function render(name, html, width, height) {
    const source = resolve(dir,name+'.html')
    writeFileSync(source, `<!doctype html><html lang="zh-CN"><meta charset="utf-8">
      <link rel="stylesheet" href="${css}"><body>${html}</body></html>`)
    await page.setViewportSize({width,height})
    await page.goto(pathToFileURL(source).href)
    await page.evaluate(async () => {
      await document.fonts.ready
      await Promise.all([...document.images].map(i => i.decode()))
      for (const el of document.querySelectorAll('main img, header, h1, p, footer')) {
        const r = el.getBoundingClientRect()
        if (r.left < 0 || r.right > innerWidth || r.top < 0 || r.bottom > innerHeight)
          throw Error('Clipped: '+(el.src || el.textContent))
      }
    })
    await page.screenshot({path:resolve(dir,name+'.png')})
  }
  function encode(name,destination) {
    execFileSync('cwebp', ['-quiet','-q','92',resolve(dir,name+'.png'),'-o',resolve(dir,name+'.webp')])
    outputs.set(name,destination)
  }
  await render('prismaura',banner,1600,830)
  await render('paired',phones,1920,1080)
  encode('prismaura','prismaura')
  encode('paired','experience-phone')
  encode('remote','devices/remote')
  for (const {name,html} of posters) {
    await render(name,html,1200,1600)
    encode(name,'posters/'+name)
  }
  for (const name of ['home','discover','library','cloud','settings','sources','search','player','lyrics','alternates','quiet','radio','vinyl','ocean','road','queue','architect','poster']) {
    outputs.set(name, 'experience-'+name)
  }
  for (const name of ['car','phone','tablet']) outputs.set(name,'devices/'+name)
  outputs.set('immersion','preview-immersive')
  const tiles = posters.map(({name})=>`<img src="${name}.webp" width="360" height="480">`).join('')
  await render('overview',`<div style="display:grid;grid-template-columns:repeat(5,360px);gap:12px;padding:12px;background:#eee">${tiles}</div>`,1872,996)
} finally { await browser.close() }

// Publish only after every capture and poster has rendered.
for (const name of outputs.keys()) {
  const data = readFileSync(resolve(dir,name+'.webp'))
  if (data.length < 5000 || data.toString('ascii',8,12) !== 'WEBP') throw Error('Invalid image: '+name)
}
// Re-encode the four silent takes with continuous timestamps for seeking.
const clips = ['listen','verse','vinyl','quiet']
execFileSync('ffmpeg', [
  '-nostdin', '-loglevel', 'error', '-y',
  ...clips.flatMap(name => ['-i', resolve(dir, name+'.mp4')]),
  '-filter_complex', clips.map((_, i) =>
    '['+i+':v]fps=24,'+(i < 2 ? 'trim=duration=5.4,' : '')+'setpts=PTS-STARTPTS[v'+i+']'
  ).join(';')+';[v0][v1][v2][v3]concat=n=4:v=1:a=0',
  '-an', '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-crf', '18', '-movflags', '+faststart',
  resolve(dir, 'demo.mp4')
])
for (const name of ['vinyl.webm', 'quiet.webm', 'demo.mp4']) {
  copyFileSync(resolve(dir,name),resolve('site/media',name))
}
for (const [name,target] of outputs) {
  const path = resolve('site/images',target+'.webp')
  mkdirSync(resolve(path,'..'), {recursive:true})
  copyFileSync(resolve(dir,name+'.webp'),path)
}
console.log('Poster overview:',resolve(dir,'overview.png'))
