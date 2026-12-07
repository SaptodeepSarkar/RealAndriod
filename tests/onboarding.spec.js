const { test, expect } = require('@playwright/test');
const path = require('node:path');
const { pathToFileURL } = require('node:url');

const PAGE_URL = pathToFileURL(
  path.join(__dirname, '..', 'docs', 'Ui', 'onboarding-phase-1.html')
).href;

function parseColor(value) {
  const match = value.match(/rgba?\(([^)]+)\)/);
  if (!match) throw new Error(`Not a color: ${value}`);
  const [r, g, b, a = 1] = match[1].split(/[\s,/]+/).filter(Boolean).map(Number);
  return { r, g, b, a };
}

function luminance({ r, g, b }) {
  const channel = (v) => {
    const s = v / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
}

function contrastRatio(fg, bg) {
  const [lighter, darker] = [luminance(fg), luminance(bg)].sort((a, b) => b - a);
  return (lighter + 0.05) / (darker + 0.05);
}

async function computedPair(page, selector, bgSelector) {
  return page.evaluate(
    ({ selector, bgSelector }) => {
      const el = document.querySelector(selector);
      const bgEl = document.querySelector(bgSelector);
      return {
        color: getComputedStyle(el).color,
        background: getComputedStyle(bgEl).backgroundColor,
        fontSize: parseFloat(getComputedStyle(el).fontSize),
      };
    },
    { selector, bgSelector }
  );
}

test.beforeEach(async ({ page }) => {
  await page.goto(PAGE_URL, { waitUntil: 'load' });
});

test('renders the first onboarding step with its copy and action', async ({ page }) => {
  await expect(page).toHaveTitle(/RealAndriod — Onboarding, step 1/);
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(
    'Your apps, floating in your room'
  );
  await expect(page.locator('.lede')).toContainText('Pin any Android app as a window');
  await expect(page.locator('.step')).toContainText('1 of 3');
  await expect(page.getByRole('button', { name: 'Continue' })).toBeEnabled();
  await expect(page.getByText('Camera stays on this device')).toBeVisible();
});

test('loads every photograph used by the scene', async ({ page }) => {
  const images = page.locator('img');
  await expect(images).toHaveCount(3);

  const states = await images.evaluateAll((els) =>
    els.map((img) => ({
      src: img.getAttribute('src'),
      complete: img.complete,
      width: img.naturalWidth,
      height: img.naturalHeight,
    }))
  );

  expect(states.every((img) => img.src && img.complete)).toBe(true);
  expect(states.every((img) => img.width > 0 && img.height > 0)).toBe(true);
  expect(states.map((img) => img.src)).toEqual([
    'assets/passthrough-room.jpg',
    'assets/lake-cover.jpg',
    'assets/lake-cover.jpg',
  ]);
});

test('uses the product window chrome in the scene', async ({ page }) => {
  const space = page.locator('.space');
  await expect(space).toHaveAttribute('aria-hidden', 'true');

  const focused = page.locator('.win-focus');
  await expect(focused.locator('.win-title')).toHaveText('Photos');
  await expect(focused.locator('.grab')).toHaveCount(1);
  await expect(focused.locator('.action i')).toHaveCount(2);
  await expect(focused.locator('.corner')).toHaveCount(2);

  const player = page.locator('.win-back');
  await expect(player.locator('.win-title')).toHaveText('Now playing');
  await expect(player.locator('.corner')).toHaveCount(2);
});

test('keeps the camera / copy split on a phone viewport', async ({ page }) => {
  const geometry = await page.evaluate(() => {
    const phone = document.querySelector('.phone').getBoundingClientRect();
    const world = document.querySelector('.world').getBoundingClientRect();
    const sheet = document.querySelector('.sheet').getBoundingClientRect();
    const headline = document.querySelector('h1').getBoundingClientRect();
    const button = document.querySelector('.next').getBoundingClientRect();
    return {
      phone: { width: phone.width, height: phone.height },
      ratio: world.height / phone.height,
      sheetTop: sheet.top,
      headlineTop: headline.top,
      button: { top: button.top, bottom: button.bottom, height: button.height },
      scrollWidth: document.documentElement.scrollWidth,
      innerWidth: window.innerWidth,
      innerHeight: window.innerHeight,
    };
  });

  expect(geometry.ratio).toBeGreaterThan(0.55);
  expect(geometry.ratio).toBeLessThan(0.66);
  expect(geometry.scrollWidth).toBeLessThanOrEqual(geometry.innerWidth);
  expect(geometry.headlineTop).toBeGreaterThanOrEqual(geometry.sheetTop);
  expect(geometry.button.height).toBeGreaterThanOrEqual(44);
  expect(geometry.button.bottom).toBeLessThanOrEqual(geometry.innerHeight);
});

test.describe('small phone', () => {
  test.use({ viewport: { width: 360, height: 740 } });

  test('does not overflow or clip on a small phone', async ({ page }) => {
    const layout = await page.evaluate(() => {
      const button = document.querySelector('.next').getBoundingClientRect();
      const headline = document.querySelector('h1').getBoundingClientRect();
      return {
        scrollWidth: document.documentElement.scrollWidth,
        innerWidth: window.innerWidth,
        buttonTop: button.top,
        buttonBottom: button.bottom,
        headlineTop: headline.top,
        innerHeight: window.innerHeight,
      };
    });

    expect(layout.scrollWidth).toBeLessThanOrEqual(layout.innerWidth);
    expect(layout.headlineTop).toBeGreaterThan(0);
    expect(layout.buttonBottom).toBeLessThanOrEqual(layout.innerHeight);
    expect(layout.buttonTop).toBeGreaterThan(0);
  });
});

test.describe('desktop framing', () => {
  test.use({ viewport: { width: 1200, height: 1000 } });

  test('presents a framed phone on desktop', async ({ page }) => {
    const frame = await page.evaluate(() => {
      const phone = document.querySelector('.phone');
      const box = phone.getBoundingClientRect();
      return {
        width: box.width,
        height: box.height,
        left: box.left,
        radius: getComputedStyle(phone).borderTopLeftRadius,
        bodyPadding: getComputedStyle(document.body).padding,
      };
    });

    expect(frame.width).toBeLessThanOrEqual(431);
    expect(frame.width).toBeGreaterThanOrEqual(420);
    expect(frame.height).toBeLessThanOrEqual(901);
    expect(frame.left).toBeGreaterThan(0);
    expect(frame.radius).toBe('44px');
    expect(frame.bodyPadding).toBe('24px');
  });
});

test('keeps the primary action keyboard reachable and visible', async ({ page }) => {
  await page.keyboard.press('Tab');

  const state = await page.evaluate(() => {
    const active = document.activeElement;
    const style = getComputedStyle(active);
    return {
      isButton: active?.classList.contains('next'),
      outlineStyle: style.outlineStyle,
      outlineWidth: style.outlineWidth,
    };
  });

  expect(state.isButton).toBe(true);
  expect(state.outlineStyle).toBe('solid');
  expect(state.outlineWidth).toBe('2px');
});

test('meets contrast for body copy and the primary action', async ({ page }) => {
  const lede = await computedPair(page, '.lede', '.sheet');
  const privacy = await computedPair(page, '.privacy', '.sheet');
  const button = await computedPair(page, '.next', '.next');
  const headline = await computedPair(page, 'h1', '.sheet');

  expect(contrastRatio(parseColor(lede.color), parseColor(lede.background))).toBeGreaterThanOrEqual(4.5);
  expect(contrastRatio(parseColor(privacy.color), parseColor(privacy.background))).toBeGreaterThanOrEqual(4.5);
  expect(contrastRatio(parseColor(button.color), parseColor(button.background))).toBeGreaterThanOrEqual(4.5);
  expect(contrastRatio(parseColor(headline.color), parseColor(headline.background))).toBeGreaterThanOrEqual(3);
});

test('keeps every preview label at 11px or larger', async ({ page }) => {
  const sizes = await page.evaluate(() => {
    const selectors = ['.win-title', '.win-caption span', '.player-meta span', '.player-times'];
    return selectors.map((selector) => ({
      selector,
      size: parseFloat(getComputedStyle(document.querySelector(selector)).fontSize),
    }));
  });

  for (const { selector, size } of sizes) {
    expect(size, selector).toBeGreaterThanOrEqual(11);
  }
});

test('uses sentence-case copy without exclamation marks or emoji', async ({ page }) => {
  const text = await page.locator('main').innerText();

  expect(text).not.toMatch(/!/);
  expect(text).not.toMatch(/\p{Extended_Pictographic}/u);
  expect(text).toContain('Your apps, floating in your room');
  expect(text).toContain('Continue');
});

test('honours reduced motion', async ({ page }) => {
  const durations = await page.evaluate(() => {
    const headline = getComputedStyle(document.querySelector('h1'));
    const button = getComputedStyle(document.querySelector('.next'));
    return {
      animation: parseFloat(headline.animationDuration),
      transition: parseFloat(button.transitionDuration),
    };
  });

  expect(durations.animation).toBeLessThanOrEqual(0.01);
  expect(durations.transition).toBeLessThanOrEqual(0.01);
});

test('uses one short entrance and no looping motion', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'no-preference' });

  const motion = await page.evaluate(() => {
    const headline = parseFloat(getComputedStyle(document.querySelector('h1')).animationDuration);
    const loops = [...document.querySelectorAll('*')].filter(
      (el) => getComputedStyle(el).animationIterationCount === 'infinite'
    ).length;
    const catchAll = [...document.querySelectorAll('*')].filter((el) => {
      const style = getComputedStyle(el);
      return (
        style.transitionProperty === 'all' &&
        style.transitionDuration.split(',').some((d) => parseFloat(d) > 0)
      );
    }).length;
    return { headline, loops, catchAll };
  });

  expect(motion.headline).toBeGreaterThan(0);
  expect(motion.headline).toBeLessThanOrEqual(1);
  expect(motion.loops).toBe(0);
  expect(motion.catchAll).toBe(0);
});

test('raises no uncaught page errors', async ({ page }) => {
  const errors = [];
  page.on('pageerror', (error) => errors.push(error.message));

  await page.reload({ waitUntil: 'load' });
  await page.waitForTimeout(150);

  expect(errors).toEqual([]);
});
