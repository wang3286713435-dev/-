import gsap from 'gsap';

export interface AppleEntranceOptions {
  stagger?: number;
  y?: number;
  scale?: number;
  duration?: number;
  delay?: number;
}

export function prefersReducedMotion(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
    return true;
  }
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

export function animateGlassCardReveal(el: HTMLElement | null): () => void {
  if (!el || prefersReducedMotion()) {
    return () => {};
  }
  const ctx = gsap.context(() => {
    gsap.fromTo(
      el,
      {
        y: 22,
        scale: 0.968,
        opacity: 0
      },
      {
        y: 0,
        scale: 1,
        opacity: 1,
        duration: 0.68,
        ease: 'expo.out',
        clearProps: 'transform,opacity'
      }
    );
  }, el);
  return () => ctx.revert();
}

export function animateAppleEntrance(
  root: HTMLElement | null,
  selector: string,
  options: AppleEntranceOptions = {}
): () => void {
  if (!root || prefersReducedMotion()) {
    return () => {};
  }
  const targets = Array.from(root.querySelectorAll<HTMLElement>(selector));
  if (!targets.length) {
    return () => {};
  }

  const {
    stagger = 0.055,
    y = 16,
    scale = 0.985,
    duration = 0.52,
    delay = 0
  } = options;

  const ctx = gsap.context(() => {
    gsap.fromTo(
      targets,
      { y, scale, opacity: 0 },
      {
        y: 0,
        scale: 1,
        opacity: 1,
        duration,
        delay,
        stagger,
        ease: 'power3.out',
        overwrite: 'auto',
        clearProps: 'transform,opacity'
      }
    );
  }, root);

  return () => ctx.revert();
}

export function animateRouteLift(el: HTMLElement | null): () => void {
  if (!el || prefersReducedMotion()) {
    return () => {};
  }
  const ctx = gsap.context(() => {
    gsap.fromTo(
      el,
      { y: 10, opacity: 0.01 },
      {
        y: 0,
        opacity: 1,
        duration: 0.36,
        ease: 'power3.out',
        overwrite: 'auto',
        clearProps: 'transform,opacity'
      }
    );
  }, el);
  return () => ctx.revert();
}

export function animateAmbientOrbs(
  root: HTMLElement | null,
  selector = '.apple-ambient-orb'
): () => void {
  if (!root || prefersReducedMotion()) {
    return () => {};
  }
  const orbs = Array.from(root.querySelectorAll<HTMLElement>(selector));
  if (!orbs.length) {
    return () => {};
  }

  const presets = [
    { x: 36, y: -24, scale: 1.07, duration: 13 },
    { x: -32, y: 28, scale: 0.95, duration: 16 },
    { x: 24, y: 20, scale: 1.05, duration: 11.5 }
  ];

  const ctx = gsap.context(() => {
    orbs.forEach((orb, idx) => {
      const preset = presets[idx % presets.length];
      gsap.to(orb, {
        x: preset.x,
        y: preset.y,
        scale: preset.scale,
        duration: preset.duration,
        ease: 'sine.inOut',
        repeat: -1,
        yoyo: true
      });
    });
  }, root);

  return () => ctx.revert();
}

export function attachApplePressFeedback(
  root: HTMLElement | null,
  selector: string
): () => void {
  if (!root || prefersReducedMotion()) {
    return () => {};
  }

  let pressedEl: HTMLElement | null = null;

  const findTarget = (event: Event): HTMLElement | null => {
    const target = event.target;
    if (!(target instanceof Element)) return null;
    const matched = target.closest(selector);
    if (!(matched instanceof HTMLElement) || !root.contains(matched)) return null;
    if (matched.hasAttribute('disabled') || matched.getAttribute('aria-disabled') === 'true') {
      return null;
    }
    return matched;
  };

  const handlePointerDown = (event: PointerEvent) => {
    if (event.button !== 0) return;
    const target = findTarget(event);
    if (!target) return;
    pressedEl = target;
    gsap.to(target, {
      scale: 0.976,
      duration: 0.12,
      ease: 'power2.out',
      overwrite: 'auto'
    });
  };

  const releasePressed = () => {
    if (!pressedEl) return;
    const target = pressedEl;
    pressedEl = null;
    gsap.to(target, {
      scale: 1,
      duration: 0.34,
      ease: 'back.out(2.1)',
      overwrite: 'auto',
      clearProps: 'transform'
    });
  };

  root.addEventListener('pointerdown', handlePointerDown);
  root.addEventListener('pointerup', releasePressed);
  root.addEventListener('pointercancel', releasePressed);
  root.addEventListener('pointerleave', releasePressed);

  return () => {
    root.removeEventListener('pointerdown', handlePointerDown);
    root.removeEventListener('pointerup', releasePressed);
    root.removeEventListener('pointercancel', releasePressed);
    root.removeEventListener('pointerleave', releasePressed);
    if (pressedEl) {
      gsap.set(pressedEl, { clearProps: 'transform' });
      pressedEl = null;
    }
  };
}

export function syncAppleTabIndicator(
  container: HTMLElement | null,
  activeEl: HTMLElement | null,
  indicatorEl: HTMLElement | null,
  immediate = false
): void {
  if (!container || !activeEl || !indicatorEl) return;

  const containerRect = container.getBoundingClientRect();
  const activeRect = activeEl.getBoundingClientRect();
  const x = activeRect.left - containerRect.left + container.scrollLeft;
  const width = activeRect.width;

  if (width <= 0) {
    indicatorEl.style.opacity = '0';
    return;
  }

  if (immediate || prefersReducedMotion()) {
    gsap.set(indicatorEl, { x, width, opacity: 1 });
    return;
  }

  gsap.to(indicatorEl, {
    x,
    width,
    opacity: 1,
    duration: 0.38,
    ease: 'expo.out',
    overwrite: 'auto'
  });
}
