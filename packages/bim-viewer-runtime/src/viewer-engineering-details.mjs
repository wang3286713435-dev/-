const IFC_CLASS_LABELS = Object.freeze({
  IFCWALL: '墙体',
  IFCWALLSTANDARDCASE: '标准墙体',
  IFCWALLELEMENTEDCASE: '复合墙体',
  IFCCURTAINWALL: '幕墙',
  IFCSLAB: '楼板',
  IFCSLABSTANDARDCASE: '标准楼板',
  IFCROOF: '屋面',
  IFCBEAM: '梁',
  IFCBEAMSTANDARDCASE: '标准梁',
  IFCCOLUMN: '柱',
  IFCCOLUMNSTANDARDCASE: '标准柱',
  IFCFOOTING: '基础/承台',
  IFCPILE: '桩基',
  IFCSTAIR: '楼梯',
  IFCSTAIRFLIGHT: '楼梯梯段',
  IFCRAMP: '坡道',
  IFCRAMPFLIGHT: '坡道段',
  IFCRAILING: '栏杆扶手',
  IFCDOOR: '门',
  IFCWINDOW: '窗',
  IFCPLATE: '板件',
  IFCMEMBER: '结构杆件',
  IFCCOVERING: '面层/保温',
  IFCSPACE: '建筑空间',
  IFCOPENINGELEMENT: '洞口',
  IFCREINFORCINGBAR: '钢筋',
  IFCREINFORCINGMESH: '钢筋网',
  IFCTENDON: '预应力筋',
  IFCFASTENER: '紧固件',
  IFCMECHANICALFASTENER: '机械连接件',
  IFCELEMENTASSEMBLY: '装配组件',
  IFCBUILDINGELEMENTPROXY: '通用构件',
  IFCSTRUCTURALCONNECTION: '结构节点',
  IFCPIPESEGMENT: '管道',
  IFCPIPE: '管道',
  IFCPIPEFITTING: '管件',
  IFCDUCTSEGMENT: '风管',
  IFCDUCT: '风管',
  IFCDUCTFITTING: '风管管件',
  IFCDUCTSILENCER: '消声器',
  IFCDAMPER: '风阀',
  IFCAIRTERMINAL: '风口',
  IFCCABLECARRIERSEGMENT: '桥架/线槽',
  IFCCABLECARRIER: '桥架/线槽',
  IFCCABLECARRIERFITTING: '桥架配件',
  IFCCABLESEGMENT: '电缆/导线',
  IFCCABLEFITTING: '电缆附件',
  IFCVALVE: '阀门',
  IFCPUMP: '水泵',
  IFCFAN: '风机',
  IFCAIRTOAIRHEATRECOVERY: '全热交换器',
  IFCCHILLER: '冷水机组',
  IFCBOILER: '锅炉',
  IFCCOIL: '盘管/换热器',
  IFCCOOLINGTOWER: '冷却塔',
  IFCHEATEXCHANGER: '换热器',
  IFCHUMIDIFIER: '加湿器',
  IFCTANK: '水箱/储罐',
  IFCFILTER: '过滤器',
  IFCUNITARYEQUIPMENT: '成套空调设备',
  IFCFLOWTERMINAL: '末端设备',
  IFCFLOWSTORAGEDEVICE: '储流设备',
  IFCFLOWTREATMENTDEVICE: '水/气处理设备',
  IFCFLOWMETER: '计量仪表',
  IFCFLOWCONTROLLER: '流控设备',
  IFCFLOWMOVINGDEVICE: '流体动力设备',
  IFCENERGYCONVERSIONDEVICE: '能量转换设备',
  IFCSANITARYTERMINAL: '卫生洁具',
  IFCWASTETERMINAL: '地漏/排水末端',
  IFCFIRESUPPRESSIONTERMINAL: '喷淋/消火栓末端',
  IFCLIGHTFIXTURE: '照明灯具',
  IFCELECTRICAPPLIANCE: '用电设备',
  IFCELECTRICDISTRIBUTIONBOARD: '配电箱/柜',
  IFCELECTRICFLOWSTORAGEDEVICE: '蓄电设备',
  IFCELECTRICGENERATOR: '发电机',
  IFCELECTRICMOTOR: '电动机',
  IFCTRANSFORMER: '变压器',
  IFCSWITCHINGDEVICE: '开关设备',
  IFCPROTECTIVEDEVICE: '保护电器',
  IFCJUNCTIONBOX: '接线盒',
  IFCOUTLET: '插座',
  IFCSENSOR: '传感器',
  IFCACTUATOR: '执行器',
  IFCALARM: '报警装置',
  IFCAUDIOVISUALAPPLIANCE: '音视频设备',
  IFCCOMMUNICATIONSAPPLIANCE: '通信设备',
  IFCBUILDING: '建筑单体',
  IFCBUILDINGSTOREY: '楼层',
  IFCSITE: '场地',
  IFCPROJECT: '工程项目',
});

const HIGHLIGHT_PROP_SPECS = Object.freeze([
  { key: 'system', label: '所属系统', names: ['系统分类', '系统名称', '系统缩写', '系统类型', 'systemclassification', 'systemname', 'systemabbreviation', 'systemtype'] },
  { key: 'level', label: '所在楼层', names: ['参照标高', '标高', '底部标高', '顶部标高', '楼层', 'level', 'referencelevel', 'baselevel', 'floor'] },
  { key: 'size', label: '规格尺寸', names: ['尺寸', '公称直径', '管径', '宽度', '高度', '厚度', '截面宽度', '截面高度', 'size', 'nominaldiameter', 'diameter', 'width', 'height', 'thickness'] },
  { key: 'elevation', label: '标高/偏移', names: ['中心高度', '底部高度', '顶部高度', '底部高程', '顶部高程', '偏移量', '立面偏移', 'offset', 'elevation', 'bottomelevation', 'topelevation', 'invertelevevation', 'middleelevation'] },
  { key: 'length', label: '长度', names: ['长度', '总长', 'length', 'nominal length', 'totallength'] },
  { key: 'area', label: '面积', names: ['面积', '净面积', '毛面积', '截面积', 'area', 'grossarea', 'netarea', 'crosssectionarea'] },
  { key: 'volume', label: '体积', names: ['体积', '净体积', '毛体积', 'volume', 'grossvolume', 'netvolume'] },
  { key: 'material', label: '材质构造', names: ['结构材质', '材质', '材料', '材质名称', 'material', 'structuralmaterial'] },
  { key: 'type', label: '族与类型', names: ['族与类型', '类型名称', '类型', '族', 'familyandtype', 'family', 'type', 'typename'] },
  { key: 'mark', label: '工程编号', names: ['标记', '设备编号', '构件编号', '管段编号', '风管编号', 'mark', 'tag', 'reference'] },
  { key: 'mepSpec', label: '暖通/水力参数', names: ['流量', '风量', '流速', '压力损失', '摩擦', '雷诺数', 'flow', 'airflow', 'velocity', 'pressuredrop'] },
  { key: 'insulation', label: '保温/内衬', names: ['绝热层厚度', '绝热层类型', '保温厚度', '内衬厚度', 'insulationthickness', 'insulationtype', 'liningthickness'] },
  { key: 'fire', label: '耐火/防护', names: ['耐火等级', '耐火极限', '防火等级', '防护等级', 'firerating', 'iprating'] },
]);

const HIGHLIGHT_PROP_LOOKUP = new Map();
for (const spec of HIGHLIGHT_PROP_SPECS) {
  for (const rawName of spec.names) {
    HIGHLIGHT_PROP_LOOKUP.set(normalizePropToken(rawName), spec);
  }
}

const GROUP_PRIORITY_RULES = Object.freeze([
  { priority: 1, defaultOpen: true, keywords: ['尺寸标注', '尺寸', 'dimension', 'basequantities', 'qto_', '几何', '数量'] },
  { priority: 2, defaultOpen: true, keywords: ['机械', '电气', '给排水', '管道', '暖通', '结构', '约束', '材质', '材料', '绝缘', '内衬', 'mechanical', 'electrical', 'plumbing', 'structural', 'constraints', 'material'] },
  { priority: 3, defaultOpen: false, keywords: ['标识数据', '标识', '文字', '施工', 'identity', 'construction', 'common'] },
  { priority: 5, defaultOpen: false, keywords: ['其他', '图形', '阶段化', 'cbims', 'other', 'graphics', 'phasing'] },
]);

function normalizePropToken(value) {
  return String(value ?? '')
    .trim()
    .toLowerCase()
    .replace(/[\s_:\-()（）/]+/g, '');
}

export function localizeIfcClass(ifcClass) {
  const raw = String(ifcClass ?? '').trim();
  if (!raw) return '未分类构件';
  const normalized = raw.toUpperCase();
  return IFC_CLASS_LABELS[normalized] ?? raw;
}

export function cleanComponentDisplayName(name, ifcClass = '') {
  const raw = String(name ?? '').trim();
  if (!raw) return { title: localizeIfcClass(ifcClass), elementId: null, rawTitle: '' };
  const revitSuffix = raw.match(/^(.*?):(\d{5,})$/);
  if (revitSuffix && revitSuffix[1].trim()) {
    return {
      title: revitSuffix[1].trim(),
      elementId: revitSuffix[2],
      rawTitle: raw,
    };
  }
  return { title: raw, elementId: null, rawTitle: raw };
}

export function formatNumericDisplay(rawValue) {
  const str = String(rawValue).trim();
  if (!/^[+-]?\d+(?:\.\d+)?$/.test(str)) return str;
  const num = Number(str);
  if (!Number.isFinite(num)) return str;
  if (Math.abs(num) >= 1000 && Number.isInteger(num)) return String(num);
  if (Number.isInteger(num)) return String(num);
  const rounded = Number(num.toFixed(Math.abs(num) < 10 ? 3 : 2));
  return String(rounded);
}

export function formatEngineeringValue(value, unit, { preserveMissingUnit = false } = {}) {
  if (value == null || value === '') return null;
  if (typeof value === 'boolean') return value ? '是' : '否';
  const raw = String(value).trim();
  if (!raw) return null;
  if (raw === '.T.' || raw === 'true' || raw === 'TRUE') return '是';
  if (raw === '.F.' || raw === 'false' || raw === 'FALSE') return '否';
  const formatted = formatNumericDisplay(raw);
  const cleanUnit = unit == null ? '' : String(unit).trim();
  if (cleanUnit) return `${formatted} ${cleanUnit}`;
  if (preserveMissingUnit) return `${formatted}（单位未提供）`;
  return formatted;
}

export function sortPropertyGroups(groups = []) {
  return [...groups]
    .map((group, index) => {
      const name = String(group?.name ?? '').trim();
      const token = normalizePropToken(name);
      let priority = 4;
      let defaultOpen = false;
      for (const rule of GROUP_PRIORITY_RULES) {
        if (rule.keywords.some((kw) => token.includes(normalizePropToken(kw)))) {
          priority = rule.priority;
          defaultOpen = rule.defaultOpen;
          break;
        }
      }
      const items = (group?.items ?? []).filter((item) => {
        if (!item) return false;
        const val = item.value;
        return val !== null && val !== undefined && String(val).trim() !== '';
      });
      return {
        name: name || '工程属性',
        items,
        priority,
        defaultOpen,
        originalIndex: index,
      };
    })
    .filter((entry) => entry.items.length > 0)
    .sort((a, b) => a.priority - b.priority || a.originalIndex - b.originalIndex);
}

export function extractEngineeringHighlights({ selected, detail, ancestors = [] } = {}) {
  const highlights = [];
  const seenKeys = new Set();
  const pushCard = (key, label, value, { wide = false } = {}) => {
    const cleanValue = String(value ?? '').trim();
    if (!cleanValue || seenKeys.has(key)) return;
    seenKeys.add(key);
    highlights.push({ key, label, value: cleanValue, wide });
  };

  if (selected?.systemNames?.length) {
    pushCard('system', '所属系统', selected.systemNames.join(' / '));
  }
  const storey = ancestors.find((node) => String(node?.ifcClass ?? '').toUpperCase() === 'IFCBUILDINGSTOREY');
  if (selected?.floorNames?.length) {
    pushCard('level', '所在楼层', selected.floorNames.join(' / '));
  } else if (storey?.name) {
    pushCard('level', '所在楼层', storey.name);
  }
  if (selected?.source?.modelName || selected?.source?.fileName) {
    pushCard('model', '专业模型', selected.source.modelName || selected.source.fileName);
  }

  for (const dim of detail?.dimensions ?? []) {
    const formatted = formatEngineeringValue(dim?.value, dim?.unit, { preserveMissingUnit: false });
    if (!formatted) continue;
    const dimName = String(dim?.name ?? '').trim();
    const token = normalizePropToken(dimName);
    const matched = HIGHLIGHT_PROP_LOOKUP.get(token);
    const key = matched ? matched.key : `dim:${token}`;
    const label = dimName || matched?.label || '尺寸';
    pushCard(key, label, formatted);
  }

  for (const group of detail?.groups ?? []) {
    for (const item of group?.items ?? []) {
      const token = normalizePropToken(item?.name);
      const spec = HIGHLIGHT_PROP_LOOKUP.get(token);
      if (!spec) continue;
      const formatted = formatEngineeringValue(item?.value, item?.unit);
      if (!formatted) continue;
      pushCard(spec.key, spec.label, formatted);
    }
  }

  return highlights.slice(0, 8);
}
