import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";

import {
  SingleThreadedFragmentsModel,
  type ItemData,
} from "@thatopen/fragments";

const require = createRequire(import.meta.url);

export interface ComponentIndexRecord {
  localId: number;
  sourceStableId: string;
  ifcClass: string;
}

export interface ComponentIndex {
  schemaVersion: "bim-lw-component-index/1";
  sourceSystem: "IFC_GLOBAL_ID";
  components: ComponentIndexRecord[];
}

export interface ComponentCoverage {
  complete: boolean;
  expectedGeometryComponents: number;
  mappedGeometryComponents: number;
}

export type JsonValue =
  | null
  | boolean
  | number
  | string
  | JsonValue[]
  | { [key: string]: JsonValue };

export interface ComponentProperties {
  localId: number;
  sourceStableId: string;
  attributes: Record<string, JsonValue>;
  propertySets: PropertySetRecord[];
}

export interface PropertyValueRecord {
  localId: number;
  name: string | null;
  value: JsonValue;
  attributes: Record<string, JsonValue>;
}

export interface PropertySetRecord {
  localId: number;
  name: string | null;
  attributes: Record<string, JsonValue>;
  properties: PropertyValueRecord[];
}

export interface PropertiesPackage {
  schemaVersion: "bim-lw-properties/1";
  records: ComponentProperties[];
}

export interface SpatialTreeNode {
  localId: number;
  sourceStableId: string | null;
  ifcClass: string;
  name: string | null;
  children: SpatialTreeNode[];
}

export interface SpatialTreeValidation {
  complete: true;
  nodeCount: number;
  maxDepth: number;
}

export interface SpatialTreeBudgets {
  maxDepth: number;
  maxNodes: number;
}

const DEFAULT_SPATIAL_TREE_BUDGETS: SpatialTreeBudgets = Object.freeze({
  maxDepth: 256,
  maxNodes: 1_000_000,
});

export function validateSpatialTree(
  spatialTree: readonly SpatialTreeNode[],
  budgets: SpatialTreeBudgets = DEFAULT_SPATIAL_TREE_BUDGETS,
): SpatialTreeValidation {
  if (spatialTree.length === 0) {
    throw new Error("spatial tree must not be empty");
  }
  const seenLocalIds = new Set<number>();
  const pending = spatialTree.map((node) => ({ node, depth: 1 }));
  let nodeCount = 0;
  let maxDepth = 0;
  while (pending.length > 0) {
    const current = pending.pop();
    if (!current) break;
    if (
      !Number.isSafeInteger(current.node.localId)
      || current.node.localId <= 0
      || typeof current.node.ifcClass !== "string"
      || current.node.ifcClass.trim().length === 0
      || (
        current.node.sourceStableId !== null
        && (
          typeof current.node.sourceStableId !== "string"
          || current.node.sourceStableId.trim().length === 0
        )
      )
      || (
        current.node.name !== null
        && typeof current.node.name !== "string"
      )
      || !Array.isArray(current.node.children)
    ) {
      throw new Error("invalid spatial tree node");
    }
    if (seenLocalIds.has(current.node.localId)) {
      throw new Error(
        `duplicate or cyclic spatial localId ${current.node.localId}`,
      );
    }
    seenLocalIds.add(current.node.localId);
    nodeCount += 1;
    maxDepth = Math.max(maxDepth, current.depth);
    if (nodeCount > budgets.maxNodes) {
      throw new Error("spatial tree exceeds its node budget");
    }
    if (current.depth > budgets.maxDepth) {
      throw new Error("spatial tree exceeds its depth budget");
    }
    for (const child of current.node.children) {
      pending.push({ node: child, depth: current.depth + 1 });
    }
  }
  return {
    complete: true,
    nodeCount,
    maxDepth,
  };
}

export interface ComponentRelation {
  type: string;
  fromLocalId: number;
  toLocalIds: number[];
}

export interface RelationsPackage {
  schemaVersion: "bim-lw-relations/1";
  spatialTree: SpatialTreeNode[];
  relations: ComponentRelation[];
}

export interface CoordinateReferenceStorey {
  globalId: string | null;
  name: string | null;
  elevationMeters: number | null;
}

export interface CoordinateReferenceBuilding {
  globalId: string | null;
  name: string | null;
  matrixMeters?: number[];
}

export interface ModelCoordinateReference {
  ifcSchema: string;
  unitMetersPerUnit: number | null;
  fragmentCoordinates?: number[];
  fragmentCoordinationMatrix?: number[];
  buildings: CoordinateReferenceBuilding[];
  storeys: CoordinateReferenceStorey[];
}

export interface ModelMetadata {
  schemaVersion: "bim-lw-model-metadata/1";
  ifcSchema: string;
  lengthUnit: string;
  componentCount: number;
  geometricComponentCount: number;
  triangleCount: number;
  bounds: {
    minimum: [number, number, number];
    maximum: [number, number, number];
  };
  coordinateReference?: ModelCoordinateReference;
}

export interface FragmentsInspection {
  componentIndex: ComponentIndex;
  componentCoverage: ComponentCoverage;
  properties: PropertiesPackage;
  relations: RelationsPackage;
  modelMetadata: ModelMetadata;
}

let ifcClassNames: ReadonlyMap<string, string> | undefined;

function canonicalIfcClass(category: string): string {
  if (!ifcClassNames) {
    const wasmPath = require.resolve("web-ifc/web-ifc-node.wasm");
    const schemaDeclarations = readFileSync(
      join(dirname(wasmPath), "ifc-schema.d.ts"),
      "utf8",
    );
    const names = new Map<string, string>();
    for (const match of schemaDeclarations.matchAll(/\bclass (Ifc[A-Za-z0-9]+)\b/g)) {
      const name = match[1];
      if (name) names.set(name.toUpperCase(), name);
    }
    ifcClassNames = names;
  }
  return ifcClassNames.get(category.toUpperCase()) ?? category;
}

function itemCategory(item: ItemData | undefined): string {
  const category = item?._category;
  if (
    !category
    || Array.isArray(category)
    || typeof category.value !== "string"
    || category.value.length === 0
  ) {
    throw new Error("pickable component is missing its IFC class");
  }
  return category.value;
}

function toJsonValue(value: unknown): JsonValue {
  if (
    value === null
    || typeof value === "string"
    || typeof value === "number"
    || typeof value === "boolean"
  ) {
    return value;
  }
  if (Array.isArray(value)) {
    return value.map(toJsonValue);
  }
  if (ArrayBuffer.isView(value)) {
    return Array.from(value as unknown as ArrayLike<number>);
  }
  if (value instanceof Map) {
    return Object.fromEntries(
      [...value.entries()].map(([key, entry]) => [
        String(key),
        toJsonValue(entry),
      ]),
    );
  }
  if (value instanceof Set) {
    return [...value].map(toJsonValue);
  }
  if (typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value).map(([key, entry]) => [key, toJsonValue(entry)]),
    );
  }
  return String(value);
}

function componentAttributes(item: ItemData | undefined): Record<string, JsonValue> {
  if (!item) return {};
  const attributes: Record<string, JsonValue> = {};
  for (const [name, rawAttribute] of Object.entries(item)) {
    if (name.startsWith("_") || Array.isArray(rawAttribute)) continue;
    const candidate = rawAttribute as { value?: unknown };
    if (!Object.hasOwn(candidate, "value")) continue;
    attributes[name] = toJsonValue(candidate.value);
  }
  return attributes;
}

function itemAttributeString(
  item: ItemData | undefined,
  name: string,
): string | null {
  const attribute = item?.[name];
  if (!attribute || Array.isArray(attribute)) return null;
  if (typeof attribute.value !== "string") return null;
  return attribute.value.trim().length === 0 ? null : attribute.value;
}

interface RawSpatialNode {
  localId?: number | null;
  category?: string | null;
  children?: RawSpatialNode[];
}

function normalizeSpatialTree(
  nodes: RawSpatialNode[],
  lookup: ReadonlyMap<number, {
    guid: string | null;
    category: string;
    name: string | null;
  }>,
  inheritedCategory: string | null = null,
): SpatialTreeNode[] {
  const result: SpatialTreeNode[] = [];
  const pending = [...nodes].reverse().map((node) => ({
    node,
    inheritedCategory,
    depth: 1,
    output: result,
  }));
  const seenNodes = new WeakSet<object>();
  let nodeCount = 0;
  while (pending.length > 0) {
    const current = pending.pop();
    if (!current) break;
    if (!current.node || typeof current.node !== "object") {
      throw new Error("invalid raw spatial tree node");
    }
    if (seenNodes.has(current.node)) {
      throw new Error("raw spatial tree contains a cycle");
    }
    seenNodes.add(current.node);
    nodeCount += 1;
    if (nodeCount > DEFAULT_SPATIAL_TREE_BUDGETS.maxNodes) {
      throw new Error("raw spatial tree exceeds its node budget");
    }
    if (current.depth > DEFAULT_SPATIAL_TREE_BUDGETS.maxDepth) {
      throw new Error("raw spatial tree exceeds its depth budget");
    }
    const category = current.node.category ?? current.inheritedCategory;
    const children = current.node.children ?? [];
    if (!Array.isArray(children)) {
      throw new Error("invalid raw spatial tree node");
    }

    let childOutput = current.output;
    if (typeof current.node.localId === "number") {
      const item = lookup.get(current.node.localId);
      if (!item) continue;
      const normalizedNode: SpatialTreeNode = {
        localId: current.node.localId,
        sourceStableId: item.guid,
        ifcClass: canonicalIfcClass(
          item.category || category || "IFCUNKNOWN",
        ),
        name: item.name,
        children: [],
      };
      current.output.push(normalizedNode);
      childOutput = normalizedNode.children;
    }
    for (let index = children.length - 1; index >= 0; index -= 1) {
      const child = children[index];
      if (child !== undefined) {
        pending.push({
          node: child,
          inheritedCategory: category,
          depth: current.depth + 1,
          output: childOutput,
        });
      }
    }
  }
  return result;
}

function relationType(name: string): string {
  return name
    .replace(/([a-z0-9])([A-Z])/g, "$1_$2")
    .replace(/[^A-Za-z0-9]+/g, "_")
    .toUpperCase();
}

function normalizedCoordinate(value: number): number {
  if (Math.abs(value) < 1e-12) return 0;
  return Number(value.toFixed(9));
}

function geometrySummary(
  model: SingleThreadedFragmentsModel,
  localIds: number[],
): Pick<ModelMetadata, "triangleCount" | "bounds"> {
  const minimum: [number, number, number] = [
    Number.POSITIVE_INFINITY,
    Number.POSITIVE_INFINITY,
    Number.POSITIVE_INFINITY,
  ];
  const maximum: [number, number, number] = [
    Number.NEGATIVE_INFINITY,
    Number.NEGATIVE_INFINITY,
    Number.NEGATIVE_INFINITY,
  ];
  let triangleCount = 0;

  for (const meshes of model.getItemsGeometry(localIds)) {
    for (const mesh of meshes) {
      const positions = mesh.positions;
      if (!positions || positions.length === 0) continue;
      triangleCount += mesh.indices
        ? Math.floor(mesh.indices.length / 3)
        : Math.floor(positions.length / 9);
      const matrix = mesh.transform.elements;
      for (let index = 0; index < positions.length; index += 3) {
        const x = positions[index] ?? 0;
        const y = positions[index + 1] ?? 0;
        const z = positions[index + 2] ?? 0;
        const worldX = matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12];
        const worldY = matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13];
        const worldZ = matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14];
        minimum[0] = Math.min(minimum[0], worldX);
        minimum[1] = Math.min(minimum[1], worldY);
        minimum[2] = Math.min(minimum[2], worldZ);
        maximum[0] = Math.max(maximum[0], worldX);
        maximum[1] = Math.max(maximum[1], worldY);
        maximum[2] = Math.max(maximum[2], worldZ);
      }
    }
  }

  if (
    triangleCount === 0
    || minimum.some((value) => !Number.isFinite(value))
    || maximum.some((value) => !Number.isFinite(value))
  ) {
    throw new Error("Fragments model contains no renderable surface geometry");
  }

  return {
    triangleCount,
    bounds: {
      minimum: minimum.map(normalizedCoordinate) as [number, number, number],
      maximum: maximum.map(normalizedCoordinate) as [number, number, number],
    },
  };
}

function lengthUnit(itemsData: readonly ItemData[]): string {
  for (const item of itemsData) {
    if (itemCategory(item) !== "IFCSIUNIT") continue;
    if (itemAttributeString(item, "UnitType") !== "LENGTHUNIT") continue;
    const prefix = itemAttributeString(item, "Prefix");
    const name = itemAttributeString(item, "Name");
    if (name) return prefix ? `${prefix}_${name}` : name;
  }
  return "UNKNOWN";
}

function propertySetsForComponent(
  localId: number,
  itemsData: ReadonlyMap<number, ItemData>,
  relations: ReadonlyMap<number, { data: Record<string, number[]> }>,
): PropertySetRecord[] {
  const setIds = relations.get(localId)?.data.IsDefinedBy ?? [];
  return [...new Set(setIds)].flatMap((setId) => {
    const setData = itemsData.get(setId);
    if (!setData || itemCategory(setData) !== "IFCPROPERTYSET") return [];
    const propertyIds = relations.get(setId)?.data.HasProperties ?? [];
    const properties = [...new Set(propertyIds)].flatMap((propertyId) => {
      const propertyData = itemsData.get(propertyId);
      if (!propertyData) return [];
      const attributes = componentAttributes(propertyData);
      return [{
        localId: propertyId,
        name: itemAttributeString(propertyData, "Name"),
        value: attributes.NominalValue ?? null,
        attributes,
      }];
    });
    return [{
      localId: setId,
      name: itemAttributeString(setData, "Name"),
      attributes: componentAttributes(setData),
      properties,
    }];
  });
}

export function inspectFragments(
  modelId: string,
  fragments: Uint8Array,
): FragmentsInspection {
  const model = new SingleThreadedFragmentsModel(modelId, fragments);
  try {
    const localIds = [...model.getItemsIdsWithGeometry()].sort((a, b) => a - b);
    const guids = model.getGuidsByLocalIds(localIds);
    const itemsData = model.getItemsData(localIds);
    const seenGlobalIds = new Set<string>();
    const components = localIds.map((localId, index) => {
      const sourceStableId = guids[index];
      if (!sourceStableId || sourceStableId.trim().length === 0) {
        throw new Error(
          `pickable component ${localId} is missing its IFC GlobalId`,
        );
      }
      if (seenGlobalIds.has(sourceStableId)) {
        throw new Error(`duplicate IFC GlobalId: ${sourceStableId}`);
      }
      seenGlobalIds.add(sourceStableId);
      return {
        localId,
        sourceStableId,
        ifcClass: canonicalIfcClass(itemCategory(itemsData[index])),
      };
    });
    if (components.length === 0) {
      throw new Error("Fragments model contains no pickable geometry");
    }

    const allLocalIds = model.getLocalIds();
    const allItemsData = model.getItemsData(allLocalIds);
    const allGuids = model.getGuidsByLocalIds(allLocalIds);
    const itemLookup = new Map(
      allLocalIds.map((localId, index) => {
        const item = allItemsData[index];
        return [
          localId,
          {
            guid: allGuids[index] ?? null,
            category: itemCategory(item),
            name: itemAttributeString(item, "Name"),
          },
        ] as const;
      }),
    );
    const allItemsLookup = new Map(
      allLocalIds.map((localId, index) => [
        localId,
        allItemsData[index] as ItemData,
      ]),
    );
    const rawRelations = model.getRelations() as Map<
      number,
      { data: Record<string, number[]> }
    >;
    const properties: PropertiesPackage = {
      schemaVersion: "bim-lw-properties/1",
      records: components.map((component, index) => ({
        localId: component.localId,
        sourceStableId: component.sourceStableId,
        attributes: componentAttributes(itemsData[index]),
        propertySets: propertySetsForComponent(
          component.localId,
          allItemsLookup,
          rawRelations,
        ),
      })),
    };
    const validLocalIds = new Set(localIds);
    const relations: ComponentRelation[] = [];
    for (const [fromLocalId, rawRelation] of rawRelations) {
      if (!validLocalIds.has(fromLocalId)) continue;
      const data = rawRelation.data as Record<string, number[]>;
      for (const [name, targets] of Object.entries(data)) {
        const toLocalIds = [...new Set(targets)]
          .filter((target) => validLocalIds.has(target))
          .sort((a, b) => a - b);
        if (toLocalIds.length === 0) continue;
        relations.push({
          type: relationType(name),
          fromLocalId,
          toLocalIds,
        });
      }
    }
    relations.sort(
      (left, right) =>
        left.fromLocalId - right.fromLocalId
        || left.type.localeCompare(right.type),
    );
    const spatialRoot = model.getSpatialStructure() as RawSpatialNode;
    const spatialTree = normalizeSpatialTree([spatialRoot], itemLookup);
    const geometry = geometrySummary(model, localIds);
    const metadata = model.getMetadata<{ schema?: string }>();
    const detectedUnit = lengthUnit(allItemsData);
    const ifcSchema = metadata.schema ?? "UNKNOWN";
    const coordinateReference = extractCoordinateReference(
      model,
      ifcSchema,
      detectedUnit,
      spatialTree,
      allItemsLookup,
    );

    return {
      componentIndex: {
        schemaVersion: "bim-lw-component-index/1",
        sourceSystem: "IFC_GLOBAL_ID",
        components,
      },
      componentCoverage: {
        complete: components.length === localIds.length,
        expectedGeometryComponents: localIds.length,
        mappedGeometryComponents: components.length,
      },
      properties,
      relations: {
        schemaVersion: "bim-lw-relations/1",
        spatialTree,
        relations,
      },
      modelMetadata: {
        schemaVersion: "bim-lw-model-metadata/1",
        ifcSchema,
        lengthUnit: detectedUnit,
        componentCount: components.length,
        geometricComponentCount: localIds.length,
        triangleCount: geometry.triangleCount,
        bounds: geometry.bounds,
        coordinateReference,
      },
    };
  } finally {
    model.dispose();
  }
}

function unitMetersPerUnit(unitName: string): number | null {
  switch (unitName.trim().toUpperCase()) {
    case "METRE":
    case "METER":
    case "M":
      return 1.0;
    case "MILLIMETRE":
    case "MILLIMETER":
    case "MM":
      return 0.001;
    case "CENTIMETRE":
    case "CENTIMETER":
    case "CM":
      return 0.01;
    case "FOOT":
    case "FT":
      return 0.3048;
    case "INCH":
    case "IN":
      return 0.0254;
    default:
      return null;
  }
}

function numericAttribute(data: ItemData | undefined, key: string): number | null {
  if (!data) return null;
  const entry = data[key];
  const raw = entry && typeof entry === "object" && "value" in entry ? entry.value : entry;
  return typeof raw === "number" && Number.isFinite(raw) ? raw : null;
}

function extractCoordinateReference(
  model: SingleThreadedFragmentsModel,
  ifcSchema: string,
  detectedLengthUnit: string,
  spatialTree: readonly SpatialTreeNode[],
  allItemsLookup: ReadonlyMap<number, ItemData>,
): ModelCoordinateReference {
  const unitFactor = unitMetersPerUnit(detectedLengthUnit);
  const buildings: CoordinateReferenceBuilding[] = [];
  const storeys: CoordinateReferenceStorey[] = [];
  const stack: SpatialTreeNode[] = [...spatialTree];
  while (stack.length > 0) {
    const node = stack.pop();
    if (!node) continue;
    const item = allItemsLookup.get(node.localId);
    if (node.ifcClass === "IfcBuilding") {
      buildings.push({
        globalId: node.sourceStableId,
        name: node.name,
      });
    } else if (node.ifcClass === "IfcBuildingStorey") {
      const rawElev = numericAttribute(item, "Elevation");
      const elevationMeters =
        rawElev !== null && unitFactor !== null ? rawElev * unitFactor : rawElev;
      storeys.push({
        globalId: node.sourceStableId,
        name: node.name,
        elevationMeters,
      });
    }
    for (const child of node.children) {
      stack.push(child);
    }
  }
  storeys.sort((a, b) => (a.elevationMeters ?? 0) - (b.elevationMeters ?? 0));
  let fragmentCoordinates: number[] | undefined;
  let fragmentCoordinationMatrix: number[] | undefined;
  try {
    const coords = (model as unknown as { getCoordinates?: () => unknown }).getCoordinates?.();
    if (Array.isArray(coords) || ArrayBuffer.isView(coords)) {
      const arr = Array.from(coords as ArrayLike<number>).map(Number);
      if (arr.length >= 3 && arr.every(Number.isFinite)) {
        fragmentCoordinates = arr;
      }
    }
  } catch {
    // Optional metadata extraction never breaks inspection.
  }
  try {
    const matrix = (model as unknown as { getCoordinationMatrix?: () => { elements?: ArrayLike<number> } })
      .getCoordinationMatrix?.();
    if (matrix?.elements) {
      const arr = Array.from(matrix.elements).map(Number);
      if (arr.length === 16 && arr.every(Number.isFinite)) {
        fragmentCoordinationMatrix = arr;
      }
    }
  } catch {
    // Optional metadata extraction never breaks inspection.
  }
  return {
    ifcSchema,
    unitMetersPerUnit: unitFactor,
    ...(fragmentCoordinates ? { fragmentCoordinates } : {}),
    ...(fragmentCoordinationMatrix ? { fragmentCoordinationMatrix } : {}),
    buildings,
    storeys,
  };
}
