import { connectViewerFrame, type ViewerBootstrap, type ViewerBootstrapBase,
  type ViewerModelSource, type ViewerRuntimeConnection, type ViewerSourceGeometryUnit } from '@zhuoyu/bim-viewer-runtime/bootstrap-channel';

const primary: ViewerBootstrapBase & Readonly<{fragmentSizeBytes: number}> = {
  surface: 'collaboration', projectId: '505', modelId: '74', revisionId: '73341',
  fragmentSizeBytes: 456, session: 'bimsession_reference', fragment: `bimart_${'a'.repeat(64)}`,
  componentIndex: `bimart_${'b'.repeat(64)}`, relations: `bimart_${'c'.repeat(64)}`,
  allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'],
};
const geometryUnit: ViewerSourceGeometryUnit = {
  evidence: 'CONVERTER_GEOMETRY_FRAME', symbol: 'm', metersPerUnit: 1, fragmentSha256: 'a'.repeat(64),
};
const reference: ViewerModelSource = {
  key: 'A', name: '建筑', discipline: 'A', fileName: 'architecture.ifc', geometryUnit, bootstrap: primary,
};
const source: ViewerModelSource = {
  key: 'S', name: '结构', discipline: 'S', fileName: 'structure.ifc',
  bootstrap: { ...primary, modelId: '75', revisionId: '73342', session: 'bimsession_structure', allowedActions: ['VIEW_MODEL'] },
};
const payload: ViewerBootstrap = { ...primary, modelSources: [reference, source] };

void connectViewerFrame({ targetWindow: window, targetOrigin: 'https://viewer.example', payload });
void connectViewerFrame({ targetWindow: window, targetOrigin: 'https://viewer.example', payload: primary });
function inspect(connection: ViewerRuntimeConnection): readonly string[] {
  return connection.payload.modelSources?.map(member => member.bootstrap.session) ?? [connection.payload.session];
}
void inspect;

// @ts-expect-error Model membership is immutable.
payload.modelSources!.push(reference);
// @ts-expect-error Source capability fields are immutable.
source.bootstrap.session = 'bimsession_replaced';
// @ts-expect-error Geometry facts are immutable.
geometryUnit.metersPerUnit = 1000;
// @ts-expect-error A federated payload cannot recursively be a member, even through a variable.
const nested: ViewerModelSource = { ...source, bootstrap: payload };
// @ts-expect-error IFC source units cannot stand in for the converted geometry frame.
const wrongFrame: ViewerSourceGeometryUnit = { ...geometryUnit, evidence: 'IFC_PROJECT_UNIT' };
void nested; void wrongFrame;

const legacy: ViewerBootstrapBase = { ...primary, fragmentSizeBytes: undefined };
void connectViewerFrame({ targetWindow: window, targetOrigin: 'https://viewer.example', payload: legacy });
// @ts-expect-error A multi-model member must include its exact catalog length even when legacy callers do not.
const missingMemberLength: ViewerModelSource = { ...source, bootstrap: legacy };
const lengths: readonly number[] = payload.modelSources!.map(member => member.bootstrap.fragmentSizeBytes);
void lengths; void missingMemberLength;

const { componentIndex: _componentIndex, relations: _relations, allowedActions: _allowedActions, ...geometryFields } = primary;
const geometryOnly: ViewerBootstrapBase = { ...geometryFields, allowedActions: ['VIEW_MODEL'] };
void connectViewerFrame({ targetWindow: window, targetOrigin: 'https://viewer.example', payload: geometryOnly });
// @ts-expect-error Directory handles must be supplied together.
const partialDirectory: ViewerBootstrapBase = { ...geometryFields, allowedActions: ['VIEW_MODEL'], componentIndex: `bimart_${'b'.repeat(64)}` };
// @ts-expect-error A legacy payload without an explicit grant still needs both directory handles.
const missingLegacyDirectory: ViewerBootstrapBase = geometryFields;
// @ts-expect-error A list grant requires both directory handles.
const missingGrantedDirectory: ViewerBootstrapBase = { ...geometryFields, allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'] };
void partialDirectory; void missingLegacyDirectory; void missingGrantedDirectory;
