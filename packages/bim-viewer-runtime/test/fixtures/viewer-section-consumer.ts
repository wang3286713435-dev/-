import type { ViewerHandle, ViewerState, WorldPoint } from '@zhuoyu/bim-viewer-runtime/mount';

type Section = ViewerState['sections'][number];

// A host may use each snapshot directly, after narrowing by the public kind.
export function describeSection(section: Section): string {
  const anchor: WorldPoint = section.worldAnchor;
  const position: WorldPoint = section.position;
  const visible: boolean = section.helpersVisible;
  switch (section.kind) {
    case 'plane': {
      const axis: 'X' | 'Y' | 'Z' = section.axis;
      const normal: WorldPoint = section.normal;
      const flipped: boolean = section.flipped;
      const controls: readonly number[] = [section.controls.min, section.controls.max, section.controls.value, section.controls.step];
      const showBox: boolean = section.controls.showBox;
      // @ts-expect-error A plane snapshot does not expose internal model bounds.
      section.bounds;
      // @ts-expect-error Range controls do not contain the box-only noRange flag.
      section.controls.noRange;
      return `${axis} ${normal} ${flipped} ${controls} ${showBox} ${anchor} ${position} ${visible}`;
    }
    case 'box': {
      const min: WorldPoint = section.bounds.min;
      const max: WorldPoint = section.bounds.max;
      const noRange: true = section.controls.noRange;
      const showBox: boolean = section.controls.showBox;
      const axis: undefined = section.axis;
      // @ts-expect-error A box has six internal planes, not one public normal.
      section.normal;
      // @ts-expect-error A box snapshot has no flipped flag.
      section.flipped;
      // @ts-expect-error Box controls do not expose a single range value.
      section.controls.value;
      // @ts-expect-error Bounds are a readonly snapshot, including nested tuples.
      section.bounds.min[0] = 0;
      return `${min} ${max} ${noRange} ${showBox} ${axis} ${anchor} ${position} ${visible}`;
    }
    case 'line': {
      const start: WorldPoint = section.start;
      const end: WorldPoint = section.end;
      const normal: WorldPoint = section.normal;
      const flipped: boolean = section.flipped;
      const axis: undefined = section.axis;
      const controls: readonly number[] = [section.controls.min, section.controls.max, section.controls.value, section.controls.step];
      const showBox: boolean = section.controls.showBox;
      // @ts-expect-error A line snapshot does not expose internal model bounds.
      section.bounds;
      // @ts-expect-error Endpoint tuples are readonly.
      section.start[0] = 0;
      return `${start} ${end} ${normal} ${flipped} ${axis} ${controls} ${showBox} ${anchor} ${position} ${visible}`;
    }
    default: {
      const exhaustive: never = section;
      return exhaustive;
    }
  }
}

export function describeViewer(viewer: ViewerHandle): readonly string[] {
  const state = viewer.getState();
  // @ts-expect-error The public snapshot array cannot be mutated by a host.
  state.sections.push(state.sections[0]);
  for (const section of state.sections) {
    // @ts-expect-error Common section snapshot properties are readonly.
    section.position = [0, 0, 0];
    // @ts-expect-error Control visibility is readonly in every union branch.
    section.controls.showBox = false;
    // @ts-expect-error Projected world anchors retain readonly tuple coordinates.
    section.worldAnchor[0] = 1;
  }
  return state.sections.map(describeSection);
}
