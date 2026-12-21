// node frontend/d/tests/browser-accounts.mjs <backend.jar> [output]
// 始终启动独立进程和内存库，不接收外部 URL，不接触正在运行的联调库。
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { spawn } from 'node:child_process'
import { waitForReady } from './backend-ready.mjs'
import { mkdir } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { createInterface } from 'node:readline'
import { chromium } from 'playwright-core'
import { unifiedRide } from './unified-ride.mjs'
import { teamRide } from './team-ride.mjs'
import { contractFixture } from './map-contract.mjs'

const [jar, output] = process.argv.slice(2)
if (!jar) throw Error('请指定刚构建的后端 JAR 文件')
const password = randomUUID()
const adminPassword = randomUUID()
const offline = process.argv.includes('--map-contract')
const throughTeam = process.argv.includes('--team')
if (throughTeam && !offline) throw Error('--team 需要同时指定 --map-contract，仅测试本机隔离服务')
if (offline && process.argv.includes('--amap')) throw Error('请选择高德实测或隔离契约测试之一')
const fixture = offline ? await contractFixture() : null
const backend = spawn(
  'java',
  [
    '-jar',
    resolve(jar),
    '--server.address=127.0.0.1',
    '--server.port=0',
    '--spring.datasource.url=jdbc:h2:mem:auth_web;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1',
    '--spring.data.redis.host=127.0.0.1',
    '--spring.data.redis.port=1',
  ],
  {
    env: { ...process.env, ...fixture?.env, RIDE_ADMIN_USERNAME: 'admin', RIDE_ADMIN_PASSWORD: adminPassword },
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'inherit'],
  },
)

let browser
const errors = []
async function restrictFixtureNetwork(context, url) {
  if (!offline) return
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === url ? route.continue() : route.abort(),
  )
}
async function page(url, width = 1280, height = 800) {
  const p = await browser.newPage({ viewport: { width, height }, locale: 'zh-CN' })
  await restrictFixtureNetwork(p.context(), url)
  p.setDefaultTimeout(18000)
  p.on('pageerror', (error) => errors.push(error.message))
  return p
}
async function shot(p, name) {
  assert.equal(
    await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
    true,
    name,
  )
  if (output)
    await p.screenshot({
      path: join(output, name + '.png'),
      fullPage: true,
      mask: [p.locator('input[type=password]:not(:placeholder-shown)')],
      maskColor: '#f2f2ef',
    })
}
async function anonymous(p) {
  await p.waitForSelector('#accessForm')
  // 登录脚本位于表单后面，表单出现时失效提示和按钮绑定可能还未初始化。
  await p.waitForLoadState('domcontentloaded')
  assert.equal(
    await p.locator('nav, #workspace, #role:visible, #confirmPassword:visible').count(),
    0,
  )
}
async function login(p, name, secret) {
  await p.fill('#username', name)
  await p.fill('#password', secret)
  await p.click('#login')
}
async function register(p, name, driver = false) {
  await p.click('#register')
  if (driver) await p.check('input[value=DRIVER]')
  await p.fill('#username', name)
  await p.fill('#nickname', driver ? '测试司机' : '小秦')
  await p.fill('#password', password)
  await p.fill('#confirmPassword', password)
  await p.click('#login')
  await p.waitForSelector('#workspace')
}
try {
  if (output) await mkdir(output, { recursive: true })
  const url = await new Promise((resolve, reject) => {
    let port
    const timer = setTimeout(() => reject(Error('后端启动超时')), 95000)
    backend.once('error', reject)
    backend.once('exit', () => {
      clearTimeout(timer)
      reject(Error('后端提前退出'))
    })
    createInterface({ input: backend.stdout }).on('line', (line) => {
      const match = /Tomcat started on port (\d+)/.exec(line)
      if (match) port = match[1]
      if (port && line.includes('Started RideApplication')) {
        clearTimeout(timer)
        resolve('http://127.0.0.1:' + port)
      }
      if (line.includes(' ERROR ')) console.error(line.slice(0, 170).replace(/[a-f0-9]{32}/gi, '[hidden]'))
      const failure = line.match(/^(?:Caused by: )?([\w.]+(?:Exception|Error))\b/)
      if (failure) console.error('Server exception type', failure[1])
    })
  })
  await waitForReady(url)
  browser = await chromium.launch({
    headless: true,
    ...(process.env.D_BROWSER_EXE
      ? { executablePath: process.env.D_BROWSER_EXE }
      : { channel: 'msedge' }),
  })
  const { integrated } = await (await fetch(url + '/api/ui/manifest')).json()
  if (throughTeam || process.argv.includes('--require-unified')) assert.equal(integrated, true, '缺少一体化前端')
  const rider = await page(url)
  await rider.goto(url + '/orders.html')
  await anonymous(rider)
  await shot(rider, 'login')
  await rider.click('#register')
  const duplicate = await rider.request.post(url + '/api/auth/register', {
    data: { username: 'test_driver', password, role: 'DRIVER' },
  })
  assert.equal(duplicate.status(), 200)
  await rider.fill('#username', 'test_driver')
  await rider.getByText(/用户名已存在/).waitFor()
  await shot(rider, 'registration')
  await rider.fill('#username', 'rider_a')
  await rider.getByText('用户名可用').waitFor()
  await rider.fill('#password', '短密码')
  await rider.fill('#confirmPassword', 'mismatch')
  await rider.click('#login')
  assert.match(await rider.innerText('#passwordStatus'), /至少/)
  assert.match(await rider.innerText('#confirmPasswordStatus'), /不一致/)
  await rider.fill('#password', '中'.repeat(25))
  assert.match(await rider.innerText('#passwordStatus'), /72 字节/)
  await rider.click('#register')
  await register(rider, 'rider_a')
  await rider.waitForSelector('#historyList', { state: 'attached' })
  await rider.waitForSelector('#identity')
  assert.match(await rider.innerText('#identity'), /小秦.*乘客/)
  if (integrated) {
    assert.equal(new URL(rider.url()).pathname, '/history.html')
    assert.equal(await rider.locator('#create, #estimate').count(), 0)
    await rider.goto(url + '/pricing.html')
    await rider.waitForURL(url + '/passenger/')
    await rider.waitForSelector('#map-origin')
  } else {
    assert.equal(await rider.locator('nav a[href="/pricing.html"]').count(), 0)
  }
  await rider.click('nav a[href="/finance.html"]')
  await rider.waitForSelector('#balance dt')
  console.log('PASS login, duplicate username, validation, passenger, pricing, wallet')
  const mobile = await page(url, 390, 844)
  await mobile.goto(url + '/')
  await anonymous(mobile)
  await shot(mobile, 'mobile-login')
  await mobile.click('#register')
  await mobile.check('input[value=DRIVER]')
  await shot(mobile, 'mobile-registration')
  await mobile.close()
  await rider.click('a[href="/account.html"]')
  await rider.waitForSelector('#profileForm')
  await rider.fill('#nickname', '小秦改名')
  await rider.click('#profileForm button')
  await rider.getByText('昵称已保存').waitFor()
  await shot(rider, 'account')
  const previous = await page(url)
  await previous.goto(url + '/finance.html')
  await login(previous, 'rider_a', password)
  await previous.waitForSelector('#balance dt')
  const next = randomUUID()
  await rider.fill('#currentPassword', 'bad-password')
  await rider.fill('#newPassword', next)
  await rider.fill('#confirmPassword', next)
  await rider.click('#passwordForm button[type=submit]')
  await rider.getByText('原密码错误').waitFor()
  await rider.fill('#currentPassword', password)
  await rider.click('#passwordForm button[type=submit]')
  await anonymous(rider)
  await previous.evaluate(() => window.dispatchEvent(new Event('focus')))
  await anonymous(previous)
  await previous.locator('#feedback').filter({ hasText: /登录已失效/ }).waitFor()
  await login(rider, 'rider_a', password)
  await rider.getByText('用户名或密码错误').waitFor()
  await login(rider, 'rider_a', next)
  await rider.waitForSelector('#identity')
  assert.match(await rider.innerText('#identity'), /小秦改名/)
  await rider.click('nav a[href="/history.html"]')
  await rider.waitForSelector('#historyTitle')
  await rider.click('#logout')
  await anonymous(rider)
  await rider.goBack()
  await anonymous(rider)
  await rider.goto(url + '/finance.html?orderId=82')
  await anonymous(rider)
  await login(rider, 'rider_a', next)
  await rider.waitForSelector('#balance dt')
  assert.equal(await rider.locator('[name=orderId]').first().inputValue(), '82')
  await rider.click('#logout')
  await anonymous(rider)
  await rider.goto(url + '/pricing.html')
  await anonymous(rider)
  await login(rider, 'admin', adminPassword)
  await rider.waitForSelector('#admin')
  console.log('PASS nickname, password, logout, back, deep links, role change')
  if (throughTeam) {
    await teamRide({browser, backendPort: Number(new URL(url).port), password, adminPassword, shot})
  } else if (integrated) {
    // 同一浏览器上下文的三个标签页。设备只返回 500 公里精度的位置，不能让它参加派单。
    const context = await browser.newContext({
      locale: 'zh-CN', permissions: ['geolocation'],
      geolocation: { longitude: 87.61, latitude: 43.82, accuracy: 500000 },
    })
    await restrictFixtureNetwork(context, url)
    async function tab(width = 1280, height = 860) {
      const p = await context.newPage()
      await p.setViewportSize({ width, height })
      p.setDefaultTimeout(16000)
      p.on('pageerror', (e) => errors.push(e.message))
      return p
    }
    const clients = { rider: await tab(), driver: await tab(390, 844), admin: await tab() }
    try {
      await unifiedRide({ ...clients, password, adminPassword, url, shot,
        checkMap: offline || process.argv.includes('--amap'),
      })
    } catch (error) {
      for (const p of Object.values(clients)) {
        console.error(new URL(p.url()).pathname, (await p.innerText('body')).slice(0, 480))
      }
      console.error(errors)
      throw error
    }
    await context.close()
  }
  assert.deepEqual(errors, [])
} finally {
  backend.kill()
  fixture?.close()
  await browser?.close()
}
