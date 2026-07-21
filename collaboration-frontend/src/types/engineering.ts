export type CollaborationEngineeringNode = {
  id: number;
  parentId: number | null;
  code: string;
  name: string;
  pathLabel: string;
  children: CollaborationEngineeringNode[];
};
