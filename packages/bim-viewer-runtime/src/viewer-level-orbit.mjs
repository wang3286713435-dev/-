import {Vector3} from 'three';

const worldUp = new Vector3(0, 1, 0);
const minSpan = 24;
const minTwist = 3 * Math.PI / 180;
const minPinchGrowth = 2;

function angleDelta(from, to) {
  const delta = to - from;
  return Math.atan2(Math.sin(delta), Math.cos(delta));
}

/** Observe touch positions alongside OrbitControls' native dolly and pan. */
export function createViewerLevelOrbit({canvas, document=canvas.ownerDocument, camera, controls,
  canRotate=()=>true, onBegin=()=>{}, onMultiTouchEnd=()=>{},
  enableYaw=true, getNearPinchDistance=()=>0,
  requestFrame=callback=>requestAnimationFrame(callback), cancelFrame=id=>cancelAnimationFrame(id)}) {
  const contacts = new Map();
  const listeners = new AbortController();
  const offset = new Vector3();
  let priorAngle = null;
  let pending = 0;
  let frame = null;
  let blocked = false;
  let hadMultiple = false;
  let rotating = false;
  let pair = null;
  let pinchReference = null;
  let previousPinchFrame = null;
  let spreading = false;

  const canYaw = () => enableYaw && controls.enableRotate;
  const enabled = () => !listeners.signal.aborted && controls.enabled
    && (canYaw() || controls.enableZoom) && canRotate();

  function clearPair() {
    if (frame !== null) cancelFrame(frame);
    frame = null;
    priorAngle = null;
    pending = 0;
    rotating = false;
    pair = null;
    pinchReference = null;
    previousPinchFrame = null;
    spreading = false;
  }

  function cancel() {
    clearPair();
    contacts.clear();
    blocked = false;
    hadMultiple = false;
  }

  function applyYaw() {
    const angle = pending;
    if (!canYaw() || Math.abs(angle) < (rotating ? 1e-8 : minTwist)) return false;
    pending = 0;
    // Native pinch/pan has already set the screen-center target. Rotating the
    // offset around world Y preserves the offset's height and length.
    offset.subVectors(camera.position, controls.target);
    if (Math.hypot(offset.x, offset.z) <= offset.length() * 1e-7) return false;
    camera.position.copy(offset.applyAxisAngle(worldUp, angle).add(controls.target));
    camera.lookAt(controls.target);
    camera.updateMatrixWorld(true);
    rotating = true;
    return true;
  }

  function nearPinchDistance() {
    if (!controls.enableZoom) return 0;
    const workingDistance = getNearPinchDistance();
    if (!(Number.isFinite(workingDistance) && workingDistance > 0)) return 0;
    const distanceSquared = camera.position.distanceToSquared(controls.target);
    return distanceSquared > 0 && distanceSquared < workingDistance * workingDistance ? workingDistance : 0;
  }

  function reanchorNearPinch() {
    const workingDistance = nearPinchDistance();
    if (!workingDistance || !pair || !previousPinchFrame) return false;
    // Compare complete animation-frame samples. Parallel finger moves can
    // appear to spread while the browser is still reporting the two contacts.
    const growth = pair.span - pinchReference.span;
    const tangentialTravel = Math.abs(angleDelta(pinchReference.angle, pair.angle))
      * Math.min(pair.span, pinchReference.span);
    const bothMoved = (pair.firstX !== previousPinchFrame.firstX || pair.firstY !== previousPinchFrame.firstY)
      && (pair.secondX !== previousPinchFrame.secondX || pair.secondY !== previousPinchFrame.secondY);
    const grewThisFrame = pair.span > previousPinchFrame.span && tangentialTravel < growth;
    // A lone move can be the first event of a pan arriving across frames.
    // Let a sustained spread with one stationary finger confirm on its own.
    const confirmed = grewThisFrame && (bothMoved || spreading);
    previousPinchFrame = pair;
    spreading = grewThisFrame;
    if (growth <= -minPinchGrowth || (tangentialTravel >= minPinchGrowth && tangentialTravel >= growth)) {
      pinchReference = pair;
    }
    if (growth < minPinchGrowth || !confirmed) return false;
    pinchReference = pair;
    spreading = false;
    // Move only the orbit center along the existing sight ray, so the view
    // stays still and the next native pinch step can advance the camera.
    offset.subVectors(controls.target, camera.position).setLength(workingDistance);
    controls.target.copy(camera.position).add(offset);
    return true;
  }

  function applyGestureFrame(extendPinch) {
    if (frame !== null) cancelFrame(frame);
    frame = null;
    if (blocked || contacts.size !== 2 || !enabled()) return;
    const turned = applyYaw();
    const reanchored = extendPinch && reanchorNearPinch();
    if (turned || reanchored) controls.dispatchEvent({type:'change'});
  }

  function sample() {
    if (blocked || contacts.size !== 2) return;
    const [first, second] = contacts.values();
    const dx = second.x - first.x;
    const dy = second.y - first.y;
    const span = Math.hypot(dx, dy);
    if (span < minSpan) { clearPair(); return; }
    const angle = Math.atan2(dy, dx);
    if (canYaw() && priorAngle !== null) pending += angleDelta(priorAngle, angle);
    priorAngle = canYaw() ? angle : null;
    pair = {span, angle, firstX:first.x, firstY:first.y, secondX:second.x, secondY:second.y};
    const close = !!nearPinchDistance();
    if (!pinchReference || !close) {
      pinchReference = pair;
      previousPinchFrame = pair;
      spreading = false;
    }
    const shouldTurn = canYaw() && Math.abs(pending) >= (rotating ? 1e-8 : minTwist);
    if (frame === null && (shouldTurn || (close && pair !== pinchReference))) {
      frame = requestFrame(() => applyGestureFrame(true));
    }
  }

  function down(event) {
    if (event.pointerType !== 'touch' || !enabled() || contacts.has(event.pointerId)) return;
    if (!contacts.size && event.isPrimary === false) {
      blocked = true;
      hadMultiple = true;
    }
    contacts.set(event.pointerId, {x:event.clientX, y:event.clientY});
    if (contacts.size < 2) return;
    hadMultiple = true;
    if (contacts.size > 2) { blocked = true; clearPair(); return; }
    if (!blocked) {
      onBegin();
      sample();
    }
  }

  function move(event) {
    const point = contacts.get(event.pointerId);
    if (!point) return;
    if (!enabled()) { blocked = true; clearPair(); return; }
    point.x = event.clientX;
    point.y = event.clientY;
    sample();
  }

  function end(event) {
    if (!contacts.has(event.pointerId)) return;
    if (event.type === 'pointerup' && !blocked && contacts.size === 2) {
      move(event);
      applyGestureFrame(false);
    }
    if (event.type === 'pointercancel') blocked = true;
    contacts.delete(event.pointerId);
    clearPair();
    if (!contacts.size) {
      if (hadMultiple) onMultiTouchEnd();
      hadMultiple = false;
      blocked = false;
    }
  }

  function lostCapture(event) {
    const contact = contacts.get(event.pointerId);
    if (!contact) return;
    queueMicrotask(()=>{
      if (contacts.get(event.pointerId) !== contact) return;
      blocked = true;
      clearPair();
    });
  }

  const listen = (target, type, callback) => target?.addEventListener(type, callback,
    {passive:true, signal:listeners.signal});
  listen(canvas, 'pointerdown', down);
  listen(document, 'pointermove', move);
  listen(document, 'pointerup', end);
  listen(document, 'pointercancel', end);
  listen(canvas, 'lostpointercapture', lostCapture);
  listen(document, 'visibilitychange', ()=>{ if (document.hidden) cancel(); });
  for (const event of ['blur', 'pagehide', 'orientationchange']) listen(document.defaultView, event, cancel);
  return {cancel, dispose() { cancel(); listeners.abort(); }};
}
