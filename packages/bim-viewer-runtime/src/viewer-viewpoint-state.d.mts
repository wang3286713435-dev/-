export type ViewpointPoint = readonly [number, number, number];
export type ViewpointPlacement = readonly [number,number,number,number,number,number,number,number,number,number,number,number,number,number,number,number];
export type ViewpointSourceIdentity = Readonly<{modelId:string;revisionId:string}>;
export type ViewpointSourceBinding = ViewpointSourceIdentity & Readonly<{
 fragmentSha256:string;placement:ViewpointPlacement;geometryScale:number|null;
}>;
export type ViewpointBinding = Readonly<{projectId:string;sources:readonly ViewpointSourceBinding[]}>;
export type ViewpointComponentReference = ViewpointSourceIdentity & Readonly<{sourceStableId:string}>;
export type ViewpointPaletteGroup = 'DUCT'|'PIPE'|'ELECTRICAL'|'EQUIPMENT'|'ARCHITECTURE'|'STRUCTURE'|'COVERING'|'PROXY'|'OTHER';
export type ViewpointAppearance = Readonly<{
 palette:Readonly<Record<ViewpointPaletteGroup,string>>;
 selectionColor:string;opacity:number;categoryOpacity:Readonly<Record<ViewpointPaletteGroup,number>>;
 selectionOpacity:number;paletteVersion:3;
}>;
export type ViewpointFloorSource = ViewpointSourceIdentity & Readonly<{buildingGuid:string;storeyGuid:string}>;
export type ViewpointFloorBinding = Readonly<{kind:'all'|'unassigned'}>|Readonly<{kind:'storey';sources:readonly ViewpointFloorSource[]}>;
export type ViewpointSection =
 | Readonly<{kind:'plane';axis:'X'|'Y'|'Z';position:ViewpointPoint;normal:ViewpointPoint;flipped:boolean;helpersVisible:boolean}>
 | Readonly<{kind:'box';bounds:Readonly<{min:ViewpointPoint;max:ViewpointPoint}>;helpersVisible:boolean}>
 | Readonly<{kind:'line';start:ViewpointPoint;end:ViewpointPoint;normal:ViewpointPoint;flipped:boolean;helpersVisible:boolean}>;
export type ViewpointVisibilityTool =
 | Readonly<{kind:'hide';scope:'component'|'similar';targets:readonly ViewpointComponentReference[]}>
 | Readonly<{kind:'isolate';scope:'component';targets:readonly [ViewpointComponentReference]}>;
export type ViewpointSnapshot = Readonly<{
 schemaVersion:'bim-viewer-viewpoint/1';binding:ViewpointBinding;
 camera:Readonly<{position:ViewpointPoint;target:ViewpointPoint;up:ViewpointPoint;fov:number;zoom:number}>;
 appearance:ViewpointAppearance;
 visibility:Readonly<{
  models:readonly (ViewpointSourceIdentity & Readonly<{visible:boolean}>)[];
  manualHidden:readonly ViewpointComponentReference[];tools:readonly ViewpointVisibilityTool[];
 }>;
 floor:ViewpointFloorBinding;sections:readonly ViewpointSection[];
 /** Active measurement objects, lines and values are intentionally not serialized. */
 measurements?:never;
}>;
export const VIEWPOINT_SCHEMA_VERSION:'bim-viewer-viewpoint/1';
export const VIEWPOINT_LIMITS:Readonly<{sources:128;componentReferences:100000;tools:102;planes:24;jsonBytes:16777216}>;
/** Strict validation, canonical source/reference order, owned copies and deep freezing. */
export function validateViewpointSnapshot(value:unknown):ViewpointSnapshot;
export const createViewpointSnapshot:typeof validateViewpointSnapshot;
export function validateViewpointBinding(value:unknown):ViewpointBinding;
export function validateViewpointSections(value:unknown):readonly ViewpointSection[];
/** Throws VIEWPOINT_BINDING_MISMATCH before any live restoration is attempted. */
export function assertViewpointBinding(snapshot:Pick<ViewpointSnapshot,'binding'>,currentBinding:unknown):true;
export type ViewpointFloorData = Readonly<{floorOptions?:readonly Readonly<{
 id:string;spatialIdentity?:Readonly<{buildingGuid:string|null;storeyGuid:string|null;source:string}>;
 sourceFloors?:readonly Readonly<{modelKey:string;spatialIdentity?:Readonly<{buildingGuid:string|null;storeyGuid:string|null;source:string}>}>[];
}>[]}>;
export type ViewpointSourceResolver=(modelKey:string|undefined)=>ViewpointSourceIdentity|null|undefined;
export function captureFloorBinding(floorId:string,data:ViewpointFloorData,resolveModelBinding:ViewpointSourceResolver):ViewpointFloorBinding;
export function resolveFloorId(savedBinding:unknown,data:ViewpointFloorData,resolveModelBinding:ViewpointSourceResolver):string;
