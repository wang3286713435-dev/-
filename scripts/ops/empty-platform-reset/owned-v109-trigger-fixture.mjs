// Default-off owned-only extension of the independently identity-checked V82 fixture.
// Reduced tables reproduce trigger inputs; this does NOT restore the 195-table schema.
import fs from 'node:fs';
import {createHash} from 'node:crypto';
import {createOwnedTriggerMysqlFixture} from './owned-trigger-mysql-fixture.mjs';
import path from 'node:path';
const sha=s=>createHash('sha256').update(s).digest('hex');
const name=s=>{if(!/^[a-z_][a-z0-9_]*$/.test(s))throw new Error('UNSAFE_PROFILE_NAME');return '`'+s+'`';};
const lit=s=>"CONVERT(X'"+Buffer.from(s).toString('hex')+"' USING utf8mb4) COLLATE utf8mb4_bin";
export function readReviewedV109Profile({directory=process.env.V109_TRIGGER_PROFILE_DIR}={}){
  if(typeof directory!=='string'||!path.isAbsolute(directory))throw new Error('PRIVATE_PROFILE_EVIDENCE_REQUIRED');
  const root=directory+path.sep;
  const body=fs.readFileSync(root+'trigger-profile-fresh-20261105-0535-receipt.json','utf8');
  const review=JSON.parse(fs.readFileSync(root+'v109-trigger-profile-reviewed-20261105.json','utf8'));
  const receipt=JSON.parse(body),rows=receipt.results.triggers.rows;
  if(sha(JSON.stringify(rows))!=='35d52ff69cac20d1b25fdb6bdd298d8c02dc430305b7a74361a1a7f894d57373')throw new Error('PROFILE_ROWS_DIGEST_CHANGED');
  if(receipt.status!=='BOUNDED_QUERIES_COMPLETE'||rows.length!==16||review.triggerCount!==16
    ||new Set(rows.map(r=>r[1])).size!==16||review.orderedMetadataDigest!=='35d52ff69cac20d1b25fdb6bdd298d8c02dc430305b7a74361a1a7f894d57373')throw new Error('UNREVIEWED_PROFILE');
  for(const r of rows){const approved=review.triggers.find(t=>t.name===r[1]);
    if(!approved||approved.table!==r[4]||approved.event!==r[2]||approved.timing!==r[5]||approved.actionOrder!==Number(r[6])
      ||approved.bodySha256!==sha(Buffer.from(r[7],'hex'))||approved.sqlMode!==r[8]
      ||approved.characterSetClient!==r[9]||approved.collationConnection!==r[10]||approved.databaseCollation!==r[11])throw new Error('PROFILE_METADATA_CHANGED');
  }
  return {sourceReceiptSha256:sha(body),orderedMetadataDigest:review.orderedMetadataDigest,rows};
}
export async function createOwnedV109TriggerFixture(){
  if(process.env.OWNED_V109_SQL_WINDOW!=='ROOT_EXCLUSIVE_CONFIRMED')throw new Error('SQL_WINDOW_NOT_CONFIRMED');
  const profile=readReviewedV109Profile(),f=await createOwnedTriggerMysqlFixture();
  try{
    const existing=await f.queryOwned('SELECT TRIGGER_NAME FROM INFORMATION_SCHEMA.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE();');
    for(const [trigger] of existing)await f.queryOwned('DROP TRIGGER '+name(trigger)+';');
    await f.queryOwned(`ALTER TABLE data_nas_directory_records
      ADD legacy_identity_source VARCHAR(32) NOT NULL DEFAULT 'STORED_ID',ADD directory_identity_digest CHAR(64) NULL,
      ADD status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',ADD deleted INT NOT NULL DEFAULT 0,ADD delete_token BIGINT NOT NULL DEFAULT 0,
      ADD relative_path VARCHAR(255) NOT NULL DEFAULT '',ADD parent_relative_path VARCHAR(255) NULL,ADD sort_order INT NOT NULL DEFAULT 0,
      ADD directory_mode VARCHAR(32) NOT NULL DEFAULT 'LEGACY_NAS',ADD root_node INT NOT NULL DEFAULT 0;
      ALTER TABLE data_file_resources ADD project_id BIGINT NOT NULL DEFAULT 7,ADD original_name VARCHAR(255) DEFAULT 'f',
      ADD logical_path VARCHAR(255),ADD deleted INT NOT NULL DEFAULT 0,ADD delete_token BIGINT NOT NULL DEFAULT 0,
      ADD process_status VARCHAR(32) DEFAULT 'READY',ADD logical_quarantine_record_id BIGINT;
      CREATE TABLE data_asset_project_path_mappings(id BIGINT PRIMARY KEY,project_id BIGINT NOT NULL,nas_path VARCHAR(255),enabled INT NOT NULL DEFAULT 1,deleted INT NOT NULL DEFAULT 0,
        FOREIGN KEY(project_id) REFERENCES core_projects(id));
      CREATE TABLE data_nas_quarantine_records(id BIGINT PRIMARY KEY,row_version BIGINT NOT NULL DEFAULT 0,status VARCHAR(32));`);
    const ordered=[...profile.rows].sort((a,b)=>(a[4]+a[2]+a[5]).localeCompare(b[4]+b[2]+b[5])||Number(a[6])-Number(b[6]));
    for(const r of ordered){
      if(!['INSERT','UPDATE','DELETE'].includes(r[2])||!['BEFORE','AFTER'].includes(r[5])||!/^\w+$/.test(r[9])||!/^\w+$/.test(r[10]))throw new Error('INVALID_TRIGGER_METADATA');
      await f.queryOwned(`SET SESSION sql_mode=${lit(r[8])};SET NAMES ${r[9]} COLLATE ${r[10]};`);
      await f.queryOwned(`DELIMITER $$\nCREATE TRIGGER ${name(r[1])} ${r[5]} ${r[2]} ON ${name(r[4])} FOR EACH ROW\n${Buffer.from(r[7],'hex').toString('utf8')}$$\nDELIMITER ;\n`);
    }
    const actual=await f.queryOwned('SELECT TRIGGER_NAME,EVENT_MANIPULATION,EVENT_OBJECT_TABLE,ACTION_TIMING,ACTION_ORDER,HEX(ACTION_STATEMENT),SQL_MODE,CHARACTER_SET_CLIENT,COLLATION_CONNECTION,DATABASE_COLLATION FROM INFORMATION_SCHEMA.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE() ORDER BY TRIGGER_NAME;');
    const expected=[...profile.rows].sort((a,b)=>a[1].localeCompare(b[1])).map(r=>[r[1],r[2],r[4],...r.slice(5)]);
    if(JSON.stringify(actual)!==JSON.stringify(expected)){
      const differences=actual.flatMap((row,i)=>row.flatMap((value,j)=>value===expected[i]?.[j]?[]:[{row:i,field:j,name:row[0],expected:expected[i]?.[j],actual:value}]));
      fs.writeFileSync(process.env.OWNED_V82_EVIDENCE+'/v109-metadata-mismatch.json',JSON.stringify({differences},null,2),{mode:0o600});
      throw new Error('INSTALLED_TRIGGER_METADATA_MISMATCH');
    }
    return {...f,profile:{...profile,rows:undefined,installedCount:actual.length,installedMetadataSha256:sha(JSON.stringify(actual))}};
  }catch(error){await f.close();throw error;}
}
