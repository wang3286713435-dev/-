import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createProjectContractStageDrafts,
  projectContractDraftSummary,
  validateProjectContractDraft
} from './projectContract.ts';

test('creates six ordered blank stages when no contract ledger exists', () => {
  const stages = createProjectContractStageDrafts([]);

  assert.equal(stages.length, 6);
  assert.deepEqual(stages.map((stage) => stage.stageNo), [1, 2, 3, 4, 5, 6]);
  assert.deepEqual(stages.map((stage) => stage.stageName), [
    '合同签订款',
    '项目启动款',
    '方案成果款',
    '阶段成果款',
    '交付验收款',
    '尾款'
  ]);
  assert.ok(stages.every((stage) => stage.plannedPercent === 0 && stage.receivedPercent === 0));
});

test('normalizes existing stages and derives draft money without persisting it', () => {
  const stages = createProjectContractStageDrafts([
    { stageNo: 2, stageName: '设计完成', plannedPercent: 30, receivedPercent: 10 },
    { stageNo: 1, stageName: '合同签订', plannedPercent: 20, receivedPercent: 20 },
    { stageNo: 4, stageName: '施工配合', plannedPercent: 20, receivedPercent: 0 },
    { stageNo: 3, stageName: '成果交付', plannedPercent: 20, receivedPercent: 0 },
    { stageNo: 6, stageName: '质保结束', plannedPercent: 5, receivedPercent: 0 },
    { stageNo: 5, stageName: '竣工验收', plannedPercent: 5, receivedPercent: 0 }
  ]);

  assert.equal(stages[0]?.stageName, '合同签订');
  assert.deepEqual(projectContractDraftSummary(1_000_000, stages), {
    plannedPercentTotal: 100,
    receivedPercentTotal: 30,
    receivedAmount: 300_000,
    outstandingAmount: 700_000
  });
});

test('rejects incomplete allocations and received percentages above the planned stage', () => {
  const stages = createProjectContractStageDrafts([]);
  stages[0]!.plannedPercent = 60;
  stages[0]!.receivedPercent = 61;
  stages[1]!.plannedPercent = 30;

  const result = validateProjectContractDraft({
    projectName: '测试项目',
    contractAmount: 1_000_000,
    stages
  });

  assert.equal(result.valid, false);
  assert.equal(result.plannedPercentTotal, 90);
  assert.deepEqual(result.errors, [
    '六阶段应收比例合计必须为 100%',
    '合同签订款的已回比例不能超过应收比例'
  ]);
});

test('accepts a complete six-stage allocation with zero initial receipts', () => {
  const stages = createProjectContractStageDrafts([]);
  for (const stage of stages) {
    stage.plannedPercent = stage.stageNo === 6 ? 15 : 17;
  }

  const result = validateProjectContractDraft({
    projectName: '测试项目',
    contractAmount: 1_000_000,
    stages
  });

  assert.equal(result.valid, true);
  assert.equal(result.plannedPercentTotal, 100);
  assert.deepEqual(result.errors, []);
});
