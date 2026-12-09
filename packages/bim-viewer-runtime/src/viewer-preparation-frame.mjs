/** Hold the previous real frame only while an authoritative target is prepared.
 * This is never used to simulate motion: the target geometry supplies animation.
 */
export function createViewerPreparationFrame({ canvas, container, render,
  createCanvas = () => canvas.ownerDocument.createElement('canvas'), maxPixels = 8_000_000 }) {
  let image = null, disposed = false;
  const clear = () => {
    if (!image) return;
    image.remove(); image.width = 1; image.height = 1; image = null;
  };
  return {
    capture() {
      clear();
      if (disposed || !canvas.width || !canvas.height) return false;
      render();
      const scale = Math.min(1, Math.sqrt(maxPixels / (canvas.width * canvas.height)));
      const next = createCanvas();
      next.width = Math.max(1, Math.floor(canvas.width * scale));
      next.height = Math.max(1, Math.floor(canvas.height * scale));
      next.setAttribute('aria-hidden', 'true');
      next.className = 'viewer-preparation-frame';
      next.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;pointer-events:none;z-index:2';
      try {
        const context = next.getContext('2d');
        if (!context) return false;
        context.drawImage(canvas, 0, 0, next.width, next.height);
      } catch { next.width = 1; next.height = 1; return false; }
      image = next; container.append(next); return true;
    },
    clear,
    dispose() { disposed = true; clear(); },
  };
}
