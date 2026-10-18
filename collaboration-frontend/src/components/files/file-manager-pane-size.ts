export const DEFAULT_DIRECTORY_PANE_WIDTH = 320;
export const MIN_DIRECTORY_PANE_WIDTH = 240;
export const MAX_DIRECTORY_PANE_WIDTH = 640;
export const DIRECTORY_PANE_MAX_RATIO = 0.45;

export function clampDirectoryPaneWidth(
  requestedWidth: number,
  containerWidth: number
): number {
  const maxByContainer = Number.isFinite(containerWidth) && containerWidth > 0
    ? Math.max(
      MIN_DIRECTORY_PANE_WIDTH,
      Math.floor(containerWidth * DIRECTORY_PANE_MAX_RATIO)
    )
    : MAX_DIRECTORY_PANE_WIDTH;
  const maximum = Math.min(MAX_DIRECTORY_PANE_WIDTH, maxByContainer);
  return Math.round(Math.min(
    Math.max(requestedWidth, MIN_DIRECTORY_PANE_WIDTH),
    maximum
  ));
}
