import test from 'node:test';
import assert from 'node:assert/strict';
import {
  cleanComponentDisplayName,
  extractEngineeringHighlights,
  formatEngineeringValue,
  localizeIfcClass,
  sortPropertyGroups,
} from '../src/viewer-engineering-details.mjs';

test('localizeIfcClass translates common architecture, structural, and MEP IFC classes', () => {
  assert.equal(localizeIfcClass('IFCDUCTSEGMENT'), '风管');
  assert.equal(localizeIfcClass('IfcPipeSegment'), '管道');
  assert.equal(localizeIfcClass('IFCBEAM'), '梁');
  assert.equal(localizeIfcClass('IFCFOOTING'), '基础/承台');
  assert.equal(localizeIfcClass('IFCCUSTOMEXOTIC'), 'IFCCUSTOMEXOTIC');
  assert.equal(localizeIfcClass(''), '未分类构件');
});

test('cleanComponentDisplayName strips trailing Revit element IDs while keeping raw title', () => {
  assert.deepEqual(cleanComponentDisplayName('矩形风管:600x400:2894123', 'IFCDUCTSEGMENT'), {
    title: '矩形风管:600x400',
    elementId: '2894123',
    rawTitle: '矩形风管:600x400:2894123',
  });
  assert.deepEqual(cleanComponentDisplayName('', 'IFCPIPESEGMENT'), {
    title: '管道',
    elementId: null,
    rawTitle: '',
  });
});

test('formatEngineeringValue cleans floating noise and respects missing unit option', () => {
  assert.equal(formatEngineeringValue('12.50000', 'm'), '12.5 m');
  assert.equal(formatEngineeringValue('600.000', 'mm'), '600 mm');
  assert.equal(formatEngineeringValue('1.23456', 'm²'), '1.235 m²');
  assert.equal(formatEngineeringValue('12', null, { preserveMissingUnit: true }), '12（单位未提供）');
  assert.equal(formatEngineeringValue(true), '是');
  assert.equal(formatEngineeringValue('.F.'), '否');
  assert.equal(formatEngineeringValue(''), null);
});

test('extractEngineeringHighlights prioritizes system, floor, model, dimensions, material, and MEP specs', () => {
  const highlights = extractEngineeringHighlights({
    selected: {
      systemNames: ['空调送风系统'],
      floorNames: ['一层 +0.000'],
      source: { modelName: '机电专业 (MEP)' },
    },
    detail: {
      dimensions: [
        { name: '尺寸', value: '600x400', unit: null },
        { name: '长度', value: '4.500', unit: 'm' },
      ],
      groups: [
        {
          name: '其他',
          items: [{ name: '内部编码', value: '999', unit: null }],
        },
        {
          name: '机械',
          items: [
            { name: '流量', value: '3200.00', unit: 'm³/h' },
            { name: '结构材质', value: '镀锌钢板', unit: null },
          ],
        },
      ],
    },
  });
  assert.deepEqual(
    highlights.map((item) => [item.label, item.value]),
    [
      ['所属系统', '空调送风系统'],
      ['所在楼层', '一层 +0.000'],
      ['专业模型', '机电专业 (MEP)'],
      ['尺寸', '600x400'],
      ['长度', '4.5 m'],
      ['暖通/水力参数', '3200 m³/h'],
      ['材质构造', '镀锌钢板'],
    ],
  );
});

test('sortPropertyGroups orders engineering groups before noisy groups and filters empty groups', () => {
  const sorted = sortPropertyGroups([
    { name: '其他', items: [{ name: '杂项', value: 'A' }] },
    { name: '空分组', items: [{ name: '空白', value: '' }, { name: '无值', value: null }] },
    { name: '标识数据', items: [{ name: '标记', value: 'D-01' }] },
    { name: '尺寸标注', items: [{ name: '宽度', value: 600, unit: 'mm' }] },
    { name: '机械', items: [{ name: '风量', value: 1200, unit: 'm³/h' }] },
  ]);
  assert.deepEqual(
    sorted.map((g) => [g.name, g.defaultOpen]),
    [
      ['尺寸标注', true],
      ['机械', true],
      ['标识数据', false],
      ['其他', false],
    ],
  );
});
