export type OpenApiSchema = {
  type?: string | string[];
  enum?: unknown[];
  nullable?: boolean;
  properties?: Record<string, OpenApiSchema>;
  required?: string[];
  items?: OpenApiSchema;
  $ref?: string;
};

export type OpenApiDocument = {
  components?: {
    schemas?: Record<string, OpenApiSchema>;
  };
  paths?: Record<string, {
    get?: { operationId?: string };
    post?: { operationId?: string };
  }>;
};

const MOBILE_FILE_ACCESS_OPERATION_GATES = [
  [
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/preview-tickets',
    'post',
    'createMobileCurrentFilePreviewTicket'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-tickets',
    'post',
    'createMobileCurrentFileDownloadTicket'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets',
    'post',
    'createMobileRevisionFilePreviewTicket'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets',
    'post',
    'createMobileRevisionFileDownloadTicket'
  ],
  [
    '/api/mobile/v1/file-content/{ticket}',
    'get',
    'readMobileFileAccessTicketContent'
  ]
] as const;

const CONTRACT_SCHEMA_NAMES = [
  'FileAction',
  'UnifiedFileErrorCode',
  'UnifiedFileResourceIdentity',
  'UnifiedFileResourceAccess',
  'FileSearchScope',
  'FileDirectoryIdentityMode',
  'UnifiedFileBreadcrumb',
  'UnifiedFileBrowserEntry',
  'UnifiedFileBrowserPage',
  'UnifiedFileDetail',
  'UnifiedFileAccessTicket'
] as const;

const ENUM_CONSTANT_NAMES: Record<string, string> = {
  FileAction: 'FILE_ACTIONS',
  UnifiedFileErrorCode: 'UNIFIED_FILE_ERROR_CODES',
  FileSearchScope: 'FILE_SEARCH_SCOPES',
  FileDirectoryIdentityMode: 'FILE_DIRECTORY_IDENTITY_MODES'
};

export function renderUnifiedFileContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  const missing = CONTRACT_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length > 0) {
    throw new Error(`OpenAPI is missing unified file schemas: ${missing.join(', ')}`);
  }

  const sections = CONTRACT_SCHEMA_NAMES.map(name => renderNamedSchema(name, schemas[name]!));
  return [
    '// Generated from the backend OpenAPI document. Do not edit by hand.',
    '',
    ...sections
  ].join('\n').trimEnd() + '\n';
}

export function assertMobileUnifiedFileAccessOperations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of MOBILE_FILE_ACCESS_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `mobile unified file operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

function renderNamedSchema(name: string, schema: OpenApiSchema): string {
  if (schema.enum) {
    const constantName = ENUM_CONSTANT_NAMES[name];
    if (!constantName) {
      throw new Error(`Missing enum constant name for ${name}`);
    }
    const values = schema.enum.map(tsLiteral).join(', ');
    return `export const ${constantName} = [${values}] as const;\n`
      + `export type ${name} = (typeof ${constantName})[number];\n`;
  }
  if (schema.type === 'object' || schema.properties) {
    return renderInterface(name, schema) + '\n';
  }
  throw new Error(`Unsupported unified file schema: ${name}`);
}

function renderInterface(name: string, schema: OpenApiSchema): string {
  const required = new Set(schema.required ?? []);
  const fields = Object.entries(schema.properties ?? {}).map(([fieldName, fieldSchema]) => {
    const optional = required.has(fieldName) ? '' : '?';
    return `  ${fieldName}${optional}: ${renderType(fieldSchema)};`;
  });
  return `export interface ${name} {\n${fields.join('\n')}\n}`;
}

function renderType(schema: OpenApiSchema): string {
  const nullable = schema.nullable === true
    || (Array.isArray(schema.type) && schema.type.includes('null'));
  const core = renderNonNullableType(schema);
  return nullable && core !== 'null' ? `${core} | null` : core;
}

function renderNonNullableType(schema: OpenApiSchema): string {
  if (schema.$ref) {
    const name = schema.$ref.split('/').pop();
    if (!name || !/^[A-Za-z_$][\w$]*$/.test(name)) {
      throw new Error(`Unsafe OpenAPI schema reference: ${schema.$ref}`);
    }
    return name;
  }
  if (schema.enum) {
    return schema.enum.map(tsLiteral).join(' | ') || 'never';
  }

  const rawType = Array.isArray(schema.type)
    ? schema.type.find(value => value !== 'null')
    : schema.type;
  if (rawType === 'array') {
    const itemType = renderType(schema.items ?? {});
    return /[|&]/.test(itemType) ? `(${itemType})[]` : `${itemType}[]`;
  }
  if (rawType === 'string') return 'string';
  if (rawType === 'boolean') return 'boolean';
  if (rawType === 'number' || rawType === 'integer') return 'number';
  if (rawType === 'null') return 'null';
  return 'unknown';
}

function tsLiteral(value: unknown): string {
  if (typeof value === 'string') {
    return `'${value.replace(/\\/g, '\\\\').replace(/'/g, "\\'")}'`;
  }
  return JSON.stringify(value);
}
