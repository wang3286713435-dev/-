import type {ViewpointBinding,ViewpointSnapshot} from './viewer-viewpoint-state.mjs';

export type AnnotationPoint=readonly [number,number];
export type AnnotationMarkBase=Readonly<{id:string;color:string}>;
export type AnnotationMark=AnnotationMarkBase & (
 | Readonly<{type:'circle';strokeWidth:number;center:AnnotationPoint;radius:AnnotationPoint}>
 | Readonly<{type:'freehand';strokeWidth:number;points:readonly AnnotationPoint[]}>
 | Readonly<{type:'arrow';strokeWidth:number;start:AnnotationPoint;end:AnnotationPoint}>
 | Readonly<{type:'text';position:AnnotationPoint;text:string;fontSize:number}>
);
export type AnnotationPayload=Readonly<{
 schemaVersion:'bim-viewer-annotation/1';
 /** Immutable original world state; replay never follows a later mutable named viewpoint. */
 viewpoint:ViewpointSnapshot;
 /** Optional provenance, never a restoration dependency. */
 viewpointId?:string;
 description:string;marks:readonly AnnotationMark[];
}>;
export type ReviewKind='viewpoint'|'annotation';
export type ReviewCreateInput=
 | Readonly<{kind:'viewpoint';name:string;binding:ViewpointBinding;payload:ViewpointSnapshot}>
 | Readonly<{kind:'annotation';name:string;binding:ViewpointBinding;payload:AnnotationPayload}>;
export type ReviewUpdateInput=
 | Readonly<{name:string;payload?:ViewpointSnapshot|AnnotationPayload}>
 | Readonly<{name?:string;payload:ViewpointSnapshot|AnnotationPayload}>;
export type ReviewRecordMetadata=Readonly<{
 id:string;version:number;createdBy:string;updatedBy:string;
 createdAt:string;updatedAt:string;deletedAt:string|null;
 /** PNG belongs to this opaque record id. No external URL or object key is serialized. */
 imageAvailable:boolean;
 /** Opaque server canonical digest; clients do not manufacture an authorization digest. */
 bindingDigest?:string;
 /** When emitted by the server this must equal binding.projectId exactly. */
 projectId?:string;
}>;
export type ReviewRecord=ReviewCreateInput & ReviewRecordMetadata;
/** Metadata-only list item; opening one record fetches its full authorized snapshot separately. */
export type ReviewSummary=Readonly<{
 id:string;kind:ReviewKind;name:string;version:number;createdBy:string;updatedBy:string;
 createdAt:string;updatedAt:string;deletedAt:string|null;imageAvailable:boolean;
 projectId:string;bindingDigest:string;
}>;
export type ReviewCapabilities=Readonly<{read:boolean;create:boolean;edit:boolean;delete:boolean;restore:boolean;attachImage:boolean}>;
export type ReviewAuthorization=Readonly<{
 projectId:string;userId:string;memberId:string;principalKind:'INTERNAL'|'EXTERNAL';
 authVersion:number;expiresAt:string;bindingDigest:string;capabilities:ReviewCapabilities;
}>;
export const ANNOTATION_SCHEMA_VERSION:'bim-viewer-annotation/1';
export const REVIEW_LIMITS:Readonly<{marks:500;pointsPerMark:2000;totalPoints:10000;description:8192;markText:2048;jsonBytes:16777216}>;
/** Default for absent authority or an external share. Never infer permission from UI identity. */
export const NO_REVIEW_CAPABILITIES:Readonly<{read:false;create:false;edit:false;delete:false;restore:false;attachImage:false}>;
export function validateAnnotationPayload(value:unknown,options?:Readonly<{binding?:ViewpointBinding}>):AnnotationPayload;
export function validateAnnotationMarks(value:unknown):readonly AnnotationMark[];
export function validateReviewCreateInput(value:unknown):ReviewCreateInput;
/** Annotation viewpoint/lineage must equal the validated authoritative current record. */
export function validateReviewUpdateInput(value:unknown,currentRecord:ReviewRecord):ReviewUpdateInput;
export function validateReviewRecord(value:unknown,options?:Readonly<{expectedBinding?:ViewpointBinding}>):ReviewRecord;
export function validateReviewSummary(value:unknown,options?:Readonly<{expectedProjectId?:string;expectedBindingDigest?:string}>):ReviewSummary;
/** Validates response shape, not provenance or current authorization. The host/server remains authoritative. */
export function validateReviewAuthorization(value:unknown,options?:Readonly<{expectedProjectId?:string}>):ReviewAuthorization;

export type ReviewReadOptions=Readonly<{signal?:AbortSignal}>;
export type ReviewListOptions=ReviewReadOptions & Readonly<{includeDeleted?:boolean;offset?:number;limit?:number}>;
export type ReviewCreateOptions=ReviewReadOptions & Readonly<{idempotencyKey:string}>;
export type ReviewWriteOptions=ReviewReadOptions & Readonly<{binding:ViewpointBinding;expectedVersion:number}>;
export type ReviewImageWriteOptions=ReviewWriteOptions & Readonly<{idempotencyKey:string}>;
/**
 * Injected by an authenticated platform host. No implementation or local fallback store is supplied.
 * All operations must recheck actual project membership and exact authoritative model bindings.
 * The host owns credentials, expiry checks, optimistic concurrency and idempotency transport.
 * Anonymous/external-share mounts start with NO_REVIEW_CAPABILITIES and do not call these endpoints.
 */
export interface ReviewStore {
 authorize(binding:ViewpointBinding,options?:ReviewReadOptions):Promise<ReviewAuthorization>;
 /** One authoritative authorization plus a server-checked summary list; no cached authority is accepted as input. */
 load?(binding:ViewpointBinding,options?:ReviewListOptions):Promise<Readonly<{authorization:ReviewAuthorization;records:readonly ReviewSummary[]}>>;
 list(binding:ViewpointBinding,options?:ReviewListOptions):Promise<readonly ReviewSummary[]>;
 get(id:string,binding:ViewpointBinding,options?:ReviewReadOptions):Promise<ReviewRecord>;
 create(input:ReviewCreateInput,options:ReviewCreateOptions):Promise<ReviewRecord>;
 update(id:string,input:ReviewUpdateInput,options:ReviewWriteOptions):Promise<ReviewRecord>;
 delete(id:string,options:ReviewWriteOptions):Promise<ReviewRecord>;
 restore(id:string,options:ReviewWriteOptions):Promise<ReviewRecord>;
 /** Accepts only PNG attachments; JSON payloads never carry Blob/base64/image locations. */
 attachImage(id:string,image:Blob,options:ReviewImageWriteOptions):Promise<ReviewRecord>;
 readImage(id:string,binding:ViewpointBinding,options?:ReviewReadOptions):Promise<Blob>;
}
