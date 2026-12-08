import assert from 'node:assert/strict';
import test from 'node:test';
import { renderTemporaryWorkspaceContracts, type OpenApiDocument, type OpenApiSchema } from '../scripts/openapi-generator.js';
import { collaborationTemporaryWorkspaceMembersPath, collaborationModelFileInventoryPath } from '../src/paths.js';

test('temporary workspace paths encode identity segments and share the project model inventory route', () => {
  assert.equal(collaborationTemporaryWorkspaceMembersPath('503'), '/api/collaboration/temporary-workspaces/503/members');
  assert.equal(collaborationModelFileInventoryPath('503'), '/api/collaboration/projects/503/model-files');
  assert.equal(collaborationTemporaryWorkspaceMembersPath('503/other'), '/api/collaboration/temporary-workspaces/503%2Fother/members');
});

test('temporary workspace contracts are generated from uniquely named runtime schemas', () => {
  const names = ['TemporaryWorkspaceCreateRequest', 'TemporaryWorkspace', 'TemporaryWorkspaceCreateResult',
    'TemporaryWorkspaceCapabilities', 'TemporaryWorkspaceEmployee', 'ModelFileInventoryState',
    'ModelFileInventorySummary', 'ModelFileInventoryItem', 'ModelFileInventoryPage'];
  const schemas: Record<string, OpenApiSchema> = Object.fromEntries(names.map(name => [name, {type: 'object', properties: {}}]));
  schemas.TemporaryWorkspaceCapabilities = {type: 'object', properties: {
    identity: {type: 'string', enum: ['SUPER_ADMIN', 'EMPLOYEE']},
    canCreateTemporaryWorkspace: {type: 'boolean'}
  }};
  const output = renderTemporaryWorkspaceContracts({components: {schemas}} as OpenApiDocument);
  assert.match(output, /export interface TemporaryWorkspaceCapabilities/);
  assert.match(output, /SUPER_ADMIN/);
  assert.match(output, /EMPLOYEE/);
  assert.match(output, /export interface ModelFileInventoryPage/);
});

test('derives the inventory state alias from Spring OpenAPI inline enum metadata', () => {
  const names = ['TemporaryWorkspaceCreateRequest', 'TemporaryWorkspace', 'TemporaryWorkspaceCreateResult',
    'TemporaryWorkspaceCapabilities', 'TemporaryWorkspaceEmployee',
    'ModelFileInventorySummary', 'ModelFileInventoryItem', 'ModelFileInventoryPage'];
  const schemas: Record<string, OpenApiSchema> = Object.fromEntries(names.map(name => [name, {type: 'object', properties: {}}]));
  schemas.ModelFileInventoryItem = {type: 'object', properties: {state: {type: 'string', enum: ['READY', 'UNSUPPORTED']}}};
  const output = renderTemporaryWorkspaceContracts({components: {schemas}} as OpenApiDocument);
  assert.match(output, /export const MODEL_FILE_INVENTORY_STATES = \['READY', 'UNSUPPORTED'\] as const/);
  assert.match(output, /export type ModelFileInventoryState = \(typeof MODEL_FILE_INVENTORY_STATES\)\[number\]/);
});

test('preserves numeric map values in complete-set inventory statistics', () => {
  const names = ['TemporaryWorkspaceCreateRequest', 'TemporaryWorkspace', 'TemporaryWorkspaceCreateResult',
    'TemporaryWorkspaceCapabilities', 'TemporaryWorkspaceEmployee', 'ModelFileInventoryState',
    'ModelFileInventorySummary', 'ModelFileInventoryItem', 'ModelFileInventoryPage'];
  const schemas: Record<string, OpenApiSchema> = Object.fromEntries(names.map(name => [name, {type: 'object', properties: {}}]));
  schemas.ModelFileInventorySummary = {type: 'object', required: ['formats', 'states'], properties: {
    formats: {type: 'object', additionalProperties: {type: 'integer'}},
    states: {type: 'object', additionalProperties: {type: 'integer'}}
  }};
  const output = renderTemporaryWorkspaceContracts({components: {schemas}} as OpenApiDocument);
  assert.match(output, /formats: Record<string, number>/);
  assert.match(output, /states: Record<string, number>/);
});
