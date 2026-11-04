import {preparedReceiptDigest} from './trigger-effects.mjs';
/** Pure in-memory transaction simulator. Never opens SQL, Docker, NAS or a socket.
 * Receipts here prove protocol behavior ONLY, not external durable backups.
 */
export function createOwnedTriggerFixture(review,{hook=()=>{},commitAckUnknown=false}={}){
  let state=structuredClone(review.before),receipts=[],mutations=0;
  const token=Symbol('owned-memory-fixture');
  const authorization={scope:'OWNED_ISOLATION',token,operationId:'owned-fixture-operation'};
  const observe=s=>({schemaDigest:review.schemaDigest,triggerInventoryDigest:review.triggerInventoryDigest,snapshot:structuredClone(s)});
  return {
    authorization,
    get state(){return structuredClone(state);}, get receipts(){return structuredClone(receipts);},get mutations(){return mutations;},
    port:{scope:'OWNED_ISOLATION',receiptDurability:'MEMORY_ONLY',
      assertExecutionAuthorized(a){if(a.token!==token)throw new Error('FIXTURE_INVALID_AUTHORIZATION');},
      async transaction(work){
        const staged=structuredClone(state),pending=[];
        try{
          const result=await work({
            async lockAndObserve(){hook('before',staged);return observe(staged);},
            async deleteDirectoryExact(before){
              if(JSON.stringify(staged.directory)!==JSON.stringify(before))return 0;
              mutations++;staged.directory=null;
              if(before.legacy_alias_digest!==null&&!staged.tombstones.length)staged.tombstones.push({
                id:'777',project_id:before.project_id,alias_digest:before.legacy_alias_digest,original_directory_id:before.id,
                tombstoned_at:'2026-11-05 00:00:00',created_at:'2026-11-05 00:00:00'});
              hook('deleted',staged);return 1;
            },
            async observeEffects(){return observe(staged);},
            async deleteTombstoneExact(row){
              if(JSON.stringify(staged.tombstones[0])!==JSON.stringify(row))return 0;
              mutations++;staged.tombstones=[];hook('cleaned',staged);return 1;
            },
            async appendEffectReceipt(receipt){hook('receipt',staged);pending.push(structuredClone(receipt));return {stored:true,durability:'MEMORY_ONLY',preparedReceiptDigest:preparedReceiptDigest(pending.at(-1))};},
          });
          state=staged;receipts.push(...pending);
          if(commitAckUnknown)throw new Error('FIXTURE_COMMIT_ACK_UNKNOWN');
          return {commitAcknowledged:true,receipt:result};
        }catch(error){if(!commitAckUnknown)error.rollbackAcknowledged=true;throw error;}
      },
    },
  };
}
