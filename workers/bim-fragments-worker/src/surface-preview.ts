import { deflateSync } from "node:zlib";

import {
  SingleThreadedFragmentsModel,
  type MeshData,
} from "@thatopen/fragments";

export interface SurfacePreviewOptions {
  width: number;
  height: number;
}

export interface SurfacePreviewResult {
  png: Uint8Array;
  width: number;
  height: number;
  /**
   * Compatibility name for GPU-style triangle primitives that were
   * successfully read, world-transformed, and submitted to the preview
   * pipeline. This includes world-space-degenerate and camera edge-on
   * primitives. PNG decoding and visiblePixelCount independently prove visible surface pixels.
   */
  renderedTriangleCount: number;
  visiblePixelCount: number;
}

type Vec3 = [number, number, number];
type Vec2Depth = [number, number, number];

const MAX_PREVIEW_PIXELS = 1_500_000;

function dot(left: Vec3, right: Vec3): number {
  return left[0] * right[0] + left[1] * right[1] + left[2] * right[2];
}

function cross(left: Vec3, right: Vec3): Vec3 {
  return [
    left[1] * right[2] - left[2] * right[1],
    left[2] * right[0] - left[0] * right[2],
    left[0] * right[1] - left[1] * right[0],
  ];
}

function subtract(left: Vec3, right: Vec3): Vec3 {
  return [
    left[0] - right[0],
    left[1] - right[1],
    left[2] - right[2],
  ];
}

function normalize(value: Vec3): Vec3 {
  const length = Math.hypot(value[0], value[1], value[2]);
  if (length === 0) return [0, 0, 0];
  return [value[0] / length, value[1] / length, value[2] / length];
}

function transformPosition(
  mesh: MeshData,
  vertexIndex: number,
): Vec3 {
  const positions = mesh.positions;
  if (!positions) throw new Error("Fragments mesh is missing positions");
  const offset = vertexIndex * 3;
  const x = positions[offset];
  const y = positions[offset + 1];
  const z = positions[offset + 2];
  if (x === undefined || y === undefined || z === undefined) {
    throw new Error("Fragments mesh contains an invalid vertex index");
  }
  const matrix = mesh.transform.elements;
  return [
    matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12],
    matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13],
    matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14],
  ];
}

function meshVertexIndices(mesh: MeshData): Iterable<number> {
  if (mesh.indices) return mesh.indices;
  if (!mesh.positions) return [];
  return Array.from(
    { length: Math.floor(mesh.positions.length / 3) },
    (_, index) => index,
  );
}

function edge(
  startX: number,
  startY: number,
  endX: number,
  endY: number,
  pointX: number,
  pointY: number,
): number {
  return (pointX - startX) * (endY - startY)
    - (pointY - startY) * (endX - startX);
}

function writeUint32(buffer: Uint8Array, offset: number, value: number): void {
  new DataView(buffer.buffer, buffer.byteOffset, buffer.byteLength)
    .setUint32(offset, value, false);
}

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let index = 0; index < 256; index += 1) {
    let value = index;
    for (let bit = 0; bit < 8; bit += 1) {
      value = (value & 1) !== 0
        ? 0xedb88320 ^ (value >>> 1)
        : value >>> 1;
    }
    table[index] = value >>> 0;
  }
  return table;
})();

function crc32(bytes: Uint8Array): number {
  let value = 0xffffffff;
  for (const byte of bytes) {
    const tableValue = CRC_TABLE[(value ^ byte) & 0xff];
    if (tableValue === undefined) throw new Error("CRC table is incomplete");
    value = tableValue ^ (value >>> 8);
  }
  return (value ^ 0xffffffff) >>> 0;
}

function pngChunk(type: string, data: Uint8Array): Uint8Array {
  const typeBytes = new TextEncoder().encode(type);
  const chunk = new Uint8Array(12 + data.byteLength);
  writeUint32(chunk, 0, data.byteLength);
  chunk.set(typeBytes, 4);
  chunk.set(data, 8);
  writeUint32(
    chunk,
    8 + data.byteLength,
    crc32(chunk.subarray(4, 8 + data.byteLength)),
  );
  return chunk;
}

function encodePng(
  width: number,
  height: number,
  rgba: Uint8Array,
): Uint8Array {
  const header = new Uint8Array(13);
  writeUint32(header, 0, width);
  writeUint32(header, 4, height);
  header.set([8, 6, 0, 0, 0], 8);

  const scanlines = new Uint8Array(height * (width * 4 + 1));
  for (let row = 0; row < height; row += 1) {
    const rowOffset = row * (width * 4 + 1);
    scanlines[rowOffset] = 0;
    scanlines.set(
      rgba.subarray(row * width * 4, (row + 1) * width * 4),
      rowOffset + 1,
    );
  }
  const compressed = deflateSync(scanlines, { level: 9 });
  const signature = Uint8Array.from([137, 80, 78, 71, 13, 10, 26, 10]);
  const chunks = [
    signature,
    pngChunk("IHDR", header),
    pngChunk("IDAT", compressed),
    pngChunk("IEND", new Uint8Array()),
  ];
  const result = new Uint8Array(
    chunks.reduce((size, chunk) => size + chunk.byteLength, 0),
  );
  let offset = 0;
  for (const chunk of chunks) {
    result.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return result;
}

export function renderFragmentsSurfacePreview(
  modelId: string,
  fragments: Uint8Array,
  options: SurfacePreviewOptions,
): SurfacePreviewResult {
  const { width, height } = options;
  if (
    !Number.isInteger(width)
    || !Number.isInteger(height)
    || width <= 0
    || height <= 0
    || width * height > MAX_PREVIEW_PIXELS
  ) {
    throw new Error("preview dimensions exceed the candidate pixel budget");
  }

  const model = new SingleThreadedFragmentsModel(modelId, fragments);
  try {
    const localIds = model.getItemsIdsWithGeometry();
    const geometry = model.getItemsGeometry(localIds);
    const meshes = geometry.flat();
    if (meshes.length === 0) {
      throw new Error("Fragments model contains no preview geometry");
    }

    const viewDirection = normalize([1.2, -1.5, 1]);
    const right = normalize([-viewDirection[1], viewDirection[0], 0]);
    const up = normalize(cross(viewDirection, right));
    let minX = Number.POSITIVE_INFINITY;
    let minY = Number.POSITIVE_INFINITY;
    let maxX = Number.NEGATIVE_INFINITY;
    let maxY = Number.NEGATIVE_INFINITY;
    for (const mesh of meshes) {
      for (const index of meshVertexIndices(mesh)) {
        const position = transformPosition(mesh, index);
        const x = dot(position, right);
        const y = dot(position, up);
        minX = Math.min(minX, x);
        minY = Math.min(minY, y);
        maxX = Math.max(maxX, x);
        maxY = Math.max(maxY, y);
      }
    }
    const spanX = maxX - minX;
    const spanY = maxY - minY;
    if (
      !Number.isFinite(spanX)
      || !Number.isFinite(spanY)
      || spanX <= 0
      || spanY <= 0
    ) {
      throw new Error("Fragments preview projection is degenerate");
    }
    const scale = Math.min(width * 0.84 / spanX, height * 0.84 / spanY);
    const centerX = (minX + maxX) / 2;
    const centerY = (minY + maxY) / 2;
    const project = (position: Vec3): Vec2Depth => [
      width / 2 + (dot(position, right) - centerX) * scale,
      height / 2 - (dot(position, up) - centerY) * scale,
      dot(position, viewDirection),
    ];

    const rgba = new Uint8Array(width * height * 4);
    for (let row = 0; row < height; row += 1) {
      const blend = row / Math.max(1, height - 1);
      const red = Math.round(244 - blend * 18);
      const green = Math.round(248 - blend * 18);
      const blue = Math.round(252 - blend * 14);
      for (let column = 0; column < width; column += 1) {
        const pixel = (row * width + column) * 4;
        rgba[pixel] = red;
        rgba[pixel + 1] = green;
        rgba[pixel + 2] = blue;
        rgba[pixel + 3] = 255;
      }
    }
    const depthBuffer = new Float64Array(width * height);
    depthBuffer.fill(Number.NEGATIVE_INFINITY);
    const lightDirection = normalize([0.4, -0.5, 0.75]);
    let renderedTriangleCount = 0;
    let visiblePixelCount = 0;

    for (const mesh of meshes) {
      const indices = [...meshVertexIndices(mesh)];
      for (let offset = 0; offset + 2 < indices.length; offset += 3) {
        const index0 = indices[offset];
        const index1 = indices[offset + 1];
        const index2 = indices[offset + 2];
        if (
          index0 === undefined
          || index1 === undefined
          || index2 === undefined
        ) continue;
        const world0 = transformPosition(mesh, index0);
        const world1 = transformPosition(mesh, index1);
        const world2 = transformPosition(mesh, index2);
        // GPU-style submission boundary: this complete primitive was read and
        // world-transformed. Projection, rasterization, and pixel visibility
        // are independent evidence and must not change this compatibility count.
        renderedTriangleCount += 1;
        const point0 = project(world0);
        const point1 = project(world1);
        const point2 = project(world2);
        const area = edge(
          point0[0],
          point0[1],
          point1[0],
          point1[1],
          point2[0],
          point2[1],
        );
        if (Math.abs(area) < 1e-8) continue;
        const normal = normalize(
          cross(subtract(world1, world0), subtract(world2, world0)),
        );
        const brightness = 0.4 + Math.abs(dot(normal, lightDirection)) * 0.6;
        const color = [
          Math.round((48 + ((mesh.localId ?? 0) * 17) % 28) * brightness),
          Math.round((132 + ((mesh.localId ?? 0) * 11) % 32) * brightness),
          Math.round((197 + ((mesh.localId ?? 0) * 7) % 24) * brightness),
        ];
        const startX = Math.max(
          0,
          Math.floor(Math.min(point0[0], point1[0], point2[0])),
        );
        const endX = Math.min(
          width - 1,
          Math.ceil(Math.max(point0[0], point1[0], point2[0])),
        );
        const startY = Math.max(
          0,
          Math.floor(Math.min(point0[1], point1[1], point2[1])),
        );
        const endY = Math.min(
          height - 1,
          Math.ceil(Math.max(point0[1], point1[1], point2[1])),
        );
        for (let y = startY; y <= endY; y += 1) {
          for (let x = startX; x <= endX; x += 1) {
            const sampleX = x + 0.5;
            const sampleY = y + 0.5;
            const weight0 = edge(
              point1[0],
              point1[1],
              point2[0],
              point2[1],
              sampleX,
              sampleY,
            ) / area;
            const weight1 = edge(
              point2[0],
              point2[1],
              point0[0],
              point0[1],
              sampleX,
              sampleY,
            ) / area;
            const weight2 = 1 - weight0 - weight1;
            if (weight0 < 0 || weight1 < 0 || weight2 < 0) continue;
            const depth =
              point0[2] * weight0
              + point1[2] * weight1
              + point2[2] * weight2;
            const depthIndex = y * width + x;
            if (depth <= (depthBuffer[depthIndex] ?? Number.NEGATIVE_INFINITY)) {
              continue;
            }
            if (depthBuffer[depthIndex] === Number.NEGATIVE_INFINITY) {
              visiblePixelCount += 1;
            }
            depthBuffer[depthIndex] = depth;
            const pixel = depthIndex * 4;
            rgba[pixel] = color[0] ?? 0;
            rgba[pixel + 1] = color[1] ?? 0;
            rgba[pixel + 2] = color[2] ?? 0;
            rgba[pixel + 3] = 255;
          }
        }
      }
    }
    if (renderedTriangleCount === 0 || visiblePixelCount === 0) {
      throw new Error("Fragments preview did not render any visible surfaces");
    }

    return {
      png: encodePng(width, height, rgba),
      width,
      height,
      renderedTriangleCount,
      visiblePixelCount,
    };
  } finally {
    model.dispose();
  }
}
