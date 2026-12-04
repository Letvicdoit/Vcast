// Plays OBS's Vcast stream through the TV browser page (http://<pc>:8090/tv) in Chromium
// and measures OBS -> browser picture latency: obs-websocket (via tests/obs_flip.py) flips a
// white colour source, and the page's <video> is sampled for the change.
//   node tests/tv_browser_test.js [base-url] [flips]
const { chromium } = require('playwright');
const { execFileSync } = require('child_process');
const base = process.argv[2] || 'http://127.0.0.1:8090';
const flips = Number(process.argv[3] || 10);
const flip = (arg) => execFileSync('python3', [__dirname + '/obs_flip.py', arg]).toString().trim();

(async () => {
  const browser = await chromium.launch({ args: ['--autoplay-policy=no-user-gesture-required'] });
  const page = await browser.newPage({ viewport: { width: 1280, height: 720 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(base + '/tv');
  await page.keyboard.press('Enter'); // "Start (with sound)"
  await page.waitForFunction(() => {
    const v = document.querySelector('video');
    return v && v.videoWidth > 0 && v.currentTime > 1;
  }, null, { timeout: 20000 });
  const info = await page.evaluate(() => {
    const v = document.querySelector('video');
    return { width: v.videoWidth, height: v.videoHeight, muted: v.muted,
      panelHidden: document.getElementById('panel').className === 'hidden' };
  });
  console.log('playing', JSON.stringify(info));

  // Sample the picture brightness in the page every animation frame.
  await page.evaluate(() => {
    const v = document.querySelector('video');
    const c = document.createElement('canvas');
    c.width = 16; c.height = 9;
    const g = c.getContext('2d');
    window.samples = [];
    (function tick() {
      g.drawImage(v, 0, 0, 16, 9);
      const d = g.getImageData(0, 0, 16, 9).data;
      let sum = 0;
      for (let i = 0; i < d.length; i += 4) sum += d[i];
      window.samples.push([performance.timeOrigin + performance.now(), sum / (d.length / 4)]);
      if (window.samples.length > 5000) window.samples.splice(0, 2500);
      requestAnimationFrame(tick);
    })();
  });
  flip('setup');
  await page.waitForTimeout(1500);
  const results = [];
  for (let i = 0; i < flips * 2; i++) {
    const bright = i % 2 === 0;
    const t0 = Date.now();
    flip(bright ? 'on' : 'off');
    const t1 = await page.evaluate(([t0, bright]) => new Promise((resolve) => {
      const end = Date.now() + 5000;
      (function check() {
        const hit = window.samples.find(([t, l]) => t >= t0 && (l > 128) === bright);
        if (hit) return resolve(hit[0]);
        if (Date.now() > end) return resolve(null);
        setTimeout(check, 5);
      })();
    }), [t0, bright]);
    if (t1) results.push(t1 - t0);
    await page.waitForTimeout(600);
  }
  flip('cleanup');
  results.sort((a, b) => a - b);
  if (results.length) {
    console.log(`browser latency ms: min ${results[0].toFixed(0)}  median ${results[results.length >> 1].toFixed(0)}  max ${results[results.length - 1].toFixed(0)}  (n=${results.length})`);
  }
  if (errors.length) console.log('page errors', errors);
  await browser.close();
})().catch((e) => { console.error(e); process.exit(1); });
