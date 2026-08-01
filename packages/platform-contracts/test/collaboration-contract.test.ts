import assert from 'node:assert/strict';
import test from 'node:test';

import type {
  CollaborationProjectMemberDirectoryEntry,
  ConversationSummary,
  Message,
  MobileMessagingInboxResponse,
  MobileMessagingNotificationStatus,
  ReadPositionResponse
} from '../src/index.js';
import { DIRECT_CONVERSATION_STATES } from '../src/index.js';

import {
  assertCollaborationMessagingOperations,
  assertMobileMessagingOperations,
  assertProviderNeutralCollaborationSchemas,
  renderCollaborationContracts,
  type OpenApiDocument,
  type OpenApiSchema
} from '../scripts/openapi-generator.js';
import {
  mobileMessagingConversationMessagesPath,
  mobileMessagingConversationsPath,
  mobileMessagingDirectConversationsPath,
  mobileMessagingMentionCandidatesPath,
  mobileMessagingReadPositionPath
} from '../src/paths.js';

function collaborationOperation(
  operationId: string,
  responseSchema: string,
  requestSchema?: string
) {
  return {
    operationId,
    security: [],
    parameters: [
      {
        name: 'X-Collaboration-Session',
        in: 'header',
        required: false,
        schema: { type: 'string' }
      }
    ],
    ...(requestSchema
      ? {
          requestBody: {
            required: true,
            content: {
              'application/json': {
                schema: { $ref: `#/components/schemas/${requestSchema}` }
              }
            }
          }
        }
      : {}),
    responses: {
      '200': {
        content: {
          '*/*': {
            schema: { $ref: `#/components/schemas/ApiResponse${responseSchema}` }
          }
        }
      }
    }
  };
}

function collaborationOperationDocument(): OpenApiDocument {
  const responseSchemas = [
    'ConversationListResponse',
    'DirectConversationResponse',
    'MessagePage',
    'SendMessageResponse',
    'ReadPositionResponse',
    'UnreadSummaryResponse',
    'MentionPage',
    'AuditEventPage',
    'MentionCandidateListResponse'
  ];
  const schemas: Record<string, OpenApiSchema> = {};
  for (const name of [
    ...responseSchemas,
    'DirectConversationRequest',
    'SendMessageRequest',
    'ReadPositionRequest'
  ]) {
    schemas[name] = { type: 'object', properties: {} };
  }
  for (const name of responseSchemas) {
    schemas[`ApiResponse${name}`] = {
      type: 'object',
      properties: {
        data: { $ref: `#/components/schemas/${name}` }
      }
    };
  }
  schemas.DirectConversationState = {
    type: 'string',
    enum: [
      'AVAILABLE',
      'SELF',
      'REQUESTER_CHAT_FORBIDDEN',
      'TARGET_CHAT_UNAVAILABLE',
      'EXTERNAL',
      'MEMBER_DISABLED'
    ]
  };
  schemas.CollaborationProjectMemberDirectoryEntry = {
    type: 'object',
    required: [
      'memberId', 'userId', 'displayName', 'phoneMasked', 'memberType',
      'unitId', 'unitName', 'roleIds', 'roleNames', 'status', 'authVersion',
      'directConversationState', 'directConversationTargetId', 'isCurrentUser'
    ],
    properties: {
      memberId: { type: 'integer' },
      userId: { type: 'integer' },
      displayName: { type: 'string' },
      phoneMasked: { type: 'string', nullable: true },
      memberType: { type: 'string' },
      unitId: { type: 'integer', nullable: true },
      unitName: { type: 'string', nullable: true },
      roleIds: { type: 'array', items: { type: 'integer' } },
      roleNames: { type: 'array', items: { type: 'string' } },
      status: { type: 'string' },
      authVersion: { type: 'integer' },
      directConversationState: {
        $ref: '#/components/schemas/DirectConversationState'
      },
      directConversationTargetId: { type: 'string', nullable: true },
      isCurrentUser: { type: 'boolean' }
    }
  };
  schemas.ApiResponseListCollaborationProjectMemberDirectoryEntry = {
    type: 'object',
    properties: {
      data: {
        type: 'array',
        items: {
          $ref: '#/components/schemas/CollaborationProjectMemberDirectoryEntry'
        }
      }
    }
  };
  return {
    components: { schemas },
    paths: {
      '/api/collaboration/projects/{projectId}/members': {
        get: collaborationOperation(
          'members',
          'ListCollaborationProjectMemberDirectoryEntry'
        )
      },
      '/api/collaboration/projects/{projectId}/conversations': {
        get: collaborationOperation(
          'listCollaborationConversations',
          'ConversationListResponse'
        )
      },
      '/api/collaboration/projects/{projectId}/direct-conversations': {
        post: collaborationOperation(
          'openCollaborationDirectConversation',
          'DirectConversationResponse',
          'DirectConversationRequest'
        )
      },
      '/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages': {
        get: collaborationOperation('listCollaborationMessages', 'MessagePage'),
        post: collaborationOperation(
          'sendCollaborationMessage',
          'SendMessageResponse',
          'SendMessageRequest'
        )
      },
      '/api/collaboration/projects/{projectId}/conversations/{conversationId}/read-position': {
        put: collaborationOperation(
          'updateCollaborationReadPosition',
          'ReadPositionResponse',
          'ReadPositionRequest'
        )
      },
      '/api/collaboration/projects/{projectId}/unread-summary': {
        get: collaborationOperation(
          'getCollaborationUnreadSummary',
          'UnreadSummaryResponse'
        )
      },
      '/api/collaboration/projects/{projectId}/mentions/me': {
        get: collaborationOperation('listCollaborationMentions', 'MentionPage')
      },
      '/api/collaboration/projects/{projectId}/audit-events': {
        get: collaborationOperation('listCollaborationAuditEvents', 'AuditEventPage')
      },
      '/api/collaboration/projects/{projectId}/mention-candidates': {
        get: collaborationOperation(
          'listCollaborationMentionCandidates',
          'MentionCandidateListResponse'
        )
      }
    }
  } as OpenApiDocument;
}

test('models PUT operations in the OpenAPI path contract', () => {
  const paths: NonNullable<OpenApiDocument['paths']> = {
    '/api/collaboration/projects/{projectId}/conversations/{conversationId}/read-position': {
      put: { operationId: 'updateConversationReadPosition' }
    }
  };

  assert.equal(
    paths['/api/collaboration/projects/{projectId}/conversations/{conversationId}/read-position']
      ?.put?.operationId,
    'updateConversationReadPosition'
  );
});

test('exports the cross-project mobile messaging contract without provider data', () => {
  const inbox: MobileMessagingInboxResponse = {
    items: [],
    nextCursor: null,
    incrementalCursor: null,
    hasMore: false
  };
  const notification: MobileMessagingNotificationStatus = {
    enabled: false,
    deliveryState: 'NOT_BOUND',
    reasonCode: 'WECHAT_IDENTITY_NOT_BOUND'
  };

  assert.equal(inbox.hasMore, false);
  assert.equal(notification.deliveryState, 'NOT_BOUND');
  assert.equal('openId' in notification, false);
});

test('freezes encoded mobile messaging project paths', () => {
  assert.equal(
    mobileMessagingConversationsPath('project/503'),
    '/api/mobile/v1/projects/project%2F503/conversations'
  );
  assert.equal(
    mobileMessagingDirectConversationsPath('project/503'),
    '/api/mobile/v1/projects/project%2F503/direct-conversations'
  );
  assert.equal(
    mobileMessagingConversationMessagesPath('project/503', 'conv/a'),
    '/api/mobile/v1/projects/project%2F503/conversations/conv%2Fa/messages'
  );
  assert.equal(
    mobileMessagingReadPositionPath('project/503', 'conv/a'),
    '/api/mobile/v1/projects/project%2F503/conversations/conv%2Fa/read-position'
  );
  assert.equal(
    mobileMessagingMentionCandidatesPath('project/503'),
    '/api/mobile/v1/projects/project%2F503/mention-candidates'
  );
});

test('requires every mobile messaging operation and rejects web workspace headers', () => {
  const mobileOperation = (
    operationId: string,
    responseSchema: string,
    requestSchema?: string
  ) => ({
    operationId,
    parameters: [],
    ...(requestSchema
      ? {
          requestBody: {
            required: true,
            content: {
              'application/json': {
                schema: { $ref: `#/components/schemas/${requestSchema}` }
              }
            }
          }
        }
      : {}),
    responses: {
      '200': {
        content: {
          '*/*': {
            schema: { $ref: `#/components/schemas/ApiResponse${responseSchema}` }
          }
        }
      }
    }
  });
  const document: OpenApiDocument = {
    components: {
      schemas: Object.fromEntries([
        'MobileMessagingInboxResponse',
        'MobileMessagingUnreadSummaryResponse',
        'MobileMessagingMentionPage',
        'MobileMessagingNotificationStatus',
        'MobileMessagingNotificationPreferenceRequest',
        'ConversationListResponse',
        'DirectConversationResponse',
        'DirectConversationRequest',
        'MessagePage',
        'SendMessageResponse',
        'SendMessageRequest',
        'ReadPositionResponse',
        'ReadPositionRequest',
        'MentionCandidateListResponse'
      ].flatMap(name => [
        [name, { type: 'object', properties: {} }],
        [`ApiResponse${name}`, {
          type: 'object',
          properties: { data: { $ref: `#/components/schemas/${name}` } }
        }]
      ]))
    },
    paths: {
      '/api/mobile/v1/messaging/inbox': {
        get: mobileOperation(
          'listMobileMessagingInbox',
          'MobileMessagingInboxResponse'
        )
      },
      '/api/mobile/v1/messaging/unread-summary': {
        get: mobileOperation(
          'getMobileMessagingUnreadSummary',
          'MobileMessagingUnreadSummaryResponse'
        )
      },
      '/api/mobile/v1/messaging/mentions/me': {
        get: mobileOperation(
          'listMobileMessagingMentions',
          'MobileMessagingMentionPage'
        )
      },
      '/api/mobile/v1/messaging/notification-preference': {
        get: mobileOperation(
          'getMobileMessagingNotificationPreference',
          'MobileMessagingNotificationStatus'
        ),
        put: mobileOperation(
          'updateMobileMessagingNotificationPreference',
          'MobileMessagingNotificationStatus',
          'MobileMessagingNotificationPreferenceRequest'
        )
      },
      '/api/mobile/v1/projects/{projectId}/conversations': {
        get: mobileOperation(
          'listMobileProjectConversations',
          'ConversationListResponse'
        )
      },
      '/api/mobile/v1/projects/{projectId}/direct-conversations': {
        post: mobileOperation(
          'openMobileDirectConversation',
          'DirectConversationResponse',
          'DirectConversationRequest'
        )
      },
      '/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages': {
        get: mobileOperation('listMobileConversationMessages', 'MessagePage'),
        post: mobileOperation(
          'sendMobileConversationMessage',
          'SendMessageResponse',
          'SendMessageRequest'
        )
      },
      '/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/read-position': {
        put: mobileOperation(
          'updateMobileConversationReadPosition',
          'ReadPositionResponse',
          'ReadPositionRequest'
        )
      },
      '/api/mobile/v1/projects/{projectId}/mention-candidates': {
        get: mobileOperation(
          'listMobileMentionCandidates',
          'MentionCandidateListResponse'
        )
      }
    }
  };

  assert.doesNotThrow(() => assertMobileMessagingOperations(document));
  document.paths!['/api/mobile/v1/messaging/inbox']!.get!.parameters = [{
    name: 'X-Collaboration-Session',
    in: 'header',
    required: false,
    schema: { type: 'string' }
  }];
  assert.throws(
    () => assertMobileMessagingOperations(document),
    /must not accept Web workspace headers/
  );

  document.paths!['/api/mobile/v1/messaging/inbox']!.get!.parameters = [];
  document.paths!['/api/mobile/v1/messaging/inbox']!.parameters = [{
    name: 'X-Collaboration-Session',
    in: 'header',
    required: false,
    schema: { type: 'string' }
  }];
  assert.throws(
    () => assertMobileMessagingOperations(document),
    /must not accept Web workspace headers/
  );

  document.components!.parameters = {
    WorkspaceSessionHeader: {
      name: 'X-Collaboration-Session',
      in: 'header',
      required: false,
      schema: { type: 'string' }
    }
  };
  document.paths!['/api/mobile/v1/messaging/inbox']!.parameters = [{
    $ref: '#/components/parameters/WorkspaceSessionHeader'
  }];
  assert.throws(
    () => assertMobileMessagingOperations(document),
    /must not accept Web workspace headers/
  );

  document.paths!['/api/mobile/v1/messaging/inbox']!.parameters = [];
  document.paths!['/api/mobile/v1/messaging/inbox']!.get!.parameters = [{
    $ref: '#/components/parameters/WorkspaceSessionHeader'
  }];
  assert.throws(
    () => assertMobileMessagingOperations(document),
    /must not accept Web workspace headers/
  );
});

test('requires project audit events in the approved collaboration contract', () => {
  const document = collaborationOperationDocument();
  const paths = document.paths!;

  assert.doesNotThrow(() => assertCollaborationMessagingOperations(document));
  const withoutAuditEvents = { ...paths };
  delete withoutAuditEvents['/api/collaboration/projects/{projectId}/audit-events'];
  assert.throws(() => assertCollaborationMessagingOperations({
    ...document,
    paths: withoutAuditEvents
  }));
});

test('requires the project member directory route in the approved collaboration contract', () => {
  const document = collaborationOperationDocument();
  const paths = { ...document.paths };
  delete paths['/api/collaboration/projects/{projectId}/members'];

  assert.throws(
    () => assertCollaborationMessagingOperations({ ...document, paths }),
    /project member directory operation drift/
  );
});

test('rejects an additional successful response on the project member directory route', () => {
  const document = collaborationOperationDocument();
  const members = document.paths?.[
    '/api/collaboration/projects/{projectId}/members'
  ]?.get as Record<string, unknown>;
  const responses = members.responses as Record<string, unknown>;
  responses['201'] = responses['200'];

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /project member directory successful response status drift/
  );
});

test('requires project member directory response data to be an array of directory entries', () => {
  const document = collaborationOperationDocument();
  document.components!.schemas!
    .ApiResponseListCollaborationProjectMemberDirectoryEntry!.properties!.data = {
      type: 'array',
      items: { $ref: '#/components/schemas/MemberSummary' }
    };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /project member directory response data schema drift/
  );
});

test('requires the frozen collaboration session binding on the project member directory route', () => {
  const document = collaborationOperationDocument();
  const members = document.paths?.[
    '/api/collaboration/projects/{projectId}/members'
  ]?.get as Record<string, unknown>;
  members.parameters = [];

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /project member directory security binding drift/
  );
});

test('rejects inherited root security when the directory operation omits an explicit override', () => {
  const document = collaborationOperationDocument();
  (document as Record<string, unknown>).security = [{ bearerAuth: [] }];
  const members = document.paths?.[
    '/api/collaboration/projects/{projectId}/members'
  ]?.get as Record<string, unknown>;
  delete members.security;

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /project member directory security binding drift/
  );
});

test('accepts omitted operation security when the OpenAPI root is also unsecured', () => {
  const document = collaborationOperationDocument();
  const members = document.paths?.[
    '/api/collaboration/projects/{projectId}/members'
  ]?.get as Record<string, unknown>;
  delete members.security;

  assert.doesNotThrow(() => assertCollaborationMessagingOperations(document));
});

test('allows explicit empty operation security to override secured OpenAPI root', () => {
  const document = collaborationOperationDocument();
  document.security = [{ bearerAuth: [] }];

  assert.doesNotThrow(() => assertCollaborationMessagingOperations(document));
});

test('rejects an extra path-level header resolved through a component reference', () => {
  const document = collaborationOperationDocument();
  const components = document.components as Record<string, unknown>;
  components.parameters = {
    AuthorizationHeader: {
      name: 'Authorization',
      in: 'header',
      required: false,
      schema: { type: 'string' }
    }
  };
  const memberPath = document.paths?.[
    '/api/collaboration/projects/{projectId}/members'
  ] as Record<string, unknown>;
  memberPath.parameters = [
    { $ref: '#/components/parameters/AuthorizationHeader' }
  ];

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /project member directory security binding drift/
  );
});

test('lets an operation parameter override a matching path-level parameter reference', () => {
  const document = collaborationOperationDocument();
  document.components!.parameters = {
    SessionHeader: {
      name: 'X-Collaboration-Session',
      in: 'header',
      required: true,
      schema: { type: 'string' }
    }
  };
  document.paths!['/api/collaboration/projects/{projectId}/members']!.parameters = [
    { $ref: '#/components/parameters/SessionHeader' }
  ];

  assert.doesNotThrow(() => assertCollaborationMessagingOperations(document));
});

test('rejects duplicate effective parameter keys within path and operation levels', () => {
  const pathDuplicate = collaborationOperationDocument();
  pathDuplicate.components!.parameters = {
    SessionHeaderA: {
      name: 'X-Collaboration-Session',
      in: 'header',
      required: false,
      schema: { type: 'string' }
    },
    SessionHeaderB: {
      name: 'X-Collaboration-Session',
      in: 'header',
      required: false,
      schema: { type: 'string' }
    }
  };
  pathDuplicate.paths![
    '/api/collaboration/projects/{projectId}/members'
  ]!.parameters = [
    { $ref: '#/components/parameters/SessionHeaderA' },
    { $ref: '#/components/parameters/SessionHeaderB' }
  ];
  assert.throws(
    () => assertCollaborationMessagingOperations(pathDuplicate),
    /duplicate OpenAPI path parameter header:X-Collaboration-Session/
  );

  const operationDuplicate = collaborationOperationDocument();
  operationDuplicate.components!.parameters = {
    SessionHeaderAlias: {
      name: 'X-Collaboration-Session',
      in: 'header',
      required: false,
      schema: { type: 'string' }
    }
  };
  operationDuplicate.paths![
    '/api/collaboration/projects/{projectId}/members'
  ]!.get!.parameters!.push({
    $ref: '#/components/parameters/SessionHeaderAlias'
  });
  assert.throws(
    () => assertCollaborationMessagingOperations(operationDuplicate),
    /duplicate OpenAPI operation parameter header:X-Collaboration-Session/
  );
});

test('rejects a missing local OpenAPI parameter reference', () => {
  const document = collaborationOperationDocument();
  document.paths!['/api/collaboration/projects/{projectId}/members']!.parameters = [
    { $ref: '#/components/parameters/MissingSessionHeader' }
  ];

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /missing OpenAPI parameter reference #\/components\/parameters\/MissingSessionHeader/
  );
});

test('rejects a cyclic local OpenAPI parameter reference', () => {
  const document = collaborationOperationDocument();
  document.components!.parameters = {
    SessionHeaderA: {
      $ref: '#/components/parameters/SessionHeaderB'
    },
    SessionHeaderB: {
      $ref: '#/components/parameters/SessionHeaderA'
    }
  };
  document.paths!['/api/collaboration/projects/{projectId}/members']!.parameters = [
    { $ref: '#/components/parameters/SessionHeaderA' }
  ];

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /cyclic OpenAPI parameter reference #\/components\/parameters\/SessionHeaderA/
  );
});

test('rejects workspace tokens added to the project member directory response envelope', () => {
  const document = collaborationOperationDocument();
  document.components!.schemas!
    .ApiResponseListCollaborationProjectMemberDirectoryEntry!.properties!.workspaceToken = {
      type: 'string'
    };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /forbidden public field .*ApiResponseListCollaborationProjectMemberDirectoryEntry\.workspaceToken/
  );
});

test('rejects extra project member directory properties', () => {
  const document = collaborationOperationDocument();
  document.components!.schemas!
    .CollaborationProjectMemberDirectoryEntry!.properties!.internalLabel = {
      type: 'string'
    };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /project member directory properties drift/
  );
});

test('rejects missing required project member directory fields', () => {
  const document = collaborationOperationDocument();
  const directory = document.components!.schemas!
    .CollaborationProjectMemberDirectoryEntry!;
  directory.required = directory.required!.filter(name => name !== 'isCurrentUser');

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /project member directory required fields drift/
  );
});

test('rejects project member directory nullability drift in either direction', () => {
  const missingNullable = collaborationOperationDocument();
  missingNullable.components!.schemas!
    .CollaborationProjectMemberDirectoryEntry!.properties!.phoneMasked!.nullable = false;
  assert.throws(
    () => assertCollaborationMessagingOperations(missingNullable),
    /project member directory nullability drift/
  );

  const widenedNullable = collaborationOperationDocument();
  widenedNullable.components!.schemas!
    .CollaborationProjectMemberDirectoryEntry!.properties!.displayName!.nullable = true;
  assert.throws(
    () => assertCollaborationMessagingOperations(widenedNullable),
    /project member directory nullability drift/
  );
});

test('rejects a numeric direct conversation target identifier', () => {
  const document = collaborationOperationDocument();
  document.components!.schemas!
    .CollaborationProjectMemberDirectoryEntry!.properties!
    .directConversationTargetId = {
      type: 'integer',
      nullable: true
    };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /project member directory field type drift: directConversationTargetId/
  );
});

test('rejects a collaboration operation bound to the wrong response DTO', () => {
  const document = collaborationOperationDocument();
  const conversations = document.paths?.[
    '/api/collaboration/projects/{projectId}/conversations'
  ]?.get as Record<string, unknown>;
  const responses = conversations.responses as Record<string, unknown>;
  const ok = responses['200'] as Record<string, unknown>;
  const content = ok.content as Record<string, unknown>;
  content['*/*'] = {
    schema: { $ref: '#/components/schemas/ApiResponseMessagePage' }
  };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /response schema drift/
  );
});

test('rejects an unapproved additional successful response schema', () => {
  const document = collaborationOperationDocument();
  const conversations = document.paths?.[
    '/api/collaboration/projects/{projectId}/conversations'
  ]?.get as Record<string, unknown>;
  const responses = conversations.responses as Record<string, unknown>;
  responses['201'] = {
    content: {
      '*/*': {
        schema: { $ref: '#/components/schemas/ApiResponseMessagePage' }
      }
    }
  };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /successful response status drift/
  );
});

test('rejects a response envelope whose data points at the wrong DTO', () => {
  const document = collaborationOperationDocument();
  document.components!.schemas!.ApiResponseConversationListResponse!.properties = {
    data: { $ref: '#/components/schemas/MessagePage' }
  };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /response data schema drift/
  );
});

test('rejects a collaboration write operation bound to the wrong request DTO', () => {
  const document = collaborationOperationDocument();
  const send = document.paths?.[
    '/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages'
  ]?.post as Record<string, unknown>;
  send.requestBody = {
    required: true,
    content: {
      'application/json': {
        schema: { $ref: '#/components/schemas/ReadPositionRequest' }
      }
    }
  };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /request schema drift/
  );
});

test('rejects an extra request media type bound to an unsafe schema', () => {
  const document = collaborationOperationDocument();
  document.components!.schemas!.UnsafeSendRequest = {
    type: 'object',
    properties: { password: { type: 'string' } }
  };
  const send = document.paths?.[
    '/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages'
  ]?.post as Record<string, unknown>;
  const requestBody = send.requestBody as Record<string, unknown>;
  const content = requestBody.content as Record<string, unknown>;
  content['text/plain'] = {
    schema: { $ref: '#/components/schemas/UnsafeSendRequest' }
  };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /request media type drift/
  );
});

test('rejects an extra request media type even when it reuses the approved DTO', () => {
  const document = collaborationOperationDocument();
  const send = document.paths?.[
    '/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages'
  ]?.post as Record<string, unknown>;
  const requestBody = send.requestBody as Record<string, unknown>;
  const content = requestBody.content as Record<string, unknown>;
  content['text/plain'] = {
    schema: { $ref: '#/components/schemas/SendMessageRequest' }
  };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /request media type drift/
  );
});

test('rejects a collaboration operation without the frozen session security parameter', () => {
  const document = collaborationOperationDocument();
  const audit = document.paths?.[
    '/api/collaboration/projects/{projectId}/audit-events'
  ]?.get as Record<string, unknown>;
  audit.parameters = [];

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /security binding drift/
  );
});

test('rejects a collaboration session security parameter with a widened type', () => {
  const document = collaborationOperationDocument();
  const audit = document.paths?.[
    '/api/collaboration/projects/{projectId}/audit-events'
  ]?.get as Record<string, unknown>;
  audit.parameters = [
    {
      name: 'X-Collaboration-Session',
      in: 'header',
      required: false,
      schema: { type: ['string', 'integer'] }
    }
  ];

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /security binding drift/
  );
});

test('rejects an alternate authorization header on collaboration operations', () => {
  const document = collaborationOperationDocument();
  const audit = document.paths?.[
    '/api/collaboration/projects/{projectId}/audit-events'
  ]?.get as Record<string, unknown>;
  const parameters = audit.parameters as Array<Record<string, unknown>>;
  parameters.push({
    name: 'Authorization',
    in: 'header',
    required: false,
    schema: { type: 'string' }
  });

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /security binding drift/
  );
});

test('generates provider-neutral collaboration types from OpenAPI', () => {
  const nullableString = { type: 'string', nullable: true };
  const document: OpenApiDocument = {
    components: {
      schemas: {
        DirectConversationState: {
          type: 'string',
          enum: [
            'AVAILABLE',
            'SELF',
            'REQUESTER_CHAT_FORBIDDEN',
            'TARGET_CHAT_UNAVAILABLE',
            'EXTERNAL',
            'MEMBER_DISABLED'
          ]
        },
        CollaborationMessageType: {
          type: 'string',
          enum: ['TEXT']
        },
        CollaborationConversationType: {
          type: 'string',
          enum: ['PROJECT_DISCUSSION', 'DIRECT']
        },
        CollaborationProjectMemberDirectoryEntry: {
          type: 'object',
          required: [
            'memberId', 'userId', 'displayName', 'phoneMasked', 'memberType',
            'unitId', 'unitName', 'roleIds', 'roleNames', 'status', 'authVersion',
            'directConversationState', 'directConversationTargetId', 'isCurrentUser'
          ],
          properties: {
            memberId: { type: 'integer' },
            userId: { type: 'integer' },
            displayName: { type: 'string' },
            phoneMasked: { type: 'string', nullable: true },
            memberType: { type: 'string' },
            unitId: { type: 'integer', nullable: true },
            unitName: { type: 'string', nullable: true },
            roleIds: { type: 'array', items: { type: 'integer' } },
            roleNames: { type: 'array', items: { type: 'string' } },
            status: { type: 'string' },
            authVersion: { type: 'integer' },
            directConversationState: {
              $ref: '#/components/schemas/DirectConversationState'
            },
            directConversationTargetId: { type: 'string', nullable: true },
            isCurrentUser: { type: 'boolean' }
          }
        },
        MemberSummary: {
          type: 'object',
          required: ['memberId', 'displayName'],
          properties: {
            memberId: { type: 'string' },
            displayName: { type: 'string' }
          }
        },
        Message: {
          type: 'object',
          required: [
            'messageId', 'conversationId', 'sender', 'type', 'text',
            'sequence', 'mentionedMemberIds', 'createdAt'
          ],
          properties: {
            messageId: { type: 'string' },
            conversationId: { type: 'string' },
            sender: { $ref: '#/components/schemas/MemberSummary' },
            type: { $ref: '#/components/schemas/CollaborationMessageType' },
            text: { type: 'string' },
            sequence: { type: 'string' },
            mentionedMemberIds: { type: 'array', items: { type: 'string' } },
            createdAt: { type: 'string' }
          }
        },
        ConversationSummary: {
          type: 'object',
          required: [
            'conversationId', 'type', 'title', 'counterpart', 'lastMessage',
            'unreadCount', 'mentionCount', 'lastSequence'
          ],
          properties: {
            conversationId: { type: 'string' },
            type: {
              $ref: '#/components/schemas/CollaborationConversationType'
            },
            title: { type: 'string' },
            counterpart: {
              allOf: [{ $ref: '#/components/schemas/MemberSummary' }],
              nullable: true
            },
            lastMessage: {
              allOf: [{ $ref: '#/components/schemas/Message' }],
              nullable: true
            },
            unreadCount: { type: 'integer' },
            mentionCount: { type: 'integer' },
            lastSequence: { type: 'string' }
          }
        },
        ConversationListResponse: {
          type: 'object',
          required: [
            'projectId', 'items', 'nextCursor', 'incrementalCursor', 'hasMore'
          ],
          properties: {
            projectId: { type: 'integer' },
            items: {
              type: 'array',
              items: { $ref: '#/components/schemas/ConversationSummary' }
            },
            nextCursor: nullableString,
            incrementalCursor: nullableString,
            hasMore: { type: 'boolean' }
          }
        },
        DirectConversationRequest: {
          type: 'object',
          required: ['memberId'],
          properties: { memberId: { type: 'string' } }
        },
        DirectConversationResponse: {
          type: 'object',
          required: ['projectId', 'conversation'],
          properties: {
            projectId: { type: 'integer' },
            conversation: { $ref: '#/components/schemas/ConversationSummary' }
          }
        },
        SendMessageRequest: {
          type: 'object',
          required: ['clientMessageKey', 'type', 'text', 'mentionedMemberIds'],
          properties: {
            clientMessageKey: { type: 'string' },
            type: { $ref: '#/components/schemas/CollaborationMessageType' },
            text: { type: 'string' },
            mentionedMemberIds: { type: 'array', items: { type: 'string' } }
          }
        },
        SendMessageResponse: {
          type: 'object',
          required: [
            'projectId', 'conversationId', 'clientMessageKey',
            'deduplicated', 'message'
          ],
          properties: {
            projectId: { type: 'integer' },
            conversationId: { type: 'string' },
            clientMessageKey: { type: 'string' },
            deduplicated: { type: 'boolean' },
            message: { $ref: '#/components/schemas/Message' }
          }
        },
        MessagePage: {
          type: 'object',
          required: [
            'projectId', 'conversationId', 'items', 'olderCursor',
            'incrementalCursor', 'hasOlder', 'hasMore'
          ],
          properties: {
            projectId: { type: 'integer' },
            conversationId: { type: 'string' },
            items: { type: 'array', items: { $ref: '#/components/schemas/Message' } },
            olderCursor: nullableString,
            incrementalCursor: nullableString,
            hasOlder: { type: 'boolean' },
            hasMore: { type: 'boolean' }
          }
        },
        ReadPositionRequest: {
          type: 'object',
          required: ['lastReadMessageId'],
          properties: { lastReadMessageId: { type: 'string' } }
        },
        ReadPositionResponse: {
          type: 'object',
          required: [
            'projectId', 'conversationId', 'lastReadMessageId',
            'lastReadSequence', 'readAt'
          ],
          properties: {
            projectId: { type: 'integer' },
            conversationId: { type: 'string' },
            lastReadMessageId: { type: 'string' },
            lastReadSequence: { type: 'string' },
            readAt: { type: 'string' }
          }
        },
        UnreadSummaryResponse: {
          type: 'object',
          required: ['projectId', 'unreadCount', 'mentionCount'],
          properties: {
            projectId: { type: 'integer' },
            unreadCount: { type: 'integer' },
            mentionCount: { type: 'integer' }
          }
        },
        MentionPage: {
          type: 'object',
          required: [
            'projectId', 'items', 'olderCursor', 'incrementalCursor',
            'hasOlder', 'hasMore'
          ],
          properties: {
            projectId: { type: 'integer' },
            items: { type: 'array', items: { $ref: '#/components/schemas/Message' } },
            olderCursor: nullableString,
            incrementalCursor: nullableString,
            hasOlder: { type: 'boolean' },
            hasMore: { type: 'boolean' }
          }
        },
        MentionCandidateListResponse: {
          type: 'object',
          required: ['projectId', 'items'],
          properties: {
            projectId: { type: 'integer' },
            items: {
              type: 'array',
              items: { $ref: '#/components/schemas/MemberSummary' }
            }
          }
        },
        AuditTarget: {
          type: 'object',
          required: ['type', 'id'],
          properties: {
            type: { type: 'string' },
            id: { type: 'string' }
          }
        },
        AuditEvent: {
          type: 'object',
          required: ['traceId', 'actor', 'action', 'result', 'target', 'occurredAt'],
          properties: {
            traceId: nullableString,
            actor: { type: 'string' },
            action: { type: 'string' },
            result: { type: 'string' },
            target: { $ref: '#/components/schemas/AuditTarget' },
            occurredAt: { type: 'string' }
          }
        },
        AuditEventPage: {
          type: 'object',
          required: ['projectId', 'items', 'nextCursor', 'hasMore'],
          properties: {
            projectId: { type: 'integer' },
            items: {
              type: 'array',
              items: { $ref: '#/components/schemas/AuditEvent' }
            },
            nextCursor: nullableString,
            hasMore: { type: 'boolean' }
          }
        }
      }
    }
  };
  Object.assign(document.components!.schemas!, {
    MobileMessagingErrorCode: {
      type: 'string',
      enum: ['MOBILE_MESSAGING_SESSION_EXPIRED']
    },
    MobileNotificationDeliveryState: {
      type: 'string',
      enum: ['DISABLED', 'NOT_BOUND', 'READY', 'UNAVAILABLE']
    },
    MobileMessagingProjectSummary: {
      type: 'object',
      required: ['projectId', 'projectCode', 'projectName'],
      properties: {
        projectId: { type: 'string' },
        projectCode: { type: 'string' },
        projectName: { type: 'string' }
      }
    },
    MobileMessagingInboxItem: {
      type: 'object',
      required: ['project', 'conversation'],
      properties: {
        project: { $ref: '#/components/schemas/MobileMessagingProjectSummary' },
        conversation: { $ref: '#/components/schemas/ConversationSummary' }
      }
    },
    MobileMessagingInboxResponse: {
      type: 'object',
      required: ['items', 'nextCursor', 'incrementalCursor', 'hasMore'],
      properties: {
        items: {
          type: 'array',
          items: { $ref: '#/components/schemas/MobileMessagingInboxItem' }
        },
        nextCursor: { type: 'string', nullable: true },
        incrementalCursor: { type: 'string', nullable: true },
        hasMore: { type: 'boolean' }
      }
    },
    MobileMessagingProjectUnreadSummary: {
      type: 'object',
      required: ['project', 'unreadCount', 'mentionCount'],
      properties: {
        project: { $ref: '#/components/schemas/MobileMessagingProjectSummary' },
        unreadCount: { type: 'integer' },
        mentionCount: { type: 'integer' }
      }
    },
    MobileMessagingUnreadSummaryResponse: {
      type: 'object',
      required: ['unreadCount', 'mentionCount', 'projects'],
      properties: {
        unreadCount: { type: 'integer' },
        mentionCount: { type: 'integer' },
        projects: {
          type: 'array',
          items: {
            $ref: '#/components/schemas/MobileMessagingProjectUnreadSummary'
          }
        }
      }
    },
    MobileMessagingMentionItem: {
      type: 'object',
      required: ['project', 'message'],
      properties: {
        project: { $ref: '#/components/schemas/MobileMessagingProjectSummary' },
        message: { $ref: '#/components/schemas/Message' }
      }
    },
    MobileMessagingMentionPage: {
      type: 'object',
      required: [
        'items', 'olderCursor', 'incrementalCursor', 'hasOlder', 'hasMore'
      ],
      properties: {
        items: {
          type: 'array',
          items: { $ref: '#/components/schemas/MobileMessagingMentionItem' }
        },
        olderCursor: { type: 'string', nullable: true },
        incrementalCursor: { type: 'string', nullable: true },
        hasOlder: { type: 'boolean' },
        hasMore: { type: 'boolean' }
      }
    },
    MobileMessagingNotificationPreferenceRequest: {
      type: 'object',
      required: ['enabled'],
      properties: { enabled: { type: 'boolean' } }
    },
    MobileMessagingNotificationStatus: {
      type: 'object',
      required: ['enabled', 'deliveryState', 'reasonCode'],
      properties: {
        enabled: { type: 'boolean' },
        deliveryState: {
          $ref: '#/components/schemas/MobileNotificationDeliveryState'
        },
        reasonCode: { type: 'string', nullable: true }
      }
    }
  });

  const generated = renderCollaborationContracts(document);
  assert.match(
    generated,
    /export const DIRECT_CONVERSATION_STATES = \['AVAILABLE', 'SELF', 'REQUESTER_CHAT_FORBIDDEN', 'TARGET_CHAT_UNAVAILABLE', 'EXTERNAL', 'MEMBER_DISABLED'\]/
  );
  assert.match(generated, /export interface CollaborationProjectMemberDirectoryEntry/);
  assert.match(generated, /memberId: number;/);
  assert.match(generated, /userId: number;/);
  assert.match(generated, /phoneMasked: string \| null;/);
  assert.match(generated, /unitId: number \| null;/);
  assert.match(generated, /unitName: string \| null;/);
  assert.match(generated, /directConversationState: DirectConversationState;/);
  assert.match(generated, /directConversationTargetId: string \| null;/);
  assert.match(generated, /isCurrentUser: boolean;/);
  assert.match(generated, /export const COLLABORATION_MESSAGE_TYPES = \['TEXT'\]/);
  assert.match(
    generated,
    /export const COLLABORATION_CONVERSATION_TYPES = \['PROJECT_DISCUSSION', 'DIRECT'\]/
  );
  assert.match(generated, /export interface Message/);
  assert.match(generated, /type: CollaborationMessageType;/);
  assert.match(generated, /counterpart: MemberSummary \| null;/);
  assert.match(generated, /lastMessage: Message \| null;/);
  assert.match(generated, /sequence: string;/);
  assert.match(generated, /lastSequence: string;/);
  assert.match(generated, /lastReadSequence: string;/);
  assert.match(generated, /export interface UnreadSummaryResponse/);
  assert.match(generated, /export interface AuditEventPage/);
  assert.match(generated, /export interface MobileMessagingInboxResponse/);
  assert.match(generated, /export interface MobileMessagingNotificationStatus/);
  assert.match(generated, /target: AuditTarget;/);
  assert.match(generated, /nextCursor: string \| null;/);
  assert.match(generated, /olderCursor: string \| null;/);
  assert.match(generated, /incrementalCursor: string \| null;/);
  assert.match(generated, /mentionedMemberIds: string\[\];/);
  assert.match(generated, /projectId: number;/);
  assert.doesNotMatch(generated, /objectKey|storageObjectId|databaseId/);
});

test('rejects storage locators and database identifiers in public message schemas', () => {
  const document: OpenApiDocument = {
    components: {
      schemas: {
        MemberSummary: {
          type: 'object',
          properties: {
            memberId: { type: 'string' },
            databaseId: { type: 'integer' }
          }
        }
      }
    }
  };

  assert.throws(
    () => assertProviderNeutralCollaborationSchemas(document),
    /forbidden public field MemberSummary\.databaseId/
  );
});

test('rejects forbidden fields hidden behind a referenced collaboration schema', () => {
  const document: OpenApiDocument = {
    components: {
      schemas: {
        MemberSummary: {
          type: 'object',
          properties: {
            memberId: { type: 'string' },
            metadata: { $ref: '#/components/schemas/InternalMemberMetadata' }
          }
        },
        InternalMemberMetadata: {
          type: 'object',
          properties: {
            password: { type: 'string' }
          }
        }
      }
    }
  };

  assert.throws(
    () => assertProviderNeutralCollaborationSchemas(document),
    /forbidden public field .*InternalMemberMetadata\.password/
  );
});

test('rejects normalized snake-case storage fields hidden behind nested references', () => {
  for (const fieldName of [
    'nas_path',
    'object_key',
    'storage_object_id',
    'database_id',
    'details_json',
    'internal_id',
    'minio_key'
  ]) {
    const document: OpenApiDocument = {
      components: {
        schemas: {
          MemberSummary: {
            type: 'object',
            properties: {
              metadata: { $ref: '#/components/schemas/InternalMemberMetadata' }
            }
          },
          InternalMemberMetadata: {
            type: 'object',
            properties: {
              [fieldName]: { type: 'string' }
            }
          }
        }
      }
    };

    assert.throws(
      () => assertProviderNeutralCollaborationSchemas(document),
      new RegExp(`forbidden public field .*InternalMemberMetadata\\.${fieldName}`)
    );
  }
});

test('rejects forbidden fields added to an operation response envelope', () => {
  const document = collaborationOperationDocument();
  document.components!.schemas!.ApiResponseConversationListResponse!.properties = {
    data: { $ref: '#/components/schemas/ConversationListResponse' },
    objectKey: { type: 'string' }
  };

  assert.throws(
    () => assertCollaborationMessagingOperations(document),
    /forbidden public field .*ApiResponseConversationListResponse\.objectKey/
  );
});

test('rejects numeric BIGINT message sequences in the public OpenAPI contract', () => {
  const document: OpenApiDocument = {
    components: {
      schemas: {
        Message: {
          type: 'object',
          properties: {
            sequence: { type: 'integer' }
          }
        }
      }
    }
  };

  assert.throws(
    () => assertProviderNeutralCollaborationSchemas(document),
    /public sequence Message\.sequence must be a string/
  );
});

test('rejects numeric public conversation, message, and member identifiers', () => {
  const document: OpenApiDocument = {
    components: {
      schemas: {
        Message: {
          type: 'object',
          properties: {
            conversationId: { type: 'integer' }
          }
        }
      }
    }
  };

  assert.throws(
    () => assertProviderNeutralCollaborationSchemas(document),
    /opaque public id Message\.conversationId must be a string/
  );
});

test('keeps numeric member and user identifier compatibility scoped to the directory DTO', () => {
  for (const fieldName of ['memberId', 'userId']) {
    const document: OpenApiDocument = {
      components: {
        schemas: {
          MemberSummary: {
            type: 'object',
            properties: {
              [fieldName]: { type: 'integer' }
            }
          }
        }
      }
    };

    assert.throws(
      () => assertProviderNeutralCollaborationSchemas(document),
      new RegExp(`opaque public id MemberSummary\\.${fieldName} must be a string`)
    );
  }
});

test('rejects non-string mentioned member identifiers', () => {
  const document: OpenApiDocument = {
    components: {
      schemas: {
        Message: {
          type: 'object',
          properties: {
            mentionedMemberIds: {
              type: 'array',
              items: { type: 'integer' }
            }
          }
        }
      }
    }
  };

  assert.throws(
    () => assertProviderNeutralCollaborationSchemas(document),
    /opaque public ids Message\.mentionedMemberIds must be strings/
  );
});

test('exports opaque messaging DTOs with BIGINT sequences encoded as strings', () => {
  const message: Message = {
    messageId: 'msg_opaque',
    conversationId: 'conv_opaque',
    sender: { memberId: 'member_opaque', displayName: '张工' },
    type: 'TEXT',
    text: '请审核模型',
    sequence: '9223372036854775807',
    mentionedMemberIds: ['member_review'],
    createdAt: '2026-07-28T08:00:00Z'
  };
  const conversation: ConversationSummary = {
    conversationId: 'conv_opaque',
    type: 'PROJECT_DISCUSSION',
    title: '项目讨论',
    counterpart: null,
    lastMessage: message,
    unreadCount: 1,
    mentionCount: 1,
    lastSequence: '9223372036854775807'
  };
  const readPosition: ReadPositionResponse = {
    projectId: 503,
    conversationId: 'conv_opaque',
    lastReadMessageId: 'msg_opaque',
    lastReadSequence: '9223372036854775807',
    readAt: '2026-07-28T08:00:01Z'
  };

  assert.equal(conversation.lastMessage?.sequence, '9223372036854775807');
  assert.equal(readPosition.lastReadSequence, '9223372036854775807');
});

test('exports the generated project member directory contract', () => {
  const entry: CollaborationProjectMemberDirectoryEntry = {
    memberId: 81,
    userId: 7,
    displayName: '张工',
    phoneMasked: null,
    memberType: 'INTERNAL',
    unitId: null,
    unitName: null,
    roleIds: [901],
    roleNames: ['项目成员'],
    status: 'ACTIVE',
    authVersion: 4,
    directConversationState: 'AVAILABLE',
    directConversationTargetId: 'member_opaque',
    isCurrentUser: false
  };

  assert.deepEqual(DIRECT_CONVERSATION_STATES, [
    'AVAILABLE',
    'SELF',
    'REQUESTER_CHAT_FORBIDDEN',
    'TARGET_CHAT_UNAVAILABLE',
    'EXTERNAL',
    'MEMBER_DISABLED'
  ]);
  assert.equal(entry.memberId, 81);
  assert.equal(entry.directConversationTargetId, 'member_opaque');
});
