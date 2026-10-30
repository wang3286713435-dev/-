<template>
  <section v-if="allowed" class="mvp-page read-repair-page" :aria-busy="busy">
    <header class="mvp-page__header">
      <h1>单文件读取修复</h1>
      <el-tag type="warning" effect="plain">超级管理员维护</el-tag>
    </header>

    <p v-if="error" id="repair-error" class="repair-error" role="alert">{{ error }}</p>
    <section class="repair-section" aria-labelledby="repair-target-heading">
      <h2 id="repair-target-heading">精确目标</h2>
      <form class="repair-target" @submit.prevent="prepare">
        <label for="repair-project">项目编号
          <input id="repair-project" v-model="form.project" inputmode="numeric" pattern="[1-9][0-9]*"
            required :disabled="busy || !!flow.executionRequestId" :aria-describedby="error ? 'repair-error' : undefined" />
        </label>
        <label for="repair-file">文件编号
          <input id="repair-file" v-model="form.file" inputmode="numeric" pattern="[1-9][0-9]*"
            required :disabled="busy || !!flow.executionRequestId" />
        </label>
        <label for="repair-object">目标对象版本编号
          <input id="repair-object" v-model="form.object" inputmode="numeric" pattern="[1-9][0-9]*"
            required :disabled="busy || !!flow.executionRequestId" />
        </label>
        <div class="repair-actions">
          <el-button native-type="submit" :icon="View" :loading="flow.pending === 'preview'"
            :disabled="busy || !!flow.executionRequestId">预演</el-button>
          <el-button :icon="RefreshLeft" :disabled="busy" @click="reset">更换目标</el-button>
        </div>
      </form>
    </section>

    <section v-if="flow.preview" class="repair-section" aria-labelledby="repair-plan-heading">
      <div class="section-heading">
        <h2 id="repair-plan-heading">预演结果</h2>
        <el-tag :type="expired ? 'danger' : 'success'" effect="plain">{{ expired ? '已过期' : '待确认' }}</el-tag>
      </div>
      <dl class="repair-facts">
        <div><dt>文件 / 固定版本</dt><dd>{{ flow.preview.fileId }} / {{ flow.preview.revisionId }}</dd></div>
        <div><dt>旧对象 → 目标对象</dt><dd>{{ flow.preview.oldObjectVersionId }} → {{ flow.preview.targetObjectVersionId }}</dd></div>
        <div><dt>当前绑定</dt><dd>{{ flow.preview.currentBindingId }}</dd></div>
        <div><dt>文件 / 来源行版本</dt><dd>{{ flow.preview.fileRowVersion }} / {{ flow.preview.sourceRowVersion }}</dd></div>
        <div><dt>固定大小</dt><dd>{{ flow.preview.sizeBytes.toLocaleString() }} B</dd></div>
        <div><dt>预演有效至</dt><dd>{{ date(flow.preview.expiresAt) }}</dd></div>
        <div class="fact-wide"><dt>SHA-256</dt><dd><code>{{ flow.preview.checksum }}</code></dd></div>
        <div class="fact-wide"><dt>源文件核验时间</dt><dd>{{ date(flow.preview.sourceObservedAt) }}</dd></div>
      </dl>
      <div class="repair-actions">
        <el-button type="primary" :icon="Check" :loading="flow.pending === 'execute'"
          :disabled="busy || !!flow.execution || !!flow.rollbackResult || (expired && !flow.executionRequestId)"
          @click="execute">{{ flow.executionRequestId && !flow.execution ? '核对并重试原请求' : '确认单文件修复' }}</el-button>
        <span v-if="expired && !flow.executionRequestId" class="repair-note">预演已过期</span>
      </div>
    </section>

    <section v-if="flow.executionRequestId || flow.execution || flow.rollbackResult" class="repair-section" aria-labelledby="repair-receipt-heading" aria-live="polite">
      <h2 id="repair-receipt-heading">执行回执</h2>
      <p v-if="flow.executionRequestId" class="receipt-id">请求编号 <code>{{ flow.executionRequestId }}</code></p>
      <p v-if="flow.rollbackResult" class="repair-warning">旧读取绑定已恢复；这不代表旧对象可读，已撤销票据不会恢复。</p>
      <p v-else-if="flow.execution" class="repair-success">读取绑定修复已提交{{ flow.execution.reused ? '（已复用原执行回执）' : '' }}。</p>
      <p v-else class="repair-warning">执行结果尚未确认。请保留请求编号，重试将核对同一请求。</p>
      <dl v-if="flow.execution || flow.rollbackResult" class="repair-facts">
        <div><dt>文件 / 固定版本</dt><dd>{{ receipt!.fileId }} / {{ receipt!.revisionId }}</dd></div>
        <div><dt>读取绑定 / 对象版本</dt><dd>{{ receipt!.bindingId }} / {{ receipt!.objectVersionId }}</dd></div>
      </dl>
      <el-button v-if="flow.execution && !flow.rollbackResult" type="danger" plain :icon="RefreshLeft"
        :disabled="busy" @click="rollbackCurrent">回滚本次绑定</el-button>
    </section>

    <section class="repair-section" aria-labelledby="repair-recovery-heading">
      <h2 id="repair-recovery-heading">按执行回执回滚</h2>
      <form class="repair-recovery" @submit.prevent="rollbackRecorded">
        <label for="recovery-project">项目编号
          <input id="recovery-project" v-model="recovery.project" inputmode="numeric" pattern="[1-9][0-9]*" required :disabled="busy" />
        </label>
        <label for="recovery-receipt">原执行请求编号
          <input id="recovery-receipt" v-model="recovery.execution" required :disabled="busy" autocomplete="off" spellcheck="false" />
        </label>
        <el-button native-type="submit" type="danger" plain :icon="RefreshLeft" :disabled="busy">核对并回滚</el-button>
      </form>
      <div v-if="recoveryFlow.rollbackResult" class="recovery-result" aria-live="polite">
        <p class="repair-warning">指定回执的旧绑定已恢复；不代表旧对象可读，也不改变上方其他执行回执。</p>
        <dl class="repair-facts">
          <div><dt>项目 / 原执行请求</dt><dd>{{ recoveryFlow.rollbackReference?.projectId }} / {{ recoveryFlow.rollbackReference?.executionRequestId }}</dd></div>
          <div><dt>文件 / 固定版本</dt><dd>{{ recoveryFlow.rollbackResult.fileId }} / {{ recoveryFlow.rollbackResult.revisionId }}</dd></div>
          <div><dt>读取绑定 / 对象版本</dt><dd>{{ recoveryFlow.rollbackResult.bindingId }} / {{ recoveryFlow.rollbackResult.objectVersionId }}</dd></div>
        </dl>
      </div>
    </section>
  </section>
  <el-result v-else icon="warning" title="无维护权限" />
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { onBeforeRouteLeave } from 'vue-router';
import { Check, RefreshLeft, View } from '@element-plus/icons-vue';
import { ElMessageBox } from 'element-plus';
import { ApiRequestError } from '@/app/http';
import { useAuthStore } from '@/stores/auth';
import { fileReadRepairApi } from '../api/fileReadRepair';
import { canUseReadRepair, ReadRepairWorkflow } from '../utils/fileReadRepairWorkflow';

const auth = useAuthStore();
const allowed = computed(() => canUseReadRepair(auth.currentUser?.systemRoleCodes));
const flow = reactive(new ReadRepairWorkflow(fileReadRepairApi));
const recoveryFlow = reactive(new ReadRepairWorkflow(fileReadRepairApi));
const form = reactive({project: '', file: '', object: ''});
const recovery = reactive({project: '', execution: ''});
const error = ref('');
const confirming = ref(false);
const now = ref(Date.now());
const busy = computed(() => confirming.value || flow.pending !== null || recoveryFlow.pending !== null);
const expired = computed(() => flow.preview ? !(Date.parse(flow.preview.expiresAt) > now.value) : false);
const receipt = computed(() => flow.rollbackResult ?? flow.execution);
let timer: ReturnType<typeof setInterval>;

function positive(value: string) {
  const number = Number(value);
  if (!/^[1-9][0-9]*$/.test(value) || !Number.isSafeInteger(number)) throw new Error('请填写有效的正整数编号');
  return number;
}
function date(value: string) { return new Date(value).toLocaleString('zh-CN', {hour12: false}); }
async function run(action: () => Promise<unknown>) {
  if (!allowed.value) return;
  error.value = '';
  try { await action(); }
  catch (failure) {
    error.value = failure instanceof ApiRequestError && failure.apiCode === 'READ_REPAIR_MAINTENANCE_DISABLED'
      ? '维护入口尚未启用，未执行修复。'
      : failure instanceof Error ? failure.message : '请求未完成，请核对执行回执。';
  }
}
async function confirm(message: string, title: string) {
  confirming.value = true;
  try {
    await ElMessageBox.confirm(message, title, {type: 'warning', confirmButtonText: '确认',
      cancelButtonText: '取消', closeOnClickModal: false});
    return true;
  } catch { return false; }
  finally { confirming.value = false; }
}
async function prepare() {
  await run(() => flow.prepare({projectId: positive(form.project), fileId: positive(form.file),
    targetObjectVersionId: positive(form.object)}));
}
async function execute() {
  if (busy.value || !flow.preview || !flow.target) return;
  if (await confirm(`项目 ${flow.target.projectId}，文件 ${flow.preview.fileId}，固定版本 ${flow.preview.revisionId}：将读取对象 ${flow.preview.oldObjectVersionId} 替换为 ${flow.preview.targetObjectVersionId}。旧绑定保留，已有票据将失效。`, '确认单文件修复')) {
    await run(() => flow.execute(true));
  }
}
async function rollback(project: number, execution: string, recoveryMode = false) {
  if (busy.value) return;
  if (await confirm(`项目 ${project}，执行请求 ${execution}：只恢复原绑定，不恢复旧对象可读性或已撤销票据。后续状态已变化时将拒绝回滚。`, '确认绑定回滚')) {
    await run(() => recoveryMode ? recoveryFlow.rollbackRecorded(project, execution, true)
      : flow.rollbackRecorded(project, execution, true));
  }
}
async function rollbackCurrent() {
  if (flow.target && flow.execution) await rollback(flow.target.projectId, flow.execution.requestId);
}
async function rollbackRecorded() {
  await run(async () => {
    const project = positive(recovery.project);
    const execution = recovery.execution.trim();
    const matchesCurrent = flow.target?.projectId === project && flow.executionRequestId === execution;
    await rollback(project, execution, !matchesCurrent);
  });
}
async function reset() {
  if (busy.value) return;
  if (flow.executionRequestId && !await confirm(`请保留原执行请求编号 ${flow.executionRequestId}。更换页面目标不会取消已提交的请求。`, '更换目标')) return;
  flow.reset(true);
  error.value = '';
}
watch(() => [form.project, form.file, form.object], () => {
  if (!busy.value && !flow.executionRequestId) { flow.reset(); error.value = ''; }
});
function beforeUnload(event: BeforeUnloadEvent) {
  if (flow.pending === 'execute' || flow.pending === 'rollback' || recoveryFlow.pending === 'rollback') {
    event.preventDefault(); event.returnValue = '';
  }
}
onBeforeRouteLeave(() => flow.pending !== 'execute' && flow.pending !== 'rollback' && recoveryFlow.pending !== 'rollback');
onMounted(() => { timer = setInterval(() => { now.value = Date.now(); }, 1000); window.addEventListener('beforeunload', beforeUnload); });
onUnmounted(() => { clearInterval(timer); window.removeEventListener('beforeunload', beforeUnload); });
</script>

<style scoped>
.read-repair-page { max-width: 1100px; margin: 0 auto; color: #202a32; }
.read-repair-page h1 { font-size: 24px; margin: 0; }
.read-repair-page h2 { font-size: 17px; margin: 0 0 18px; }
.repair-section { padding: 24px 0; border-top: 1px solid #dce2e7; }
.repair-target { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 18px; align-items: end; }
.repair-target label, .repair-recovery label { display: grid; gap: 8px; font-size: 14px; min-width: 0; }
.read-repair-page input { width: 100%; box-sizing: border-box; min-width: 0; height: 42px; padding: 8px 10px; border: 1px solid #aebbc6; border-radius: 4px; color: inherit; background: white; font: inherit; }
.read-repair-page input:focus-visible { outline: 2px solid #287b85; outline-offset: 2px; }
.read-repair-page input:disabled { background: #f0f3f5; }
.repair-actions { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; }
.repair-target .repair-actions { grid-column: 1 / -1; }
.repair-actions :deep(.el-button + .el-button) { margin-left: 0; }
.section-heading { display: flex; justify-content: space-between; gap: 12px; align-items: start; }
.repair-facts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px 28px; margin: 0 0 22px; }
.repair-facts div { min-width: 0; }
.repair-facts dt { color: #586674; font-size: 13px; margin-bottom: 5px; }
.repair-facts dd { margin: 0; font-size: 15px; overflow-wrap: anywhere; }
.fact-wide { grid-column: 1 / -1; }
.repair-error { padding: 12px; border-left: 3px solid #b42318; background: #fff1f0; color: #912018; overflow-wrap: anywhere; }
.repair-warning { color: #80510c; }
.repair-success { color: #177245; }
.repair-note { color: #9c2727; font-size: 14px; }
.receipt-id { display: flex; flex-wrap: wrap; gap: 10px; overflow-wrap: anywhere; }
.repair-recovery { display: grid; grid-template-columns: minmax(120px, 180px) minmax(0, 1fr) auto; gap: 16px; align-items: end; }
.recovery-result { padding-top: 16px; }
@media (max-width: 640px) {
  .read-repair-page { padding-bottom: calc(96px + env(safe-area-inset-bottom, 0px)); }
  .read-repair-page input, .read-repair-page :deep(.el-button) { min-height: 44px; }
  .repair-target, .repair-recovery, .repair-facts { grid-template-columns: minmax(0, 1fr); }
  .read-repair-page h1 { font-size: 20px; }
  .mvp-page__header { align-items: start; gap: 12px; flex-wrap: wrap; }
}
</style>
