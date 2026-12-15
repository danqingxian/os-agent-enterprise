// Invoked from frontend/ by verify-v2.py. Requires Playwright and a built Vue app.
const { chromium } = require('playwright')
;(async () => {
  const { preview } = await import('vite')
  const port = Number(process.env.TEST_PORT)
  const server = await preview({ preview: {
    host: '127.0.0.1', port, strictPort: true,
    proxy: { '/api': { target: process.env.TEST_BASE, changeOrigin: true } },
  } })
  let browser
  try {
    browser = await chromium.launch({ executablePath: process.env.CHROME_PATH || undefined, headless: true })
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
    const errors = []
    page.on('pageerror', error => errors.push(error.message))
    const origin = 'http://127.0.0.1:' + port
    await page.goto(origin + '/runtime')
    await page.locator('input[autocomplete=username]').fill('admin')
    await page.locator('input[autocomplete=current-password]').fill(process.env.TEST_PASSWORD)
    await page.locator('button[type=submit]').click()
    await page.waitForURL('**/runtime')
    const start = page.getByRole('button', { name: '开始巡检' })
    await start.click()
    await page.getByText('evidence.txt', { exact: false }).first().waitFor({ timeout: 45000 })
    await page.screenshot({ path: '../logs/verified-runtime.png', fullPage: true })
    if (errors.length) throw new Error(errors.join('\n'))
    console.log('Browser login, run and tool evidence OK')
  } finally {
    await browser?.close()
    await new Promise(resolve => server.httpServer.close(resolve))
  }
})().catch(e => { console.error(e.message); process.exitCode = 1 })
