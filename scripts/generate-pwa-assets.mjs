#!/usr/bin/env node
// Every Clawkie picture comes from one sprite, scripts/pwa-source/clawkie.png (one image pixel per art pixel).
// Sizes of 96 and up draw it at a whole-number scale so its pixels stay square.
import { execFileSync } from 'node:child_process';
import { copyFileSync, mkdirSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { appleTouchIconSizes, iconSizes, maskableIconSizes, splashSizes } from './pwa-assets-meta.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const publicDir = resolve(root, 'client/public');
const iconsDir = resolve(publicDir, 'icons');
const splashDir = resolve(publicDir, 'splash');
const androidRes = resolve(root, 'android/app/src/main/res');
const sprite = resolve(root, 'scripts/pwa-source/clawkie.png');
const SPRITE_WIDTH = 49;
const NIGHT = '#08040f';
// Dusk over the highway, top to bottom, as [color, where it starts].
const DUSK = [['#320955', 0], ['#5c0a8c', 0.6], ['#b512b5', 0.7], ['#ff4fb0', 0.8], ['#ffc52e', 0.9]];

function magick(args) {
  try {
    execFileSync('magick', args, { stdio: ['ignore', 'ignore', 'inherit'] });
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
    console.error('ImageMagick `magick` is required. Install it, then run `npm run pwa:assets` again.');
    process.exit(1);
  }
}

const scaled = (scale) => ['(', sprite, '-filter', 'point', '-resize', `${scale * 100}%`, ')'];

/** Clawkie from the button up, standing in front of the sunset. */
function writeIcon(size, output, { width = 0.88, top = 0.06, background = true } = {}) {
  const scale = Math.max(1, Math.floor((size * width) / SPRITE_WIDTH));
  const bands = background
    ? DUSK.flatMap(([color, start]) => ['-fill', color, '-draw', `rectangle 0,${Math.round(size * start)} ${size},${size}`])
    : [];
  magick([
    '-size', `${size}x${size}`, 'xc:none', ...bands, ...scaled(scale),
    '-gravity', 'north', '-geometry', `+0+${Math.round(size * top)}`, '-composite', '-strip', output,
  ]);
}

/** Below 96px a whole-number scale is too small, so shrink a large icon instead. */
function writeSmallIcon(size, output) {
  const large = resolve(iconsDir, 'icon-512x512.png');
  magick([large, '-filter', 'box', '-resize', `${size}x${size}`, '-strip', output]);
}

function writeSplash(width, height, output) {
  const scale = Math.floor((Math.min(width, height) * 0.4) / SPRITE_WIDTH);
  magick(['-size', `${width}x${height}`, `xc:${NIGHT}`, ...scaled(scale), '-gravity', 'center', '-composite', '-alpha', 'off', '-strip', output]);
}

export function generateAssets() {
  mkdirSync(iconsDir, { recursive: true });
  mkdirSync(splashDir, { recursive: true });
  mkdirSync(resolve(publicDir, 'art'), { recursive: true });

  for (const size of [...iconSizes].sort((a, b) => b - a)) {
    const output = resolve(iconsDir, `icon-${size}x${size}.png`);
    if (size >= 96) writeIcon(size, output);
    else writeSmallIcon(size, output);
  }
  for (const size of maskableIconSizes) {
    writeIcon(size, resolve(iconsDir, `icon-maskable-${size}x${size}.png`), { width: 0.62, top: 0.17 });
  }
  copyFileSync(resolve(iconsDir, 'icon-180x180.png'), resolve(iconsDir, 'apple-touch-icon.png'));
  for (const size of appleTouchIconSizes) {
    copyFileSync(resolve(iconsDir, `icon-${size}x${size}.png`), resolve(iconsDir, `apple-touch-icon-${size}x${size}.png`));
  }
  for (const [width, height] of splashSizes) {
    writeSplash(width, height, resolve(splashDir, `apple-splash-${width}-${height}.png`));
  }

  magick([...scaled(2), '-strip', resolve(publicDir, 'art/clawkie.png')]);

  for (const [density, size] of [['mdpi', 48], ['hdpi', 72], ['xhdpi', 96], ['xxhdpi', 144], ['xxxhdpi', 192]]) {
    for (const name of ['ic_launcher', 'ic_launcher_round']) {
      const output = resolve(androidRes, `mipmap-${density}/${name}.png`);
      if (size >= 96) writeIcon(size, output);
      else writeSmallIcon(size, output);
    }
  }
  const launcher = resolve(androidRes, 'mipmap-xxxhdpi');
  writeIcon(512, resolve(launcher, 'ic_launcher_legacy.png'));
  writeIcon(512, resolve(launcher, 'ic_launcher_foreground.png'), { width: 0.6, top: 0.17, background: false });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  generateAssets();
}
