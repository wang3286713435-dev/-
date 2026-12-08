import type {
  CollaborationProjectMemberDirectoryEntry,
  DirectConversationState
} from '@zhuoyu/platform-contracts';

export type { DirectConversationState };

export type ApiResponse<T> = {
  code: string;
  message: string;
  data: T;
  traceId: string;
  timestamp: string;
};

export type CollaborationAccountType = 'COMPANY' | 'COLLAB_EXTERNAL';

export type PasswordLoginRequest = {
  loginName: string;
  password: string;
};

export type CollaborationLoginSession = {
  userId: number;
  displayName: string;
  accountType: CollaborationAccountType;
  expiresAt: string;
};

export type CollaborationCsrfToken = {
  csrfToken: string;
  expiresAt: string;
};

export type CollaborationCsrfGrant = {
  csrfToken: string;
  csrfExpiresAt: string;
};

export type CollaborationLoginSessionWire = CollaborationLoginSession & CollaborationCsrfGrant;

export type WebInvitationPreview = {
  projectId: number;
  projectName: string;
  inviteeName: string;
  phoneMasked: string;
  unitName?: string;
  roleName: string;
  expiresAt: string;
};

export type WebInvitationActivationRequest = {
  activationId: string;
  phoneNumber: string;
  displayName: string;
  password: string;
};

export type WebInvitationActivationResult = {
  userId: number;
  projectId: number;
  projectName: string;
  accountType: 'COLLAB_EXTERNAL';
};

export type CollaborationProjectSummary = {
  projectId: number;
  projectCode?: string;
  projectType?: string;
  projectName: string;
  roleNames: string[];
};

export type ProjectReadyModel = {
  jobId: number;
  fileName?: string;
};

export type CollaborationProjectContext = {
  projectId: number;
  projectCode?: string;
  projectName: string;
  roleCode?: string;
  roleName?: string;
  permissions?: string[];
  defaultViewerJobId?: number;
  readyModels?: ProjectReadyModel[];
  expiresAt: string;
  archived?: boolean;
  readOnly?: boolean;
};

export type ActiveCollaborationWorkspace = {
  projectId: number;
  projectName: string;
  roleCode: string;
  roleName: string;
  targetPath: string;
  expiresAt: string;
};

export type CollaborationProjectSession = ActiveCollaborationWorkspace;
export type CollaborationProjectSessionInput = CollaborationProjectSession;
export type CollaborationLaunchExchangeSession = ActiveCollaborationWorkspace & CollaborationCsrfGrant;

export type ViewerSessionBootstrap = {
  handle: string;
  jobId: number;
  fileName?: string;
  modelAccessAddress: string;
  engineStaticBase: string;
  viewerTicket?: string;
  expiresAt: string;
};

/** Deferred WeChat mini-program invitation contract retained for the G0 Viewer. */
export type ProjectInvitationResult = {
  invitationToken: string;
  expiresAt: string;
  entryPath: string;
};

export type CollaborationMemberType = 'INTERNAL' | 'EXTERNAL';
export type CollaborationMemberStatus = 'ACTIVE' | 'DISABLED';

export type CollaborationProjectMember = Omit<
  CollaborationProjectMemberDirectoryEntry,
  'memberType' | 'status'
> & {
  memberType: CollaborationMemberType;
  status: CollaborationMemberStatus;
};

export type UpdateProjectMemberUnitRequest = {
  unitId: number | null;
};

export type ReplaceProjectMemberRolesRequest = {
  roleIds: number[];
  changeReason: string;
};

export type CollaborationChangeReasonRequest = {
  changeReason: string;
};

export type CollaborationDataScope = 'SELF' | 'UNIT' | 'DISCIPLINE' | 'SHARED' | 'PROJECT';

export type CollaborationRolePermission = {
  module: string;
  action: string;
  dataScope: CollaborationDataScope;
};

export type CollaborationRoleType = 'SYSTEM' | 'CUSTOM';
export type CollaborationRoleStatus = 'ACTIVE' | 'DISABLED';

export type CollaborationProjectRole = {
  roleId: number;
  roleCode: string;
  roleName: string;
  description: string | null;
  roleType: CollaborationRoleType;
  status: CollaborationRoleStatus;
  builtIn: boolean;
  permissions: CollaborationRolePermission[];
};

export type CreateProjectRoleRequest = {
  roleName: string;
  description: string;
  permissions: CollaborationRolePermission[];
};

export type UpdateProjectRoleRequest = {
  roleName: string;
  description: string;
  permissions: CollaborationRolePermission[];
  changeReason: string;
};

export type CollaborationUnitStatus = 'ACTIVE' | 'DISABLED';

export type CollaborationProjectUnit = {
  unitId: number;
  unitName: string;
  unitType?: string;
  status: CollaborationUnitStatus;
};

export type CreateProjectUnitRequest = {
  unitName: string;
  unitType?: string;
};

export type UpdateProjectUnitRequest = {
  unitName: string;
  unitType: string;
};

export type CreateWebInvitationRequest = {
  phoneNumber: string;
  inviteeName: string;
  roleId: number;
  unitId?: number;
};

export type CreatedWebInvitation = {
  invitationId: number;
  activationId: string;
  expiresAt: string;
};

export type CollaborationWebInvitationStatus = 'ISSUED' | 'ACTIVATED' | 'REVOKED';

export type CollaborationWebInvitation = {
  invitationId: number;
  inviteeName: string;
  phoneMasked: string;
  unitName: string | null;
  roleName: string;
  status: CollaborationWebInvitationStatus;
  expiresAt: string;
  activatedAt: string | null;
  revokedAt: string | null;
  createdAt: string;
};
