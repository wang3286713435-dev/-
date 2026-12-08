<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import type {
  ComponentRow,
  PreviewComponentProperties,
  PreviewComponentSummary,
  PublicViewerContext
} from '@zhuoyu/platform-contracts';

import {
  createEmployeeViewerGateway,
  createPublicViewerGateway,
  type EmployeeViewerContext
} from '@/api/bimViewerV105';
import { FragmentsRuntime, type RuntimeSelection } from '@/lib/fragments-runtime';

type Mode = 'employee' | 'public';
type Panel = 'tree' | 'search' | 'properties' | 'share';
type UiComponent = {
  ref: string;
  name: string;
  category: string | null;
  floor: string | null;
  externalId: string | null;
  hasChildren: boolean;
};

const props = defineProps<{
  mode: Mode;
  employee?: EmployeeViewerContext & {
    modelName?: string;
    versionLabel?: string;
    shareUrl?: string;
  };
  publicToken?: string;
}>();

const canvas = ref<HTMLCanvasElement | null>(null);
const status = ref<'loading' | 'ready' | 'error'>('loading');
const errorMessage = ref('');
const context = ref<PublicViewerContext | null>(null);
const activePanel = ref<Panel>('tree');
const components = ref<UiComponent[]>([]);
const children = ref<Record<string, UiComponent[]>>({});
const rootNextCursor = ref<string | null>(null);
const rootHasMore = ref(false);
const rootTotal = ref(0);
const childNextCursor = ref<Record<string, string | null>>({});
const childHasMore = ref<Record<string, boolean>>({});
const expanded = ref(new Set<string>());
const selected = ref<UiComponent | null>(null);
const properties = ref<PreviewComponentProperties | null>(null);
const componentLoading = ref(false);
const searchText = ref('');
const searchResults = ref<UiComponent[]>([]);
const searchNextCursor = ref<string | null>(null);
const searchHasMore = ref(false);
const searchLoading = ref(false);
const interactionHint = ref('单指旋转 · 双指平移缩放 · 点击构件查看信息');

const modelName = computed(() => context.value?.modelName || props.employee?.modelName || '轻量化模型');
const versionLabel = computed(() => context.value?.versionLabel || props.employee?.versionLabel || '固定版本');
const shareUrl = computed(() => props.employee?.shareUrl ?? '');
const canSearch = computed(() => props.mode === 'public' || status.value === 'ready');
const tabs: ReadonlyArray<readonly [Panel, string]> = [
  ['tree', '构件树'],
  ['search', '搜索'],
  ['properties', '构件信息'],
  ['share', '分享模型']
];

let runtime: FragmentsRuntime | null = null;
let resizeObserver: ResizeObserver | null = null;
let controller: AbortController | null = null;
const pointers = new Map<number, { x: number; y: number }>();
let dragDistance = 0;
let pinchDistance = 0;

onMounted(() => void initialize());
onBeforeUnmount(() => void release());

async function initialize(): Promise<void> {
  await release();
  status.value = 'loading';
  errorMessage.value = '';
  controller = new AbortController();
  try {
    const element = canvas.value;
    if (!element) throw new Error('三维画布未准备好');
    const gateway = props.mode === 'public'
      ? createPublicViewerGateway()
      : createEmployeeViewerGateway(requireEmployee());

    if (props.mode === 'public') {
      if (!props.publicToken) throw new Error('公开预览链接无效');
      context.value = await (gateway as ReturnType<typeof createPublicViewerGateway>)
        .exchange(props.publicToken);
    }
    const catalog = await gateway.resources();
    const resourceItems = 'resources' in catalog ? catalog.resources : catalog.artifacts;
    const fragment = resourceItems.find((item) => item.artifactCode === 'FRAGMENTS_MODEL');
    if (!fragment) throw new Error('该版本没有可用的轻量化几何');
    const bytes = await gateway.resourceBytes({
      handle: 'resourceHandle' in fragment ? fragment.resourceHandle : fragment.artifactHandle,
      sizeBytes: fragment.sizeBytes
    }, controller.signal);
    runtime = new FragmentsRuntime(element);
    runtime.resize();
    await runtime.load(bytes, controller.signal);
    await loadRootComponents();
    resizeObserver = new ResizeObserver(() => runtime?.resize());
    resizeObserver.observe(element);
    status.value = 'ready';
  } catch (error) {
    if (controller?.signal.aborted) return;
    errorMessage.value = friendlyError(error);
    status.value = 'error';
  }
}

async function release(): Promise<void> {
  controller?.abort();
  resizeObserver?.disconnect();
  resizeObserver = null;
  pointers.clear();
  const previous = runtime;
  runtime = null;
  await previous?.dispose();
}

function requireEmployee(): EmployeeViewerContext {
  if (!props.employee) throw new Error('员工模型会话无效');
  return props.employee;
}

async function loadRootComponents(append = false): Promise<void> {
  componentLoading.value = true;
  try {
    if (props.mode === 'public') {
      const page = await createPublicViewerGateway().components({
        pageSize: 100,
        cursor: append ? rootNextCursor.value ?? undefined : undefined
      });
      components.value = append
        ? mergeComponents(components.value, page.items.map(publicComponent))
        : page.items.map(publicComponent);
      rootNextCursor.value = page.nextCursor;
      rootHasMore.value = page.hasMore;
      rootTotal.value = page.total;
    } else {
      const page = await createEmployeeViewerGateway(requireEmployee()).components({
        pageSize: 100,
        cursor: append ? rootNextCursor.value ?? undefined : undefined
      });
      components.value = append
        ? mergeComponents(components.value, page.items.map(employeeComponent))
        : page.items.map(employeeComponent);
      rootNextCursor.value = page.nextCursor;
      rootHasMore.value = page.hasMore;
      rootTotal.value = page.total;
    }
  } finally {
    componentLoading.value = false;
  }
}

async function loadMoreRoot(): Promise<void> {
  if (!rootHasMore.value || !rootNextCursor.value || componentLoading.value) return;
  await loadRootComponents(true);
}

async function toggleNode(component: UiComponent): Promise<void> {
  if (!component.hasChildren) {
    await selectComponent(component, true);
    return;
  }
  const next = new Set(expanded.value);
  if (next.has(component.ref)) {
    next.delete(component.ref);
    expanded.value = next;
    return;
  }
  next.add(component.ref);
  expanded.value = next;
  if (children.value[component.ref] || props.mode !== 'public') return;
  componentLoading.value = true;
  try {
    const page = await createPublicViewerGateway().components({
      parentComponentRef: component.ref,
      pageSize: 100
    });
    children.value = { ...children.value, [component.ref]: page.items.map(publicComponent) };
    childNextCursor.value = { ...childNextCursor.value, [component.ref]: page.nextCursor };
    childHasMore.value = { ...childHasMore.value, [component.ref]: page.hasMore };
  } finally {
    componentLoading.value = false;
  }
}

async function loadMoreChildren(component: UiComponent): Promise<void> {
  const cursor = childNextCursor.value[component.ref];
  if (!childHasMore.value[component.ref] || !cursor || componentLoading.value) return;
  componentLoading.value = true;
  try {
    const page = await createPublicViewerGateway().components({
      parentComponentRef: component.ref,
      pageSize: 100,
      cursor
    });
    children.value = {
      ...children.value,
      [component.ref]: mergeComponents(
        children.value[component.ref] ?? [], page.items.map(publicComponent)
      )
    };
    childNextCursor.value = { ...childNextCursor.value, [component.ref]: page.nextCursor };
    childHasMore.value = { ...childHasMore.value, [component.ref]: page.hasMore };
  } finally {
    componentLoading.value = false;
  }
}

async function runSearch(term = searchText.value, append = false): Promise<void> {
  const normalized = term.trim();
  if (!normalized || !canSearch.value) return;
  searchLoading.value = true;
  activePanel.value = 'search';
  try {
    if (props.mode === 'public') {
      const page = await createPublicViewerGateway().components({
        search: normalized,
        pageSize: 100,
        cursor: append ? searchNextCursor.value ?? undefined : undefined
      });
      searchResults.value = append
        ? mergeComponents(searchResults.value, page.items.map(publicComponent))
        : page.items.map(publicComponent);
      searchNextCursor.value = page.nextCursor;
      searchHasMore.value = page.hasMore;
    } else {
      const page = await createEmployeeViewerGateway(requireEmployee()).components({
        search: normalized,
        pageSize: 100,
        cursor: append ? searchNextCursor.value ?? undefined : undefined
      });
      searchResults.value = append
        ? mergeComponents(searchResults.value, page.items.map(employeeComponent))
        : page.items.map(employeeComponent);
      searchNextCursor.value = page.nextCursor;
      searchHasMore.value = page.hasMore;
    }
  } catch (error) {
    errorMessage.value = friendlyError(error);
  } finally {
    searchLoading.value = false;
  }
}

async function loadMoreSearch(): Promise<void> {
  if (!searchHasMore.value || !searchNextCursor.value || searchLoading.value) return;
  await runSearch(searchText.value, true);
}

async function selectComponent(component: UiComponent, focus: boolean): Promise<void> {
  selected.value = component;
  properties.value = null;
  activePanel.value = 'properties';
  if (component.externalId) {
    const focused = await runtime?.selectExternalId(component.externalId, focus);
    interactionHint.value = focused
      ? `${focus ? '已定位并高亮' : '已高亮'}：${component.name}`
      : '该构件可查看信息，但当前轻量化包未提供可定位几何';
  }
  if (props.mode !== 'public') return;
  componentLoading.value = true;
  try {
    properties.value = await createPublicViewerGateway().properties(component.ref);
  } catch (error) {
    errorMessage.value = friendlyError(error);
  } finally {
    componentLoading.value = false;
  }
}

async function handleCanvasPick(event: PointerEvent): Promise<void> {
  if (!runtime || dragDistance > 8) return;
  try {
    const hit = await runtime.pick(event.clientX, event.clientY);
    if (!hit) return;
    await runtime.selectLocalId(hit.localId);
    const component = await resolveRuntimeSelection(hit);
    if (component) await selectComponent(component, false);
    else interactionHint.value = '已选中构件，但该版本尚无可显示的构件信息';
  } catch (error) {
    errorMessage.value = friendlyError(error);
  }
}

async function hideSelected(): Promise<void> {
  if (!selected.value?.externalId || !runtime) return;
  const hidden = await runtime.hideExternalId(selected.value.externalId);
  interactionHint.value = hidden ? `已隐藏：${selected.value.name}` : '该构件暂时不能隐藏';
}

async function isolateSelected(): Promise<void> {
  if (!selected.value?.externalId || !runtime) return;
  const isolated = await runtime.isolateExternalId(selected.value.externalId);
  interactionHint.value = isolated ? `已隔离：${selected.value.name}` : '该构件暂时不能隔离';
}

async function restoreAll(): Promise<void> {
  if (!runtime) return;
  await runtime.restoreAll();
  interactionHint.value = '已恢复全部构件';
}

async function resolveRuntimeSelection(hit: RuntimeSelection): Promise<UiComponent | null> {
  if (!hit.externalId) return null;
  if (props.mode === 'public') {
    const page = await createPublicViewerGateway().components({ search: hit.externalId, pageSize: 20 });
    const exact = page.items.find((item) => item.externalId === hit.externalId) ?? page.items[0];
    return exact ? publicComponent(exact) : null;
  }
  const page = await createEmployeeViewerGateway(requireEmployee()).components({
    search: hit.externalId, pageSize: 20
  });
  const exact = page.items.find((item) =>
    item.sourceNativeId === hit.externalId || item.componentUuid === hit.externalId
  ) ?? page.items[0];
  return exact ? employeeComponent(exact) : null;
}

function pointerDown(event: PointerEvent): void {
  canvas.value?.setPointerCapture(event.pointerId);
  pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
  dragDistance = 0;
  pinchDistance = twoPointerDistance();
}

function pointerMove(event: PointerEvent): void {
  const previous = pointers.get(event.pointerId);
  if (!previous || !runtime) return;
  const dx = event.clientX - previous.x;
  const dy = event.clientY - previous.y;
  dragDistance += Math.abs(dx) + Math.abs(dy);
  pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
  if (pointers.size >= 2) {
    const distance = twoPointerDistance();
    if (pinchDistance > 0) runtime.zoom((pinchDistance - distance) * 4);
    pinchDistance = distance;
    runtime.pan(dx / 2, dy / 2);
  } else if (event.buttons === 2 || event.shiftKey) runtime.pan(dx, dy);
  else runtime.rotate(dx, dy);
}

async function pointerUp(event: PointerEvent): Promise<void> {
  const shouldPick = pointers.size === 1;
  pointers.delete(event.pointerId);
  if (canvas.value?.hasPointerCapture(event.pointerId)) {
    canvas.value.releasePointerCapture(event.pointerId);
  }
  if (shouldPick) await handleCanvasPick(event);
}

function twoPointerDistance(): number {
  const values = [...pointers.values()];
  if (values.length < 2) return 0;
  return Math.hypot(values[0]!.x - values[1]!.x, values[0]!.y - values[1]!.y);
}

function wheel(event: WheelEvent): void {
  event.preventDefault();
  runtime?.zoom(event.deltaY);
}

async function copyShareUrl(): Promise<void> {
  if (!shareUrl.value) return;
  try {
    await navigator.clipboard.writeText(shareUrl.value);
    interactionHint.value = '公开预览链接已复制';
  } catch {
    interactionHint.value = '浏览器未允许自动复制，请长按链接复制';
  }
}

function goBack(): void {
  window.history.back();
}

function publicComponent(item: PreviewComponentSummary): UiComponent {
  return {
    ref: item.componentRef,
    name: item.name,
    category: item.category,
    floor: item.floor,
    externalId: item.externalId,
    hasChildren: item.hasChildren
  };
}

function employeeComponent(item: ComponentRow): UiComponent {
  return {
    ref: item.componentLocalId,
    name: item.componentName,
    category: item.componentCategory || item.componentType,
    floor: item.floorName,
    externalId: item.sourceNativeId || item.componentUuid,
    hasChildren: false
  };
}

function mergeComponents(current: UiComponent[], incoming: UiComponent[]): UiComponent[] {
  const seen = new Set(current.map((item) => item.ref));
  return [...current, ...incoming.filter((item) => !seen.has(item.ref))];
}

function friendlyError(error: unknown): string {
  return error instanceof Error && error.message.trim()
    ? error.message
    : '轻量化模型暂时无法打开';
}
</script>

<template>
  <main class="viewer-shell" :aria-busy="status === 'loading'">
    <header class="viewer-header">
      <div class="viewer-header__identity">
        <span class="viewer-header__badge">BIM</span>
        <div>
          <strong>{{ modelName }}</strong>
          <span>{{ versionLabel }} · {{ mode === 'public' ? '安全公开预览' : '项目内预览' }}</span>
        </div>
      </div>
      <button class="icon-button" type="button" :disabled="status !== 'ready'" @click="runtime?.reset()">
        重置视角
      </button>
    </header>

    <section class="viewer-stage">
      <canvas
        ref="canvas"
        class="viewer-canvas"
        aria-label="BIM 三维模型画布"
        tabindex="0"
        @contextmenu.prevent
        @pointerdown="pointerDown"
        @pointermove="pointerMove"
        @pointerup="pointerUp"
        @pointercancel="pointerUp"
        @wheel="wheel"
      />
      <div v-if="status === 'loading'" class="viewer-overlay" role="status">
        <span class="viewer-spinner" aria-hidden="true" />
        <strong>正在打开 {{ versionLabel }}</strong>
        <span>正在核对固定版本并读取轻量化几何</span>
      </div>
      <div v-else-if="status === 'error'" class="viewer-overlay viewer-overlay--error" role="alert">
        <strong>模型暂时无法打开</strong>
        <span>{{ errorMessage }}</span>
        <button type="button" @click="initialize">重新尝试</button>
      </div>
      <p v-else class="viewer-hint">{{ interactionHint }}</p>
    </section>

    <section class="viewer-controls" aria-label="模型控制面板">
      <nav class="viewer-tabs" aria-label="模型功能">
        <button v-for="tab in tabs" :key="tab[0]" type="button"
          :class="{ active: activePanel === tab[0] }" @click="activePanel = tab[0]">
          {{ tab[1] }}
        </button>
      </nav>

      <div class="viewer-panel">
        <template v-if="activePanel === 'tree'">
          <div class="panel-heading">
            <strong>构件清单</strong><span>{{ components.length }} / {{ rootTotal || components.length }} 项</span>
          </div>
          <p v-if="componentLoading" class="panel-state">正在读取构件…</p>
          <ul v-else class="component-list">
            <li v-for="component in components" :key="component.ref">
              <button type="button" @click="toggleNode(component)">
                <span>{{ component.hasChildren ? (expanded.has(component.ref) ? '⌄' : '›') : '·' }}</span>
                <span><strong>{{ component.name }}</strong><small>{{ component.category || component.floor || '模型构件' }}</small></span>
              </button>
              <ul v-if="expanded.has(component.ref)" class="component-list component-list--nested">
                <li v-for="child in children[component.ref] || []" :key="child.ref">
                  <button type="button" @click="selectComponent(child, true)">
                    <span>·</span><span><strong>{{ child.name }}</strong><small>{{ child.category || child.floor || '模型构件' }}</small></span>
                  </button>
                </li>
                <li v-if="childHasMore[component.ref]" class="component-list__more">
                  <button type="button" @click="loadMoreChildren(component)"><span>＋</span><span>加载更多构件</span></button>
                </li>
              </ul>
            </li>
          </ul>
          <button v-if="rootHasMore" class="load-more" type="button" @click="loadMoreRoot">加载更多构件</button>
        </template>

        <template v-else-if="activePanel === 'search'">
          <form class="component-search" @submit.prevent="runSearch()">
            <input v-model="searchText" type="search" maxlength="80" placeholder="搜索构件名称、编码或 GUID" />
            <button type="submit" :disabled="searchLoading || !searchText.trim()">{{ searchLoading ? '搜索中' : '搜索' }}</button>
          </form>
          <ul class="component-list component-list--results">
            <li v-for="component in searchResults" :key="component.ref">
              <button type="button" @click="selectComponent(component, true)">
                <span>⌖</span><span><strong>{{ component.name }}</strong><small>{{ component.category || component.floor || component.externalId || '模型构件' }}</small></span>
              </button>
            </li>
          </ul>
          <button v-if="searchHasMore" class="load-more" type="button" @click="loadMoreSearch">加载更多构件</button>
          <p v-if="!searchLoading && searchText && !searchResults.length" class="panel-state">没有匹配的构件。</p>
        </template>

        <template v-else-if="activePanel === 'properties'">
          <div v-if="selected" class="property-sheet">
            <div class="panel-heading"><strong>{{ selected.name }}</strong><span>{{ selected.category || '模型构件' }}</span></div>
            <div class="component-actions">
              <button type="button" :disabled="!selected.externalId" @click="hideSelected">隐藏构件</button>
              <button type="button" :disabled="!selected.externalId" @click="isolateSelected">隔离构件</button>
              <button type="button" @click="restoreAll">恢复全部</button>
            </div>
            <dl>
              <template v-if="properties">
                <template v-for="group in properties.groups" :key="group.name">
                  <div class="property-group">{{ group.name }}</div>
                  <div v-for="item in group.items" :key="`${group.name}-${item.name}`">
                    <dt>{{ item.name }}</dt><dd>{{ item.value }}</dd>
                  </div>
                </template>
              </template>
              <template v-else>
                <div><dt>楼层</dt><dd>{{ selected.floor || '—' }}</dd></div>
                <div><dt>构件标识</dt><dd>{{ selected.externalId || '—' }}</dd></div>
              </template>
            </dl>
          </div>
          <p v-else class="panel-state">在画布、构件树或搜索结果中选择一个构件。</p>
        </template>

        <template v-else>
          <div class="share-panel">
            <template v-if="mode === 'public'">
              <strong>这是 {{ versionLabel }} 的只读公开预览</strong>
              <p>链接不会自动跟随其他模型版本，且到期后会关闭。</p>
            </template>
            <template v-else-if="shareUrl">
              <strong>分享当前固定版本</strong>
              <a :href="shareUrl" target="_blank" rel="noopener">{{ shareUrl }}</a>
              <button type="button" @click="copyShareUrl">复制公开预览链接</button>
            </template>
            <template v-else>
              <strong>分享当前版本</strong>
              <p>返回模型详情，可先选择 1、3、7 或 30 天有效期，再创建公开预览链接。</p>
              <button type="button" @click="goBack">返回模型详情</button>
            </template>
          </div>
        </template>
      </div>
    </section>
  </main>
</template>

<style scoped>
.viewer-shell { --panel: min(40dvh, 390px); background: #e9f0f8; color: #101827; display: grid; grid-template-rows: auto minmax(220px, 1fr) auto; height: 100dvh; min-height: 520px; overflow: hidden; }
.viewer-header { align-items: center; backdrop-filter: blur(18px); background: rgb(247 250 253 / 88%); border-bottom: 1px solid rgb(125 151 181 / 22%); display: flex; justify-content: space-between; min-height: 68px; padding: 10px clamp(14px, 3vw, 28px); position: relative; z-index: 3; }
.viewer-header__identity { align-items: center; display: flex; gap: 12px; min-width: 0; }
.viewer-header__identity div { display: grid; min-width: 0; }
.viewer-header__identity strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.viewer-header__identity span { color: #64748b; font-size: 12px; }
.viewer-header__badge { align-items: center; background: linear-gradient(135deg, #dbeafe, #eff6ff); border: 1px solid #93c5fd; border-radius: 12px; color: #075ecc !important; display: flex; flex: 0 0 42px; font-size: 11px !important; font-weight: 800; height: 42px; justify-content: center; }
.icon-button, .viewer-overlay button, .component-search button, .share-panel button { background: #0b72e7; border: 0; border-radius: 10px; color: white; cursor: pointer; min-height: 40px; padding: 0 16px; }
.icon-button:disabled { cursor: default; opacity: .45; }
.viewer-stage { min-height: 0; overflow: hidden; position: relative; touch-action: none; }
.viewer-canvas { display: block; height: 100%; outline: none; width: 100%; }
.viewer-overlay { align-items: center; backdrop-filter: blur(12px); background: rgb(236 243 251 / 82%); display: flex; flex-direction: column; gap: 8px; inset: 0; justify-content: center; padding: 30px; position: absolute; text-align: center; }
.viewer-overlay span { color: #64748b; }
.viewer-overlay--error strong { color: #b4232d; }
.viewer-spinner { animation: spin .8s linear infinite; border: 3px solid #bfd6f5; border-radius: 50%; border-top-color: #0b72e7; height: 30px; width: 30px; }
.viewer-hint { background: rgb(15 23 42 / 70%); border-radius: 999px; bottom: 10px; color: white; font-size: 12px; left: 50%; margin: 0; max-width: calc(100% - 28px); padding: 7px 14px; position: absolute; text-align: center; transform: translateX(-50%); }
.viewer-controls { backdrop-filter: blur(22px) saturate(1.25); background: rgb(248 251 255 / 91%); border: 1px solid rgb(133 163 196 / 25%); border-radius: 20px 20px 0 0; box-shadow: 0 -14px 42px rgb(37 77 119 / 10%); max-height: var(--panel); min-height: 168px; overflow: hidden; position: relative; z-index: 2; }
.viewer-tabs { border-bottom: 1px solid #dce6f1; display: grid; grid-template-columns: repeat(4, 1fr); }
.viewer-tabs button { background: transparent; border: 0; border-bottom: 3px solid transparent; color: #66778c; cursor: pointer; font: inherit; min-height: 50px; }
.viewer-tabs button.active { border-bottom-color: #0b72e7; color: #075ecc; font-weight: 760; }
.viewer-panel { max-height: calc(var(--panel) - 52px); min-height: 116px; overflow: auto; padding: 14px clamp(14px, 3vw, 26px) max(16px, env(safe-area-inset-bottom)); }
.panel-heading { align-items: center; display: flex; justify-content: space-between; margin-bottom: 10px; }
.panel-heading span { color: #718197; font-size: 12px; }
.panel-state { color: #718197; margin: 20px 0; text-align: center; }
.component-list { display: grid; gap: 6px; list-style: none; margin: 0; padding: 0; }
.component-list button { align-items: center; background: rgb(255 255 255 / 68%); border: 1px solid #dce7f3; border-radius: 11px; color: #172033; cursor: pointer; display: grid; gap: 10px; grid-template-columns: 18px minmax(0, 1fr); min-height: 50px; padding: 8px 12px; text-align: left; width: 100%; }
.component-list button span:last-child { display: grid; min-width: 0; }
.component-list strong, .component-list small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.component-list small { color: #748398; }
.component-list--nested { margin: 6px 0 8px 24px; }
.load-more { background: #edf5ff; border: 1px solid #bdd6f4; border-radius: 10px; color: #075ecc; cursor: pointer; margin-top: 10px; min-height: 42px; width: 100%; }
.component-search { display: grid; gap: 8px; grid-template-columns: minmax(0, 1fr) auto; }
.component-search input { background: white; border: 1px solid #cbd9e9; border-radius: 10px; font: inherit; min-height: 44px; padding: 0 13px; }
.component-list--results { margin-top: 12px; }
.property-sheet dl { display: grid; gap: 1px; margin: 0; }
.component-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; }
.component-actions button { background: #edf5ff; border: 1px solid #bdd6f4; border-radius: 9px; color: #075ecc; cursor: pointer; min-height: 38px; padding: 0 13px; }
.component-actions button:disabled { cursor: default; opacity: .42; }
.property-sheet dl > div:not(.property-group) { background: rgb(255 255 255 / 62%); display: grid; gap: 14px; grid-template-columns: minmax(100px, .7fr) minmax(0, 1.3fr); padding: 10px 12px; }
.property-sheet dt { color: #64748b; }
.property-sheet dd { margin: 0; overflow-wrap: anywhere; text-align: right; }
.property-group { color: #075ecc; font-size: 12px; font-weight: 750; padding: 12px 2px 6px; }
.share-panel { display: grid; gap: 10px; justify-items: start; }
.share-panel p { color: #66778c; margin: 0; }
.share-panel a { color: #075ecc; max-width: 100%; overflow-wrap: anywhere; }
@keyframes spin { to { transform: rotate(360deg); } }
@media (min-width: 900px) { .viewer-shell { --panel: min(34dvh, 330px); } .viewer-controls { margin: 0 auto; max-width: 1180px; width: min(calc(100% - 32px), 1180px); } }
@media (prefers-reduced-motion: reduce) { .viewer-spinner { animation-duration: 1.6s; } }
</style>
