export const DEFAULT_PROJECT_CONTRACT_STAGE_NAMES = [
  '合同签订款',
  '项目启动款',
  '方案成果款',
  '阶段成果款',
  '交付验收款',
  '尾款'
] as const;

export interface ProjectContractStageDraft {
  stageNo: number;
  stageName: string;
  plannedPercent: number;
  receivedPercent: number;
}

interface ProjectContractStageSource {
  stageNo: number;
  stageName: string;
  plannedPercent: number | null | undefined;
  receivedPercent: number | null | undefined;
}

export interface ProjectContractDraftValidation {
  valid: boolean;
  plannedPercentTotal: number;
  errors: string[];
}

export interface ProjectContractDraftSummary {
  plannedPercentTotal: number;
  receivedPercentTotal: number;
  receivedAmount: number;
  outstandingAmount: number;
}

export function createProjectContractStageDrafts(
  source: readonly ProjectContractStageSource[] | null | undefined
): ProjectContractStageDraft[] {
  const byStageNo = new Map((source ?? []).map((stage) => [stage.stageNo, stage]));
  return DEFAULT_PROJECT_CONTRACT_STAGE_NAMES.map((defaultName, index) => {
    const stageNo = index + 1;
    const stage = byStageNo.get(stageNo);
    return {
      stageNo,
      stageName: stage?.stageName?.trim() || defaultName,
      plannedPercent: finiteNumber(stage?.plannedPercent),
      receivedPercent: finiteNumber(stage?.receivedPercent)
    };
  });
}

export function projectContractDraftSummary(
  contractAmount: number | null | undefined,
  stages: readonly ProjectContractStageDraft[]
): ProjectContractDraftSummary {
  const amount = Math.max(0, finiteNumber(contractAmount));
  const plannedPercentTotal = roundedPercent(sumBy(stages, (stage) => stage.plannedPercent));
  const receivedPercentTotal = roundedPercent(sumBy(stages, (stage) => stage.receivedPercent));
  const receivedAmount = roundedMoney(amount * receivedPercentTotal / 100);
  return {
    plannedPercentTotal,
    receivedPercentTotal,
    receivedAmount,
    outstandingAmount: roundedMoney(Math.max(0, amount - receivedAmount))
  };
}

export function validateProjectContractDraft(input: {
  projectName: string;
  contractAmount: number | null | undefined;
  stages: readonly ProjectContractStageDraft[];
}): ProjectContractDraftValidation {
  const errors: string[] = [];
  const projectName = input.projectName.trim();
  const contractAmount = finiteNumber(input.contractAmount);
  const plannedPercentTotal = roundedPercent(sumBy(input.stages, (stage) => stage.plannedPercent));

  if (!projectName) errors.push('项目名称不能为空');
  if (contractAmount <= 0) errors.push('合同总额必须大于 0');
  if (input.stages.length !== 6) {
    errors.push('合同回款必须包含六个阶段');
  } else if (plannedPercentTotal !== 100) {
    errors.push('六阶段应收比例合计必须为 100%');
  }

  for (const [index, stage] of input.stages.entries()) {
    const stageLabel = stage.stageName.trim() || DEFAULT_PROJECT_CONTRACT_STAGE_NAMES[index] || `第 ${stage.stageNo} 阶段`;
    if (!stage.stageName.trim()) errors.push(`${stageLabel}名称不能为空`);
    if (!validPercent(stage.plannedPercent) || !validPercent(stage.receivedPercent)) {
      errors.push(`${stageLabel}的比例必须在 0% 至 100% 之间`);
      continue;
    }
    if (stage.receivedPercent > stage.plannedPercent) {
      errors.push(`${stageLabel}的已回比例不能超过应收比例`);
    }
  }

  return { valid: errors.length === 0, plannedPercentTotal, errors };
}

function finiteNumber(value: number | null | undefined) {
  const normalized = Number(value ?? 0);
  return Number.isFinite(normalized) ? normalized : 0;
}

function validPercent(value: number) {
  return Number.isFinite(value) && value >= 0 && value <= 100;
}

function sumBy<T>(items: readonly T[], selector: (item: T) => number) {
  return items.reduce((total, item) => total + finiteNumber(selector(item)), 0);
}

function roundedPercent(value: number) {
  return Math.round((value + Number.EPSILON) * 100) / 100;
}

function roundedMoney(value: number) {
  return Math.round((value + Number.EPSILON) * 100) / 100;
}
