import test from 'node:test';
import assert from 'node:assert/strict';
import { encodeQrMatrix, renderQrDataUrl, renderQrSvg } from './qr-code';

function hasFinderPattern(modules: boolean[][], top: number, left: number): boolean {
  for (let r = 0; r < 7; r += 1) {
    for (let c = 0; c < 7; c += 1) {
      const border = r === 0 || r === 6 || c === 0 || c === 6;
      const center = r >= 2 && r <= 4 && c >= 2 && c <= 4;
      if (modules[top + r]![left + c] !== (border || center)) {
        return false;
      }
    }
  }
  return true;
}

test('encodeQrMatrix produces square QR with three valid 7x7 finder patterns', () => {
  const url = 'https://viewer.zhuoyusmart.top/public/model-preview#bmshare_test_token_123456';
  const { size, modules } = encodeQrMatrix(url);

  assert.equal(modules.length, size);
  assert.ok(size >= 29);
  assert.equal((size - 17) % 4, 0);
  assert.equal(hasFinderPattern(modules, 0, 0), true);
  assert.equal(hasFinderPattern(modules, 0, size - 7), true);
  assert.equal(hasFinderPattern(modules, size - 7, 0), true);
  assert.equal(modules[size - 8]![8], true);
});

test('renderQrSvg and renderQrDataUrl output crisp SVG and data URI', () => {
  const svg = renderQrSvg('https://viewer.zhuoyusmart.top/public/model-preview#abc', { sizePx: 256, quietZone: 4 });
  assert.ok(svg.startsWith('<svg xmlns="http://www.w3.org/2000/svg"'));
  assert.ok(svg.includes('width="256" height="256"'));
  assert.ok(svg.includes('<path d="M'));

  const uri = renderQrDataUrl('https://viewer.zhuoyusmart.top/public/model-preview#abc');
  assert.ok(uri.startsWith('data:image/svg+xml;charset=utf-8,'));
});
