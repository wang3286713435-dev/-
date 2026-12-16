// Pure ISO/IEC 18004 Byte-mode QR code generator (Error Correction Level M, Versions 1..15).
// Used strictly locally in-browser so public preview URLs never leave the page.

type VersionSpec = {
  version: number;
  dataCodewords: number;
  eccPerBlock: number;
  g1Blocks: number;
  g1Data: number;
  g2Blocks: number;
  g2Data: number;
  alignment: readonly number[];
};

const VERSIONS: readonly VersionSpec[] = [
  { version: 1, dataCodewords: 16, eccPerBlock: 10, g1Blocks: 1, g1Data: 16, g2Blocks: 0, g2Data: 0, alignment: [] },
  { version: 2, dataCodewords: 28, eccPerBlock: 16, g1Blocks: 1, g1Data: 28, g2Blocks: 0, g2Data: 0, alignment: [6, 18] },
  { version: 3, dataCodewords: 44, eccPerBlock: 26, g1Blocks: 1, g1Data: 44, g2Blocks: 0, g2Data: 0, alignment: [6, 22] },
  { version: 4, dataCodewords: 64, eccPerBlock: 18, g1Blocks: 2, g1Data: 32, g2Blocks: 0, g2Data: 0, alignment: [6, 26] },
  { version: 5, dataCodewords: 86, eccPerBlock: 24, g1Blocks: 2, g1Data: 43, g2Blocks: 0, g2Data: 0, alignment: [6, 30] },
  { version: 6, dataCodewords: 108, eccPerBlock: 16, g1Blocks: 4, g1Data: 27, g2Blocks: 0, g2Data: 0, alignment: [6, 34] },
  { version: 7, dataCodewords: 124, eccPerBlock: 18, g1Blocks: 4, g1Data: 31, g2Blocks: 0, g2Data: 0, alignment: [6, 22, 38] },
  { version: 8, dataCodewords: 154, eccPerBlock: 22, g1Blocks: 2, g1Data: 38, g2Blocks: 2, g2Data: 39, alignment: [6, 24, 42] },
  { version: 9, dataCodewords: 182, eccPerBlock: 22, g1Blocks: 3, g1Data: 36, g2Blocks: 2, g2Data: 37, alignment: [6, 26, 46] },
  { version: 10, dataCodewords: 216, eccPerBlock: 26, g1Blocks: 4, g1Data: 43, g2Blocks: 1, g2Data: 44, alignment: [6, 28, 50] },
  { version: 11, dataCodewords: 254, eccPerBlock: 30, g1Blocks: 1, g1Data: 50, g2Blocks: 4, g2Data: 51, alignment: [6, 30, 54] },
  { version: 12, dataCodewords: 290, eccPerBlock: 22, g1Blocks: 6, g1Data: 36, g2Blocks: 2, g2Data: 37, alignment: [6, 32, 58] },
  { version: 13, dataCodewords: 334, eccPerBlock: 22, g1Blocks: 8, g1Data: 37, g2Blocks: 1, g2Data: 38, alignment: [6, 34, 62] },
  { version: 14, dataCodewords: 365, eccPerBlock: 24, g1Blocks: 4, g1Data: 40, g2Blocks: 5, g2Data: 41, alignment: [6, 26, 46, 66] },
  { version: 15, dataCodewords: 415, eccPerBlock: 24, g1Blocks: 5, g1Data: 41, g2Blocks: 5, g2Data: 42, alignment: [6, 26, 48, 70] }
];

const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
(() => {
  let x = 1;
  for (let i = 0; i < 255; i += 1) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i += 1) {
    GF_EXP[i] = GF_EXP[i - 255]!;
  }
})();

function gfMul(a: number, b: number): number {
  if (a === 0 || b === 0) return 0;
  return GF_EXP[GF_LOG[a]! + GF_LOG[b]!]!;
}

function rsGenerator(degree: number): Uint8Array {
  let poly = new Uint8Array([1]);
  for (let i = 0; i < degree; i += 1) {
    const next = new Uint8Array(poly.length + 1);
    const factor = GF_EXP[i]!;
    for (let j = 0; j < poly.length; j += 1) {
      next[j]! ^= poly[j]!;
      next[j + 1]! ^= gfMul(poly[j]!, factor);
    }
    poly = next;
  }
  return poly;
}

function rsRemainder(data: Uint8Array, eccLen: number): Uint8Array {
  const gen = rsGenerator(eccLen);
  const work = new Uint8Array(data.length + eccLen);
  work.set(data, 0);
  for (let i = 0; i < data.length; i += 1) {
    const factor = work[i]!;
    if (factor === 0) continue;
    for (let j = 0; j < gen.length; j += 1) {
      work[i + j]! ^= gfMul(gen[j]!, factor);
    }
  }
  return work.slice(data.length);
}

function bchRemainder(value: number, poly: number, polyBits: number): number {
  let shifted = value;
  const topBit = 1 << (polyBits - 1);
  for (let bit = 31; bit >= polyBits - 1; bit -= 1) {
    if ((shifted >>> bit) & 1) {
      shifted ^= poly << (bit - (polyBits - 1));
    }
  }
  return shifted & (topBit - 1);
}

function formatBits(mask: number): number {
  // ECC Level M = 0b00
  const data = mask & 0x7;
  const raw = (data << 10) | bchRemainder(data << 10, 0x537, 11);
  return raw ^ 0x5412;
}

function versionBits(version: number): number {
  return (version << 12) | bchRemainder(version << 12, 0x1f25, 13);
}

function selectVersion(byteLength: number): VersionSpec {
  for (const spec of VERSIONS) {
    const headerBits = 4 + (spec.version <= 9 ? 8 : 16);
    if (headerBits + byteLength * 8 <= spec.dataCodewords * 8) {
      return spec;
    }
  }
  throw new RangeError('QR content exceeds supported byte capacity');
}

function encodeData(bytes: Uint8Array, spec: VersionSpec): Uint8Array {
  const bitBuffer: number[] = [];
  const pushBits = (val: number, len: number) => {
    for (let i = len - 1; i >= 0; i -= 1) {
      bitBuffer.push((val >>> i) & 1);
    }
  };
  pushBits(0b0100, 4); // Byte mode
  pushBits(bytes.length, spec.version <= 9 ? 8 : 16);
  for (const b of bytes) pushBits(b, 8);
  const maxBits = spec.dataCodewords * 8;
  pushBits(0, Math.min(4, maxBits - bitBuffer.length));
  while (bitBuffer.length % 8 !== 0) bitBuffer.push(0);
  const codewords = new Uint8Array(spec.dataCodewords);
  const count = bitBuffer.length / 8;
  for (let i = 0; i < count; i += 1) {
    let byte = 0;
    for (let b = 0; b < 8; b += 1) byte = (byte << 1) | bitBuffer[i * 8 + b]!;
    codewords[i] = byte;
  }
  for (let i = count, pad = 0; i < spec.dataCodewords; i += 1, pad += 1) {
    codewords[i] = pad % 2 === 0 ? 0xec : 0x11;
  }

  const dataBlocks: Uint8Array[] = [];
  const eccBlocks: Uint8Array[] = [];
  let cursor = 0;
  for (let b = 0; b < spec.g1Blocks; b += 1) {
    const slice = codewords.slice(cursor, cursor + spec.g1Data);
    dataBlocks.push(slice);
    eccBlocks.push(rsRemainder(slice, spec.eccPerBlock));
    cursor += spec.g1Data;
  }
  for (let b = 0; b < spec.g2Blocks; b += 1) {
    const slice = codewords.slice(cursor, cursor + spec.g2Data);
    dataBlocks.push(slice);
    eccBlocks.push(rsRemainder(slice, spec.eccPerBlock));
    cursor += spec.g2Data;
  }

  const totalBlocks = dataBlocks.length;
  const maxDataLen = Math.max(spec.g1Data, spec.g2Data);
  const interleaved: number[] = [];
  for (let i = 0; i < maxDataLen; i += 1) {
    for (let b = 0; b < totalBlocks; b += 1) {
      if (i < dataBlocks[b]!.length) interleaved.push(dataBlocks[b]![i]!);
    }
  }
  for (let i = 0; i < spec.eccPerBlock; i += 1) {
    for (let b = 0; b < totalBlocks; b += 1) {
      interleaved.push(eccBlocks[b]![i]!);
    }
  }
  return new Uint8Array(interleaved);
}

function buildMatrix(spec: VersionSpec, codewords: Uint8Array): boolean[][] {
  const size = spec.version * 4 + 17;
  const dark: boolean[][] = Array.from({ length: size }, () => Array<boolean>(size).fill(false));
  const reserved: boolean[][] = Array.from({ length: size }, () => Array<boolean>(size).fill(false));

  const setFunction = (r: number, c: number, isDark: boolean) => {
    if (r >= 0 && r < size && c >= 0 && c < size) {
      dark[r]![c] = isDark;
      reserved[r]![c] = true;
    }
  };

  const drawFinder = (top: number, left: number) => {
    for (let dy = -1; dy <= 7; dy += 1) {
      for (let dx = -1; dx <= 7; dx += 1) {
        const dist = Math.max(Math.abs(dy - 3), Math.abs(dx - 3));
        const inFinder = dy >= 0 && dy <= 6 && dx >= 0 && dx <= 6;
        const on = inFinder && (dist === 3 || dist <= 1);
        setFunction(top + dy, left + dx, on);
      }
    }
  };

  drawFinder(0, 0);
  drawFinder(0, size - 7);
  drawFinder(size - 7, 0);

  for (let i = 8; i < size - 8; i += 1) {
    setFunction(6, i, i % 2 === 0);
    setFunction(i, 6, i % 2 === 0);
  }
  setFunction(size - 8, 8, true);

  for (const rCenter of spec.alignment) {
    for (const cCenter of spec.alignment) {
      if (reserved[rCenter]![cCenter]) continue;
      for (let dy = -2; dy <= 2; dy += 1) {
        for (let dx = -2; dx <= 2; dx += 1) {
          const dist = Math.max(Math.abs(dy), Math.abs(dx));
          setFunction(rCenter + dy, cCenter + dx, dist === 2 || dist === 0);
        }
      }
    }
  }

  for (let i = 0; i < 9; i += 1) {
    if (i !== 6) {
      setFunction(8, i, false);
      setFunction(i, 8, false);
    }
    if (i < 8) {
      setFunction(8, size - 1 - i, false);
      setFunction(size - 1 - i, 8, false);
    }
  }

  if (spec.version >= 7) {
    const bits = versionBits(spec.version);
    for (let i = 0; i < 18; i += 1) {
      const bit = ((bits >>> i) & 1) === 1;
      const a = Math.floor(i / 3);
      const b = i % 3 + size - 11;
      setFunction(a, b, bit);
      setFunction(b, a, bit);
    }
  }

  // Place codewords in zig-zag order.
  let bitIdx = 0;
  const totalBits = codewords.length * 8;
  let upward = true;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let step = 0; step < size; step += 1) {
      const row = upward ? size - 1 - step : step;
      for (let colOffset = 0; colOffset < 2; colOffset += 1) {
        const col = right - colOffset;
        if (!reserved[row]![col]) {
          const isBit = bitIdx < totalBits
            ? ((codewords[bitIdx >>> 3]! >>> (7 - (bitIdx & 7))) & 1) === 1
            : false;
          dark[row]![col] = isBit;
          bitIdx += 1;
        }
      }
    }
    upward = !upward;
  }

  // Evaluate all 8 masks and apply the lowest penalty mask.
  let bestMask = 0;
  let bestPenalty = Number.POSITIVE_INFINITY;
  let bestGrid = dark;
  for (let mask = 0; mask < 8; mask += 1) {
    const candidate = applyMaskAndFormat(dark, reserved, size, mask);
    const penalty = penaltyScore(candidate, size);
    if (penalty < bestPenalty) {
      bestPenalty = penalty;
      bestMask = mask;
      bestGrid = candidate;
    }
  }
  void bestMask;
  return bestGrid;
}

function maskBit(mask: number, r: number, c: number): boolean {
  switch (mask) {
    case 0: return (r + c) % 2 === 0;
    case 1: return r % 2 === 0;
    case 2: return c % 3 === 0;
    case 3: return (r + c) % 3 === 0;
    case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
    case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
    case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
    case 7: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    default: return false;
  }
}

function applyMaskAndFormat(base: boolean[][], reserved: boolean[][], size: number, mask: number): boolean[][] {
  const grid = base.map((row, r) => row.map((cell, c) => reserved[r]![c] ? cell : (cell !== maskBit(mask, r, c))));
  const fmt = formatBits(mask);
  for (let i = 0; i < 15; i += 1) {
    const bit = ((fmt >>> i) & 1) === 1;
    if (i < 6) grid[i]![8] = bit;
    else if (i < 8) grid[i + 1]![8] = bit;
    else grid[size - 15 + i]![8] = bit;

    if (i < 8) grid[8]![size - 1 - i] = bit;
    else if (i < 9) grid[8]![15 - i] = bit;
    else grid[8]![14 - i] = bit;
  }
  grid[size - 8]![8] = true;
  return grid;
}

function penaltyScore(grid: boolean[][], size: number): number {
  let score = 0;
  // Rule 1 & Rule 3
  for (let r = 0; r < size; r += 1) {
    let rowRun = 1;
    let colRun = 1;
    for (let i = 1; i < size; i += 1) {
      if (grid[r]![i] === grid[r]![i - 1]) {
        rowRun += 1;
        if (rowRun === 5) score += 3;
        else if (rowRun > 5) score += 1;
      } else {
        rowRun = 1;
      }
      if (grid[i]![r] === grid[i - 1]![r]) {
        colRun += 1;
        if (colRun === 5) score += 3;
        else if (colRun > 5) score += 1;
      } else {
        colRun = 1;
      }
    }
    for (let i = 0; i <= size - 11; i += 1) {
      if (matchesFinderLike(grid[r]!, i)) score += 40;
      if (matchesFinderLikeCol(grid, r, i)) score += 40;
    }
  }
  // Rule 2: 2x2 blocks
  let darkCount = 0;
  for (let r = 0; r < size; r += 1) {
    for (let c = 0; c < size; c += 1) {
      const val = grid[r]![c]!;
      if (val) darkCount += 1;
      if (r + 1 < size && c + 1 < size && val === grid[r]![c + 1] && val === grid[r + 1]![c] && val === grid[r + 1]![c + 1]) {
        score += 3;
      }
    }
  }
  // Rule 4: dark ratio
  const percent = (darkCount * 100) / (size * size);
  const prev5 = Math.floor(Math.abs(percent - 50) / 5);
  score += prev5 * 10;
  return score;
}

function matchesFinderLike(row: boolean[], start: number): boolean {
  const a = [true, false, true, true, true, false, true, false, false, false, false];
  const b = [false, false, false, false, true, false, true, true, true, false, true];
  let matchA = true;
  let matchB = true;
  for (let i = 0; i < 11; i += 1) {
    const v = row[start + i]!;
    if (v !== a[i]) matchA = false;
    if (v !== b[i]) matchB = false;
  }
  return matchA || matchB;
}

function matchesFinderLikeCol(grid: boolean[][], col: number, start: number): boolean {
  const a = [true, false, true, true, true, false, true, false, false, false, false];
  const b = [false, false, false, false, true, false, true, true, true, false, true];
  let matchA = true;
  let matchB = true;
  for (let i = 0; i < 11; i += 1) {
    const v = grid[start + i]![col]!;
    if (v !== a[i]) matchA = false;
    if (v !== b[i]) matchB = false;
  }
  return matchA || matchB;
}

export function encodeQrMatrix(text: string): { size: number; modules: boolean[][] } {
  const bytes = new TextEncoder().encode(text);
  const spec = selectVersion(bytes.length);
  const codewords = encodeData(bytes, spec);
  const modules = buildMatrix(spec, codewords);
  return { size: modules.length, modules };
}

export function renderQrSvg(
  text: string,
  options: { sizePx?: number; quietZone?: number } = {}
): string {
  const quietZone = options.quietZone ?? 4;
  const sizePx = options.sizePx ?? 240;
  const { size, modules } = encodeQrMatrix(text);
  const total = size + quietZone * 2;
  const paths: string[] = [];
  for (let r = 0; r < size; r += 1) {
    for (let c = 0; c < size; c += 1) {
      if (modules[r]![c]) {
        paths.push(`M${c + quietZone},${r + quietZone}h1v1h-1z`);
      }
    }
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${total} ${total}" width="${sizePx}" height="${sizePx}" shape-rendering="crispEdges"><rect width="${total}" height="${total}" fill="#ffffff"/><path d="${paths.join('')}" fill="#0f172a"/></svg>`;
}

export function renderQrDataUrl(
  text: string,
  options: { sizePx?: number; quietZone?: number } = {}
): string {
  return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(renderQrSvg(text, options))}`;
}
