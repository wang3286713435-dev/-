type GsapModule = typeof import('gsap');
export type GsapInstance = GsapModule['default'];
type GsapContext = ReturnType<GsapInstance['context']>;

let gsapPromise: Promise<GsapInstance | null> | null = null;

/**
 * Returns true in SSR/Node environments or whenever the user prefers reduced motion.
 */
export function prefersReducedMotion(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
    return true;
  }
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

/**
 * Dynamically imports GSAP so it stays out of the eager launch bundle closure.
 */
export function loadGsap(): Promise<GsapInstance | null> {
  if (prefersReducedMotion()) {
    return Promise.resolve(null);
  }
  if (!gsapPromise) {
    gsapPromise = import('gsap')
      .then((module) => module.default ?? (module as unknown as GsapInstance))
      .catch(() => {
        gsapPromise = null;
        return null;
      });
  }
  return gsapPromise;
}

export interface MotionScope {
  run: (effect: (gsap: GsapInstance, root: HTMLElement) => void) => void;
  revert: () => void;
}

/**
 * Creates a component-scoped GSAP context that safely handles async import races
 * and guarantees full cleanup on unmount.
 */
export function createMotionScope(getRoot: () => HTMLElement | null): MotionScope {
  let disposed = false;
  let version = 0;
  let activeContext: GsapContext | null = null;

  function revert(): void {
    disposed = true;
    version += 1;
    activeContext?.revert();
    activeContext = null;
  }

  function run(effect: (gsap: GsapInstance, root: HTMLElement) => void): void {
    if (disposed || prefersReducedMotion()) return;
    const currentVersion = ++version;
    void loadGsap().then((gsap) => {
      if (!gsap || disposed || currentVersion !== version) return;
      const root = getRoot();
      if (!root) return;
      activeContext?.revert();
      activeContext = gsap.context(() => {
        effect(gsap, root);
      }, root);
    });
  }

  return { run, revert };
}

function runSingleElementEffect(
  el: HTMLElement | null,
  effect: (gsap: GsapInstance, target: HTMLElement) => void
): () => void {
  if (!el || prefersReducedMotion()) {
    return () => {};
  }
  let cancelled = false;
  let context: GsapContext | null = null;
  void loadGsap().then((gsap) => {
    if (!gsap || cancelled || !el.isConnected) return;
    context = gsap.context(() => {
      effect(gsap, el);
    }, el);
  });
  return () => {
    cancelled = true;
    context?.revert();
    context = null;
  };
}

/**
 * Sheet / glass modal reveal (`y: 22 -> 0`, `scale: 0.968 -> 1`, `opacity: 0 -> 1`).
 */
export function animateGlassReveal(
  el: HTMLElement | null,
  opts: { y?: number; scale?: number; duration?: number } = {}
): () => void {
  const { y = 22, scale = 0.968, duration = 0.62 } = opts;
  return runSingleElementEffect(el, (gsap, target) => {
    gsap.from(target, {
      y,
      scale,
      opacity: 0,
      duration,
      ease: 'expo.out',
      clearProps: 'transform,opacity'
    });
  });
}

/**
 * Staggered entrance for cards or list rows (capped by `maxItems` for instant perceived speed).
 */
export function animateStaggerReveal(
  root: HTMLElement | null,
  selector: string,
  opts: { y?: number; scale?: number; duration?: number; stagger?: number; maxItems?: number } = {}
): () => void {
  if (!root || prefersReducedMotion() || typeof root.querySelectorAll !== 'function') {
    return () => {};
  }
  const { y = 16, scale = 0.985, duration = 0.48, stagger = 0.045, maxItems = 14 } = opts;
  let cancelled = false;
  let context: GsapContext | null = null;
  void loadGsap().then((gsap) => {
    if (!gsap || cancelled || !root.isConnected) return;
    const targets = Array.from(root.querySelectorAll<HTMLElement>(selector)).slice(0, maxItems);
    if (targets.length === 0) return;
    context = gsap.context(() => {
      gsap.from(targets, {
        y,
        scale,
        opacity: 0,
        duration,
        stagger,
        ease: 'power3.out',
        clearProps: 'transform,opacity'
      });
    }, root);
  });
  return () => {
    cancelled = true;
    context?.revert();
    context = null;
  };
}

/**
 * Route view cross-lift (`y: 10 -> 0`, `opacity: 0 -> 1`).
 */
export function animateRouteCrossLift(el: HTMLElement | null): () => void {
  return runSingleElementEffect(el, (gsap, target) => {
    gsap.from(target, {
      y: 10,
      opacity: 0,
      duration: 0.36,
      ease: 'power3.out',
      clearProps: 'transform,opacity'
    });
  });
}

/**
 * Translucent popover / context menu entrance.
 */
export function animatePopoverEnter(
  el: HTMLElement | null,
  opts: { y?: number; scale?: number; duration?: number } = {}
): () => void {
  const { y = -6, scale = 0.96, duration = 0.24 } = opts;
  return runSingleElementEffect(el, (gsap, target) => {
    gsap.from(target, {
      y,
      scale,
      opacity: 0,
      duration,
      ease: 'expo.out',
      clearProps: 'transform,opacity'
    });
  });
}

/**
 * Inspector / side sheet slide-in from the trailing edge.
 */
export function animateSideSheetEnter(el: HTMLElement | null): () => void {
  return runSingleElementEffect(el, (gsap, target) => {
    gsap.from(target, {
      x: 24,
      opacity: 0,
      duration: 0.38,
      ease: 'expo.out',
      clearProps: 'transform,opacity'
    });
  });
}

/**
 * Positions and glides a sliding segmented-control indicator pill using `offsetLeft`/`offsetWidth`.
 * Safely no-ops in Node/custom renderer stubs where layout metrics are absent.
 */
export function animateSegmentedPill(
  indicator: HTMLElement | null,
  target: HTMLElement | null,
  immediate = false
): () => void {
  if (!indicator || !target) return () => {};
  const x = target.offsetLeft;
  const width = target.offsetWidth;
  if (typeof x !== 'number' || typeof width !== 'number' || width <= 0) {
    return () => {};
  }

  if (immediate || prefersReducedMotion()) {
    if (indicator.style) {
      indicator.style.transform = `translateX(${x}px)`;
      indicator.style.width = `${width}px`;
      indicator.style.opacity = '1';
    }
    return () => {};
  }

  let cancelled = false;
  void loadGsap().then((gsap) => {
    if (!gsap || cancelled || !indicator.isConnected) return;
    gsap.to(indicator, {
      x,
      width,
      opacity: 1,
      duration: 0.36,
      ease: 'expo.out',
      overwrite: 'auto'
    });
  });
  return () => {
    cancelled = true;
  };
}

/**
 * Delegated Apple-style tactile press feedback (`scale: 0.975` on down, gentle spring release).
 */
export function bindTactilePress(
  container: HTMLElement | null,
  selector = 'button:not(:disabled), a.primary-button, a.secondary-button'
): () => void {
  if (!container || prefersReducedMotion() || typeof container.addEventListener !== 'function') {
    return () => {};
  }

  let gsapRef: GsapInstance | null = null;
  let disposed = false;
  let activeTarget: HTMLElement | null = null;

  void loadGsap().then((gsap) => {
    if (!disposed) {
      gsapRef = gsap;
    }
  });

  function resolveTarget(event: Event): HTMLElement | null {
    const raw = event.target;
    if (!raw || typeof (raw as HTMLElement).closest !== 'function') return null;
    return (raw as HTMLElement).closest<HTMLElement>(selector);
  }

  function releaseTarget(target: HTMLElement | null): void {
    if (!target || !gsapRef) return;
    gsapRef.to(target, {
      scale: 1,
      duration: 0.34,
      ease: 'back.out(2.2)',
      overwrite: 'auto',
      clearProps: 'transform'
    });
  }

  function onPointerDown(event: Event): void {
    if (!gsapRef || prefersReducedMotion()) return;
    const target = resolveTarget(event);
    if (!target) return;
    activeTarget = target;
    gsapRef.to(target, {
      scale: 0.975,
      duration: 0.12,
      ease: 'power2.out',
      overwrite: 'auto'
    });
  }

  function onPointerEnd(): void {
    if (!activeTarget) return;
    const target = activeTarget;
    activeTarget = null;
    releaseTarget(target);
  }

  container.addEventListener('pointerdown', onPointerDown, { passive: true });
  container.addEventListener('pointerup', onPointerEnd, { passive: true });
  container.addEventListener('pointercancel', onPointerEnd, { passive: true });
  container.addEventListener('pointerleave', onPointerEnd, { passive: true });

  return () => {
    disposed = true;
    container.removeEventListener('pointerdown', onPointerDown);
    container.removeEventListener('pointerup', onPointerEnd);
    container.removeEventListener('pointercancel', onPointerEnd);
    container.removeEventListener('pointerleave', onPointerEnd);
    if (activeTarget && gsapRef) {
      gsapRef.set(activeTarget, { clearProps: 'transform' });
    }
    activeTarget = null;
  };
}

/**
 * Subtle ambient wallpaper orb drift for Auth / Launch luminous backdrops.
 */
export function animateAmbientOrbs(root: HTMLElement | null, selector: string): () => void {
  if (!root || prefersReducedMotion() || typeof root.querySelectorAll !== 'function') {
    return () => {};
  }
  let cancelled = false;
  let context: GsapContext | null = null;
  void loadGsap().then((gsap) => {
    if (!gsap || cancelled || !root.isConnected) return;
    const orbs = Array.from(root.querySelectorAll<HTMLElement>(selector));
    if (orbs.length === 0) return;
    context = gsap.context(() => {
      orbs.forEach((orb, index) => {
        const direction = index % 2 === 0 ? 1 : -1;
        gsap.to(orb, {
          x: direction * 18,
          y: -direction * 14,
          scale: 1.05,
          duration: 12 + index * 2.4,
          ease: 'sine.inOut',
          yoyo: true,
          repeat: -1
        });
      });
    }, root);
  });
  return () => {
    cancelled = true;
    context?.revert();
    context = null;
  };
}
