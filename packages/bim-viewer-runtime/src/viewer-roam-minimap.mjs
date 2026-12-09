import { Vector3 } from 'three';

const DRAW_INTERVAL_MS = 100;
const DRAW_PADDING = 12;

function footprint(box) {
  const minX = box?.min?.x;
  const maxX = box?.max?.x;
  const minZ = box?.min?.z;
  const maxZ = box?.max?.z;
  const width = maxX - minX;
  const height = maxZ - minZ;
  if (!Number.isFinite(width) || !Number.isFinite(height) || width < 0 || height < 0) return null;
  return {minX, maxX, minZ, maxZ};
}

function paint(ctx, width, height, bounds, footprints, position, direction) {
  // A roaming camera can stand outside the building. Fit it together with
  // the outline so the marker continues to describe its real position.
  const left = Math.min(bounds.minX, position.x);
  const right = Math.max(bounds.maxX, position.x);
  const top = Math.min(bounds.minZ, position.z);
  const bottom = Math.max(bounds.maxZ, position.z);
  const spanX = right - left;
  const spanZ = bottom - top;
  if (!Number.isFinite(spanX) || !Number.isFinite(spanZ)) return;
  const scale = Math.min((width - 2 * DRAW_PADDING) / Math.max(spanX, 1e-6),
    (height - 2 * DRAW_PADDING) / Math.max(spanZ, 1e-6));
  const offsetX = (width - spanX * scale) / 2;
  const offsetZ = (height - spanZ * scale) / 2;
  const mapX = x => offsetX + (x - left) * scale;
  const mapY = z => offsetZ + (z - top) * scale;

  ctx.clearRect(0, 0, width, height);
  ctx.fillStyle = '#dbe8f4';
  ctx.strokeStyle = '#6685a5';
  ctx.lineWidth = 1;
  const drawFootprint = outline => {
    const x = mapX(outline.minX);
    const y = mapY(outline.minZ);
    const w = Math.max(1, (outline.maxX - outline.minX) * scale);
    const h = Math.max(1, (outline.maxZ - outline.minZ) * scale);
    ctx.fillRect(x, y, w, h);
    ctx.strokeRect(x, y, w, h);
  };
  drawFootprint(bounds);
  ctx.fillStyle = 'rgba(86,129,171,.12)';
  ctx.strokeStyle = 'rgba(48,99,147,.50)';
  footprints.forEach(drawFootprint);

  const x = mapX(position.x);
  const y = mapY(position.z);
  const length = Math.hypot(direction.x, direction.z);
  ctx.fillStyle = '#1760a5';
  ctx.strokeStyle = '#ffffff';
  ctx.lineWidth = 1.4;
  ctx.lineJoin = 'round';
  ctx.beginPath();
  if (length > 1e-6) {
    const dx = direction.x / length;
    const dy = direction.z / length;
    ctx.moveTo(x + dx * 9, y + dy * 9);
    ctx.lineTo(x - dx * 5 - dy * 5, y - dy * 5 + dx * 5);
    ctx.lineTo(x - dx * 5 + dy * 5, y - dy * 5 - dx * 5);
    ctx.closePath();
  } else {
    ctx.arc(x, y, 4, 0, Math.PI * 2);
  }
  ctx.fill();
  ctx.stroke();
}

export function createViewerRoamMinimap({container, document = container.ownerDocument, camera,
  getBounds, getMemberBounds = () => [], now = () => performance.now()}) {
  const panel = document.createElement('div');
  panel.className = 'viewer-roam-minimap';
  panel.hidden = true;
  const label = document.createElement('span');
  label.className = 'viewer-roam-minimap__label';
  label.textContent = '漫游小地图';
  const canvas = document.createElement('canvas');
  canvas.className = 'viewer-roam-minimap__canvas';
  canvas.setAttribute('role', 'img');
  canvas.setAttribute('aria-label', '模型投影范围、相机位置和朝向');
  panel.append(label, canvas);
  container.append(panel);

  const view = document.defaultView;
  const position = new Vector3();
  const direction = new Vector3();
  let ctx = null;
  let observer = null;
  let active = false;
  let disposed = false;
  let bounds = null;
  let footprints = [];
  let width = 0;
  let height = 0;
  let lastDraw = -Infinity;
  let timer = null;

  function clearDraw() {
    if (timer === null) return;
    (view ?? globalThis).clearTimeout(timer);
    timer = null;
  }

  function draw() {
    timer = null;
    if (!active || panel.hidden || document.hidden || width <= 2 * DRAW_PADDING || height <= 2 * DRAW_PADDING) return;
    camera.getWorldPosition(position);
    camera.getWorldDirection(direction);
    if (!Number.isFinite(position.x) || !Number.isFinite(position.z)) return;
    lastDraw = now();
    paint(ctx, width, height, bounds, footprints, position, direction);
  }

  function update() {
    if (!active || panel.hidden || document.hidden || timer !== null) return;
    const delay = DRAW_INTERVAL_MS - (now() - lastDraw);
    if (delay <= 0) draw();
    else timer = (view ?? globalThis).setTimeout(draw, Math.ceil(delay));
  }

  function resize() {
    if (!active || panel.hidden) return;
    const nextWidth = canvas.clientWidth;
    const nextHeight = canvas.clientHeight;
    const dpr = Math.min(1.5, Math.max(1, view?.devicePixelRatio || 1));
    const pixelWidth = Math.max(1, Math.round(nextWidth * dpr));
    const pixelHeight = Math.max(1, Math.round(nextHeight * dpr));
    if (width === nextWidth && height === nextHeight && canvas.width === pixelWidth && canvas.height === pixelHeight) return;
    width = nextWidth;
    height = nextHeight;
    canvas.width = pixelWidth;
    canvas.height = pixelHeight;
    if (!width || !height) return;
    ctx.setTransform(pixelWidth / width, 0, 0, pixelHeight / height, 0, 0);
    clearDraw();
    draw();
  }

  function invalidateGeometry() {
    if (!active) return;
    try {
      bounds = footprint(getBounds());
      footprints = bounds ? getMemberBounds().map(footprint).filter(Boolean) : [];
    } catch {
      // Outline data is optional. A retired model can disappear during exit.
      bounds = null;
      footprints = [];
    }
    panel.hidden = !bounds || !ctx;
    if (panel.hidden) return;
    clearDraw();
    lastDraw = -Infinity;
    resize();
    if (lastDraw === -Infinity) update();
  }

  function setActive(value) {
    const next = Boolean(value) && !disposed;
    if (active === next) return;
    active = next;
    if (!active) {
      clearDraw();
      observer?.disconnect();
      panel.hidden = true;
      bounds = null;
      footprints = [];
      return;
    }
    try {
      ctx ??= canvas.getContext('2d');
    } catch {
      return;
    }
    if (!ctx) return;
    invalidateGeometry();
    if (view?.ResizeObserver) {
      observer ??= new view.ResizeObserver(resize);
      observer.observe(canvas);
    }
  }

  function visibilityChanged() {
    if (document.hidden) clearDraw();
    else update();
  }

  document.addEventListener('visibilitychange', visibilityChanged);
  view?.addEventListener?.('resize', resize);
  return {
    setActive,
    update,
    invalidateGeometry,
    dispose() {
      if (disposed) return;
      setActive(false);
      disposed = true;
      document.removeEventListener('visibilitychange', visibilityChanged);
      view?.removeEventListener?.('resize', resize);
      panel.remove();
      canvas.width = canvas.height = 0;
      ctx = null;
      observer = null;
    },
  };
}
