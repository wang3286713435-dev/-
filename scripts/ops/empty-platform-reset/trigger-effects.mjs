// V82 directory-delete effects only. No SQL client, endpoint, or production adapter.
import {createHash} from 'node:crypto';
const fail=code=>{throw new Error(code);};
const digest=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value);
const id=value=>typeof value==='string'&&/^[1-9][0-9]{0,19}$/.test(value)&&BigInt(value)<=9223372036854775807n;
const canonical=value=>JSON.stringify(sort(value));
/** Canonical semantic JSON digest; not the raw MySQL binary JSON byte hash. */
export const preparedReceiptDigest=value=>createHash('sha256').update(canonical(value)).digest('hex');
function sort(value){return Array.isArray(value)?value.map(sort):value&&typeof value==='object'
  ?Object.fromEntries(Object.keys(value).sort().map(k=>[k,sort(value[k])])):value;}
function freeze(value){if(value&&typeof value==='object'){Object.values(value).forEach(freeze);Object.freeze(value);}return value;}
const tombstoneColumns=['id','project_id','alias_digest','original_directory_id','tombstoned_at','created_at'];
function row(value,columns){
  if(!value||Object.getPrototypeOf(value)!==Object.prototype||canonical(Object.keys(value).sort())!==canonical([...columns].sort())
    ||Object.values(value).some(v=>v!==null&&(typeof v!=='string'||v.length>65536)))fail('TRIGGER_EFFECT_INCOMPLETE_ROW');
}
function stableSnapshot(snapshot){
  if(!snapshot||['tombstones','children','workspaces','incomingRefs','unexpectedEffects'].some(k=>!Array.isArray(snapshot[k])))fail('TRIGGER_EFFECT_INVALID_SNAPSHOT');
  if(snapshot.children.length)fail('TRIGGER_EFFECT_NON_LEAF');
  if(snapshot.incomingRefs.length)fail('TRIGGER_EFFECT_INCOMING_REFERENCE');
  if(snapshot.workspaces.length)fail('TRIGGER_EFFECT_WORKSPACE_PRESENT');
  if(snapshot.unexpectedEffects.length)fail('TRIGGER_EFFECT_UNKNOWN_EFFECT');
  if(snapshot.tombstones.length>1)fail('TRIGGER_EFFECT_NATURAL_KEY_COLLISION');
}
function tombstone(value,identity){
  row(value,tombstoneColumns);
  if(!id(value.id)||value.project_id!==identity.project_id||value.alias_digest!==identity.legacy_alias_digest
    ||(value.original_directory_id!==null&&!id(value.original_directory_id))
    ||!value.tombstoned_at||!value.created_at)fail('TRIGGER_EFFECT_INVALID_TOMBSTONE');
}
export function freezeDirectoryDeleteReview(input){
  if(!input||!digest(input.schemaDigest)||!digest(input.triggerInventoryDigest)||!Array.isArray(input.columnNames)
    ||input.columnNames.length>128||new Set(input.columnNames).size!==input.columnNames.length
    ||input.columnNames.some(c=>typeof c!=='string'||!/^[_a-z0-9]+$/.test(c)))fail('TRIGGER_EFFECT_INVALID_REVIEW');
  for(const c of ['id','project_id','parent_id','legacy_alias_digest','row_version'])if(!input.columnNames.includes(c))fail('TRIGGER_EFFECT_INCOMPLETE_ROW');
  stableSnapshot(input.before);row(input.before.directory,input.columnNames);
  const d=input.before.directory;
  if(!id(d.id)||!id(d.project_id)||(d.parent_id!==null&&!id(d.parent_id))
    ||(d.legacy_alias_digest!==null&&!digest(d.legacy_alias_digest))||!/^\d+$/.test(d.row_version??''))fail('TRIGGER_EFFECT_INVALID_DIRECTORY');
  for(const t of input.before.tombstones)tombstone(t,d);
  if(d.legacy_alias_digest===null&&input.before.tombstones.length)fail('TRIGGER_EFFECT_UNEXPECTED_TOMBSTONE');
  const review={format:'V82_DIRECTORY_DELETE_EFFECT_V1',schemaDigest:input.schemaDigest,
    triggerInventoryDigest:input.triggerInventoryDigest,columnNames:[...input.columnNames].sort(),
    before:structuredClone(input.before),executionAuthorized:false};
  return freeze({...review,reviewDigest:createHash('sha256').update(canonical(review)).digest('hex')});
}
/**
 * Trusted adapter contract (NOT implemented for production):
 * - OWNED_ISOLATION only; assertExecutionAuthorized verifies an opaque capability.
 * - transaction holds one connection and one transaction; all failures roll back.
 * - lockAndObserve locks full directory row, natural-key tombstone/gap, every
 *   incoming-reference range (not just children), and project workspace range.
 *   Fresh schema/complete trigger-inventory digests must equal the reviewed pins.
 * - observeEffects uses that same transaction and reports extra effects. Pins
 *   cover trigger bodies, ordering, generated/on-update columns, and FK behavior;
 *   comparing only trigger names is insufficient. Never disable FKs/triggers.
 * - delete*Exact compares the COMPLETE passed before-image, null-safely, and
 *   must return exactly one affected row. No wildcard project cleanup.
 * - appendEffectReceipt stores the complete receipt in this transaction before
 *   COMMIT; return preparedReceiptDigest after readback validation. This hashes
 *   canonical semantic JSON, not MySQL binary JSON bytes. MEMORY_ONLY is simulation, SQL_TRANSACTIONAL_RECORD is not proof of
 *   an external backup. Adapter must supply separate durable backup proof later.
 * - return {commitAcknowledged:true,receipt:callbackResult} only after COMMIT ACK.
 *   On failure, rollbackAcknowledged=true only after confirmed rollback. Unknown
 *   COMMIT must never set that flag; caller reconciles operationId, never retries.
 */
export async function executeReviewedDirectoryDelete(review,port,authorization){
  if(!authorization||authorization.scope!=='OWNED_ISOLATION'||port?.scope!=='OWNED_ISOLATION')fail('TRIGGER_EFFECT_EXECUTION_NOT_AUTHORIZED');
  if(typeof authorization.operationId!=='string'||!/^[-_a-zA-Z0-9]{1,128}$/.test(authorization.operationId))fail('TRIGGER_EFFECT_INVALID_OPERATION');
  const frozen=freezeDirectoryDeleteReview(review);
  if(frozen.reviewDigest!==review.reviewDigest)fail('TRIGGER_EFFECT_REVIEW_CHANGED');
  for(const method of ['assertExecutionAuthorized','transaction'])if(typeof port[method]!=='function')fail('TRIGGER_EFFECT_INVALID_PORT');
  await port.assertExecutionAuthorized(authorization,frozen.reviewDigest);
  const receipt={format:'V82_DIRECTORY_DELETE_RECEIPT_V1',operationId:authorization.operationId,
    reviewDigest:frozen.reviewDigest,schemaDigest:frozen.schemaDigest,triggerInventoryDigest:frozen.triggerInventoryDigest,
    before:structuredClone(frozen.before),observations:[],createdTombstones:[],removedTombstones:[],retainedPreexisting:[],
    productionExecutionAuthorized:false,receiptDurability:null,outcome:'STARTED'};
  const d=frozen.before.directory;
  const identity={project_id:d.project_id,id:d.id,legacy_alias_digest:d.legacy_alias_digest};
  const observe=(value,phase)=>{
    // Keep even a rejected observation for forensic/reconciliation use.
    receipt.observations.push({phase,value:structuredClone(value)});
    if(value?.schemaDigest!==frozen.schemaDigest||value?.triggerInventoryDigest!==frozen.triggerInventoryDigest)fail('TRIGGER_EFFECT_SOURCE_DRIFT');
    stableSnapshot(value.snapshot);return value.snapshot;
  };
  try{
    const result=await port.transaction(async tx=>{
      for(const m of ['lockAndObserve','deleteDirectoryExact','observeEffects','deleteTombstoneExact','appendEffectReceipt'])
        if(typeof tx[m]!=='function')fail('TRIGGER_EFFECT_INVALID_PORT');
      const before=observe(await tx.lockAndObserve(identity,frozen.columnNames),'LOCKED_BEFORE');
      if(canonical(before)!==canonical(frozen.before))fail('TRIGGER_EFFECT_BEFORE_CHANGED');
      if(await tx.deleteDirectoryExact(structuredClone(d))!==1)fail('TRIGGER_EFFECT_DIRECTORY_DELETE_COUNT');
      const after=observe(await tx.observeEffects(identity),'AFTER_DIRECTORY_DELETE');
      if(after.directory!==null)fail('TRIGGER_EFFECT_DIRECTORY_REMAINS');
      if(frozen.before.tombstones.length){
        // A NULL/different original_directory_id is not foreign ownership. The
        // project + alias is the natural key; preserve any frozen existing row.
        if(canonical(after.tombstones)!==canonical(frozen.before.tombstones))fail('TRIGGER_EFFECT_EXISTING_TOMBSTONE_CHANGED');
        receipt.retainedPreexisting=structuredClone(after.tombstones);
      }else if(d.legacy_alias_digest!==null){
        if(after.tombstones.length!==1)fail('TRIGGER_EFFECT_EXPECTED_INSERT_MISSING');
        const created=after.tombstones[0];tombstone(created,d);
        if(created.original_directory_id!==d.id)fail('TRIGGER_EFFECT_INSERT_IDENTITY_MISMATCH');
        receipt.createdTombstones.push(structuredClone(created));
        if(await tx.deleteTombstoneExact(structuredClone(created))!==1)fail('TRIGGER_EFFECT_TOMBSTONE_DELETE_COUNT');
        receipt.removedTombstones.push(structuredClone(created));
      }else if(after.tombstones.length)fail('TRIGGER_EFFECT_UNEXPECTED_TOMBSTONE');
      const final=observe(await tx.observeEffects(identity),'AFTER_EFFECT_CLEANUP');
      if(final.directory!==null||canonical(final.tombstones)!==canonical(frozen.before.tombstones))fail('TRIGGER_EFFECT_AFTER_MISMATCH');
      receipt.outcome='PREPARED';
      receipt.projectResetComplete=false; // Other rows, including retained collisions, remain main's responsibility.
      receipt.receiptDurability=port.receiptDurability;
      if(!['MEMORY_ONLY','SQL_TRANSACTIONAL_RECORD'].includes(receipt.receiptDurability))fail('TRIGGER_EFFECT_RECEIPT_DURABILITY_UNKNOWN');
      const prepared=structuredClone(receipt),preparedDigest=preparedReceiptDigest(prepared);
      // Set reconciliation identity before awaiting SQL ACK, including unknown write outcome.
      receipt.preparedReceiptDigest=preparedDigest;receipt.storedReceiptObservationCount=prepared.observations.length;
      const ack=await tx.appendEffectReceipt(prepared,preparedDigest);
      if(ack?.stored!==true||ack.durability!==receipt.receiptDurability||ack.preparedReceiptDigest!==preparedDigest)fail('TRIGGER_EFFECT_RECEIPT_NOT_STORED');
      // Receipt storage itself may not have changed reviewed business state.
      const stored=observe(await tx.observeEffects(identity),'AFTER_RECEIPT_STORE');
      if(canonical(stored)!==canonical(final))fail('TRIGGER_EFFECT_RECEIPT_SIDE_EFFECT');
      return structuredClone(receipt);
    });
    if(result?.commitAcknowledged!==true||canonical(result.receipt)!==canonical(receipt))fail('TRIGGER_EFFECT_COMMIT_ACK_UNKNOWN');
    receipt.outcome='COMMITTED';return freeze(receipt);
  }catch(error){
    receipt.outcome=error.rollbackAcknowledged===true?'ROLLED_BACK':'OUTCOME_UNKNOWN';
    receipt.failureCode=error.message;error.effectReceipt=freeze(structuredClone(receipt));throw error;
  }
}
