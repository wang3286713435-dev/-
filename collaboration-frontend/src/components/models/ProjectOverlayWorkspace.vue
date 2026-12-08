<template>
  <section v-if="scope" ref="overlayRegion" class="project-overlay-workspace" aria-label="多模型叠图工作区" tabindex="-1">
    <p v-if="hostError" class="project-overlay-workspace__error" role="alert">{{ hostError }}</p>
    <ProjectOverlayPicker
      v-if="!preview"
      :state="picker.state"
      @toggle="toggle"
      @load-more="loadMore"
      @reload="reload"
      @prepare="prepare"
    />
    <div v-else class="project-overlay-workspace__viewer">
      <div class="project-overlay-workspace__toolbar">
        <button ref="backButton" type="button" class="secondary-button" @click="returnToPicker">返回模型选择</button>
        <p role="status">{{ connected ? '预览连接已建立，模型加载状态请在 Viewer 内查看。' : '正在连接叠图预览…' }}</p>
      </div>
      <iframe
        :key="preview.id"
        ref="frame"
        class="project-overlay-workspace__frame"
        :src="preview.url"
        title="项目多模型叠图 Viewer"
        allow="fullscreen"
        sandbox="allow-scripts allow-same-origin"
        referrerpolicy="no-referrer"
        @load="deliver"
      />
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue';
import type { ReadyModelSummary } from '@zhuoyu/platform-contracts';
import type { ProjectOverlayBootstrap } from '@/api/project-overlay-bootstrap';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import ProjectOverlayPicker from './ProjectOverlayPicker.vue';
import { createProjectOverlayPickerController } from './project-overlay-picker-controller';
import { attestedViewerEndpoint, type AttestedProjectOverlayReceiver as AttestedReceiver } from './project-overlay-receiver';

// The parent release boundary must attest the paired sender and immutable
// receiver assets before supplying this object. URL checks alone are not
// attestation; never generate it by reading the legacy Viewer configuration.
const props = defineProps<{
  workspace?: ActiveCollaborationWorkspace | null;
  attestedReceiver?: AttestedReceiver | null;
}>();

const picker = createProjectOverlayPickerController();
const scope = computed(() => {
  const workspace = props.workspace;
  const endpoint = attestedViewerEndpoint(props.attestedReceiver);
  if (!workspace || !endpoint || !Number.isSafeInteger(workspace.projectId) || workspace.projectId < 1
    || !(Date.parse(workspace.expiresAt) > Date.now())) return null;
  return { workspace, ...endpoint, projectId: workspace.projectId, expiresAt: workspace.expiresAt,
    roleCode: workspace.roleCode, targetPath: workspace.targetPath };
});

type Scope = NonNullable<typeof scope.value>;
type Handoff = {
  id: number;
  scope: Scope;
  abort: AbortController;
  pending: ProjectOverlayBootstrap | null;
  connection?: { close: () => void };
};

const hostError = ref('');
const connected = ref(false);
const preview = shallowRef<{ id: number; url: string } | null>(null);
const frame = shallowRef<HTMLIFrameElement | null>(null);
const backButton = shallowRef<HTMLButtonElement | null>(null);
const overlayRegion = shallowRef<HTMLElement | null>(null);
let handoff: Handoff | null = null;
let nextHandoffId = 0;
let admission = 0;

function isCurrent(candidate: Scope): boolean {
  return scope.value === candidate && props.workspace === candidate.workspace
    && props.workspace.projectId === candidate.projectId && props.workspace.roleCode === candidate.roleCode
    && props.workspace.targetPath === candidate.targetPath && props.workspace.expiresAt === candidate.expiresAt
    && Date.parse(candidate.expiresAt) > Date.now() && props.attestedReceiver === candidate.receiver
    && props.attestedReceiver.origin === candidate.origin && props.attestedReceiver.frameUrl === candidate.frameUrl
    && props.attestedReceiver.connect === candidate.connect;
}

function continues(candidate: Handoff): boolean {
  if (handoff !== candidate) return false;
  if (!candidate.abort.signal.aborted && isCurrent(candidate.scope)) return true;
  // Expiry is wall-clock state, not a reactive prop change. Clear only the
  // operation this callback still owns; a newer preview must remain untouched.
  clearPreview();
  hostError.value = '项目会话已变化，请重新打开项目。';
  return false;
}

function closeConnection(connection: Handoff['connection'] | void) {
  try { if (connection) connection.close(); } catch { /* Do not expose receiver errors. */ }
}

function clearPreview() {
  const active = handoff;
  handoff = null;
  if (active) {
    active.pending = null;
    active.abort.abort();
    closeConnection(active.connection);
  }
  connected.value = false;
  preview.value = null;
}

function focusPicker(current: Scope) {
  void nextTick(() => {
    if (isCurrent(current) && !preview.value) overlayRegion.value?.focus();
  });
}

function cancelWithNotice(candidate: Handoff) {
  if (!continues(candidate)) return;
  const wasVisible = preview.value !== null;
  clearPreview();
  hostError.value = '未能连接叠图预览。请重新选择模型后再试。';
  if (wasVisible) focusPicker(candidate.scope);
}

function reload() {
  const attempt = ++admission;
  clearPreview();
  hostError.value = '';
  picker.dispose();
  const current = scope.value;
  // Prop updates in one parent render can be delivered one by one. Revoke
  // immediately, but only read with the final pair after that render settles.
  if (current) void nextTick(() => {
    if (attempt === admission && isCurrent(current)) void picker.open(current.workspace);
  });
}

function toggle(member: ReadyModelSummary) {
  const current = scope.value;
  if (current && isCurrent(current) && !handoff) picker.toggle(member);
}

function loadMore() {
  const current = scope.value;
  if (current && isCurrent(current) && !handoff) void picker.loadMore();
}

async function prepare() {
  const current = scope.value;
  if (!current || !isCurrent(current) || handoff) return;
  hostError.value = '';
  const pending: Handoff = { id: ++nextHandoffId, scope: current, abort: new AbortController(), pending: null };
  handoff = pending;
  try {
    const payload = await picker.prepare();
    if (!continues(pending)) return;
    if (!payload) { clearPreview(); return; }
    if (payload.projectId !== String(current.projectId) || payload.modelSources.length < 2
      || payload.modelSources.length > 12
      || payload.modelSources.some(source => source.bootstrap.projectId !== payload.projectId)) {
      cancelWithNotice(pending);
      return;
    }
    pending.pending = payload;
    preview.value = { id: pending.id, url: current.frameUrl };
    void nextTick(() => { if (continues(pending)) backButton.value?.focus(); });
  } catch {
    cancelWithNotice(pending);
  }
}

async function deliver(event: Event) {
  const pending = handoff;
  const currentFrame = frame.value;
  if (!pending || preview.value?.id !== pending.id || !currentFrame || event.currentTarget !== currentFrame
    || !continues(pending)) return;

  const targetWindow = currentFrame.contentWindow;
  const payload = pending.pending;
  pending.pending = null;
  if (!targetWindow || !payload) {
    // Do not re-send on a second load or navigation of this frame.
    cancelWithNotice(pending);
    return;
  }
  try {
    const { connect, origin: targetOrigin } = pending.scope;
    const connection = await connect({ targetWindow, targetOrigin,
      payload, signal: pending.abort.signal });
    if (!continues(pending)) { closeConnection(connection); return; }
    pending.connection = connection || undefined;
    connected.value = true;
  } catch {
    cancelWithNotice(pending);
  }
}

function returnToPicker() {
  clearPreview();
  hostError.value = '';
  if (scope.value) focusPicker(scope.value);
}

watch(scope, reload, { immediate: true, flush: 'sync' });
onBeforeUnmount(() => { admission += 1; clearPreview(); picker.dispose(); });
</script>

<style scoped>
.project-overlay-workspace__viewer { display: grid; gap: 12px; min-inline-size: 0; }
.project-overlay-workspace__toolbar { align-items: center; display: flex; flex-wrap: wrap; gap: 8px 16px; }
.project-overlay-workspace__toolbar p { color: var(--zy-muted); margin: 0; }
.project-overlay-workspace__error { color: var(--zy-danger); }
.project-overlay-workspace__frame {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  block-size: clamp(18rem, 62vh, 48rem);
  box-sizing: border-box;
  inline-size: 100%;
}
</style>
