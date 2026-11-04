// Disposable SQL fixture ONLY. Fixed, already-running, explicitly delegated container.
// Never starts/stops Docker; never accepts arbitrary hosts, schemas or credentials.
import {execFileSync,spawn} from 'node:child_process';
import {randomBytes,createHash} from 'node:crypto';
import fs from 'node:fs';
import {freezeDirectoryDeleteReview,preparedReceiptDigest} from './trigger-effects.mjs';
const container='832c38328d95a863734e47019c2f1bc4d2db609899c8d0562e1e14ad370f4715';
const image='sha256:ccb8f749bb5e59f9f8f03bf7282c7ef27a93a1814a24f0a8a926fb4e19b7fb97';
const serverUuid='b5a89572-d859-11f1-a672-f2127252e056';
const hash=s=>createHash('sha256').update(s).digest('hex');
const ident=s=>{if(!/^[a-z_][a-z0-9_]*$/.test(s))throw new Error('UNSAFE_IDENTIFIER');return '`'+s+'`';};
const literal=v=>v===null?'NULL':`CONVERT(X'${Buffer.from(String(v)).toString('hex')}' USING utf8mb4) COLLATE utf8mb4_bin`;
function assertContainer(){
  const d=JSON.parse(execFileSync('docker',['inspect',container],{encoding:'utf8',timeout:10000,maxBuffer:1024*1024}))[0];
  const ports=d.NetworkSettings.Ports['3306/tcp'];
  if(d.Id!==container||d.Image!==image||d.State.Running!==true||d.HostConfig.RestartPolicy.Name!=='no'
    ||d.Config.Labels?.['com.zhuoyu.owner']!=='nas-current-retirement-20261104'
    ||!ports?.length||ports.some(p=>p.HostIp!=='127.0.0.1'||!/^\d+$/.test(p.HostPort)))throw new Error('UNOWNED_CONTAINER');
  return {container,image,serverUuid,loopbackPorts:ports.map(p=>p.HostPort)};
}
const source=v=>{const base=new URL('../../../backend/delivery-app/src/main/resources/db/migration/',import.meta.url);
  const name=fs.readdirSync(base).find(f=>f.startsWith(`V${v}__`));return fs.readFileSync(new URL(name,base),'utf8');};
function trigger(sql,name){const start=sql.indexOf('CREATE TRIGGER '+name+'\n');if(start<0)throw new Error('TRIGGER_SOURCE_MISSING');
  const rest=sql.slice(start),end=rest.startsWith('CREATE TRIGGER '+name+'\nBEFORE UPDATE ON data_nas_directory_records\nFOR EACH ROW\nSET')?rest.indexOf(';'):
    rest.includes('\nBEGIN\n')&&rest.indexOf('\nBEGIN\n')<rest.indexOf(';')?rest.indexOf('END$$')+3:rest.indexOf(';');
  if(end<0)throw new Error('TRIGGER_SOURCE_INVALID');return rest.slice(0,end);}
export async function createOwnedTriggerMysqlFixture({existingOriginal=undefined,unknownTrigger=false,workspace=false}={}){
  if(process.env.OWNED_V82_MYSQL_TEST!=='1')throw new Error('OWNED_SQL_NOT_ENABLED');
  const identity=assertContainer(),schema='rr_v82_'+randomBytes(10).toString('hex'),owner=randomBytes(32).toString('hex');
  const evidence=process.env.OWNED_V82_EVIDENCE;if(!evidence||!evidence.startsWith('/Users/vc/.zhuoyu-delivery/acceptance/'))throw new Error('OWNED_EVIDENCE_REQUIRED');
  fs.mkdirSync(evidence,{recursive:true,mode:0o700});fs.writeFileSync(evidence+'/'+schema+'-owner.json',JSON.stringify({identity,schema,ownerDigest:owner}),{mode:0o600,flag:'wx'});
  let client=new MysqlSession();const peers=[];let created=false;
  const assertOwner=async()=>{assertContainer();if((await client.query('SELECT @@server_uuid,@@version;'))[0]?.join('|')!==serverUuid+'|8.0.39')throw new Error('SERVER_IDENTITY_CHANGED');
    if(created&&(await client.query(`SELECT owner_digest FROM ${ident(schema)}.owner_marker;`))[0]?.[0]!==owner)throw new Error('OWNER_MARKER_CHANGED');};
  try{
    await assertOwner();
    const schemas=await client.query('SELECT SCHEMA_NAME FROM INFORMATION_SCHEMA.SCHEMATA ORDER BY SCHEMA_NAME;');
    if(schemas.flat().join(',')!=='information_schema,mysql,performance_schema,sys')throw new Error('NONEMPTY_OWNED_SERVER');
    if((await client.query("SELECT ID FROM INFORMATION_SCHEMA.PROCESSLIST WHERE ID<>CONNECTION_ID() AND USER<>'event_scheduler';")).length)throw new Error('OTHER_CONNECTIONS_PRESENT');
    await client.query(`CREATE DATABASE ${ident(schema)} CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
      USE ${ident(schema)};CREATE TABLE owner_marker(owner_digest CHAR(64) PRIMARY KEY);INSERT INTO owner_marker VALUES(${literal(owner)});`);created=true;
    await client.query(`CREATE TABLE core_projects(id BIGINT PRIMARY KEY);INSERT INTO core_projects VALUES(7);
      CREATE TABLE data_nas_directory_records(id BIGINT PRIMARY KEY,project_id BIGINT NOT NULL,parent_id BIGINT NULL,
        legacy_alias_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,row_version BIGINT NOT NULL DEFAULT 0,display_name VARCHAR(255),
        UNIQUE(project_id,id),UNIQUE(project_id,legacy_alias_digest),FOREIGN KEY(project_id) REFERENCES core_projects(id),
        FOREIGN KEY(parent_id) REFERENCES data_nas_directory_records(id));
      CREATE TABLE data_project_storage_workspaces(id BIGINT PRIMARY KEY,project_id BIGINT NOT NULL,namespace_key VARCHAR(64),
        root_directory_id BIGINT NULL,storage_mode VARCHAR(32),deleted INT,directory_projection_state VARCHAR(32),
        directory_projection_completed_at TIMESTAMP NULL,row_version BIGINT NOT NULL,KEY(project_id),
        FOREIGN KEY(project_id) REFERENCES core_projects(id),FOREIGN KEY(root_directory_id) REFERENCES data_nas_directory_records(id));
      CREATE TABLE data_collaboration_file_tasks(id BIGINT PRIMARY KEY,project_id BIGINT NOT NULL,target_directory_id BIGINT NULL,
        FOREIGN KEY(project_id,target_directory_id) REFERENCES data_nas_directory_records(project_id,id));
      CREATE TABLE data_collaboration_file_task_items(id BIGINT PRIMARY KEY,project_id BIGINT NOT NULL,task_id BIGINT,ordinal INT,resource_type VARCHAR(24),
        source_file_id BIGINT,source_directory_id BIGINT,result_directory_id BIGINT,source_revision_id BIGINT,source_checksum VARCHAR(64),
        source_size_bytes BIGINT,relative_path VARCHAR(100),expected_row_version BIGINT,
        FOREIGN KEY(project_id,source_directory_id) REFERENCES data_nas_directory_records(project_id,id),
        FOREIGN KEY(project_id,result_directory_id) REFERENCES data_nas_directory_records(project_id,id));
      CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,logical_directory_id BIGINT,
        FOREIGN KEY(logical_directory_id) REFERENCES data_nas_directory_records(id));
      CREATE TABLE data_file_upload_entries(id BIGINT PRIMARY KEY,target_directory_id BIGINT,
        FOREIGN KEY(target_directory_id) REFERENCES data_nas_directory_records(id));
      CREATE TABLE effect_probe(id BIGINT PRIMARY KEY,source_id BIGINT);
      CREATE TABLE effect_receipts(operation_id VARCHAR(128) PRIMARY KEY,prepared_digest CHAR(64) NOT NULL,receipt JSON NOT NULL);`);
    const v82=source(82),table=v82.slice(v82.indexOf('CREATE TABLE data_legacy_directory_identity_tombstones'),v82.indexOf('CREATE TABLE data_legacy_directory_projection_jobs')).trim();
    await client.query(table);
    const definitions=[trigger(v82,'trg_v82_directory_alias_delete_tombstone'),trigger(v82,'trg_v82_directory_projection_delete_stale'),
      trigger(v82,'trg_v82_workspace_projection_update_stale'),trigger(source(97),'trg_v97_directory_row_version'),
      trigger(source(98),'trg_v98_file_task_item_snapshot_immutable')];
    for(const definition of definitions)await client.query('DELIMITER $$\n'+definition+'$$\nDELIMITER ;\n');
    if(unknownTrigger)await client.query('CREATE TRIGGER fixture_unknown AFTER DELETE ON data_nas_directory_records FOR EACH ROW INSERT INTO effect_probe VALUES(OLD.id,OLD.id);');
    await client.query(`INSERT INTO data_nas_directory_records VALUES(1,7,NULL,${literal('a'.repeat(64))},0,'自建隔离目录');`);
    if(existingOriginal!==undefined)await client.query(`INSERT INTO data_legacy_directory_identity_tombstones(project_id,alias_digest,original_directory_id) VALUES(7,${literal('a'.repeat(64))},${literal(existingOriginal)});`);
    if(workspace)await client.query("INSERT INTO data_project_storage_workspaces VALUES(1,7,'owned-namespace',NULL,'LEGACY_HYBRID',0,'READY','2026-01-01',0);");
    const columns={};
    for(const table of ['data_nas_directory_records','data_legacy_directory_identity_tombstones','data_project_storage_workspaces']){
      columns[table]=(await client.query(`SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=${literal(schema)} AND TABLE_NAME=${literal(table)} ORDER BY ORDINAL_POSITION;`)).flat();
    }
    const readRows=async(c,table,where,lock=false)=>{
      const expressions=columns[table].flatMap(k=>[literal(k),`CAST(${ident(k)} AS CHAR CHARACTER SET utf8mb4)`]);
      return (await c.query(`SELECT HEX(JSON_OBJECT(${expressions.join(',')})) FROM ${ident(table)} WHERE ${where} ORDER BY id${lock?' FOR UPDATE':''};`)).map(r=>JSON.parse(Buffer.from(r[0],'hex').toString()));
    };
    const pins=async()=>({
      schemaDigest:hash(JSON.stringify(await client.query(`SELECT TABLE_NAME,COLUMN_NAME,COLUMN_TYPE,IS_NULLABLE,COALESCE(COLUMN_DEFAULT,'<NULL>'),EXTRA FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=${literal(schema)} ORDER BY TABLE_NAME,ORDINAL_POSITION;`))+
        JSON.stringify(await client.query(`SELECT TABLE_NAME,COLUMN_NAME,COALESCE(REFERENCED_TABLE_NAME,''),COALESCE(REFERENCED_COLUMN_NAME,'') FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA=${literal(schema)} ORDER BY TABLE_NAME,CONSTRAINT_NAME,ORDINAL_POSITION;`))),
      triggerInventoryDigest:hash(JSON.stringify(await client.query(`SELECT TRIGGER_NAME,ACTION_TIMING,EVENT_MANIPULATION,ACTION_ORDER,HEX(ACTION_STATEMENT),SQL_MODE FROM INFORMATION_SCHEMA.TRIGGERS WHERE TRIGGER_SCHEMA=${literal(schema)} ORDER BY TRIGGER_NAME;`))),
    });
    const snapshot=async(lock=false)=>{
      const directory=(await readRows(client,'data_nas_directory_records','id=1',lock))[0]??null;
      const tombstones=await readRows(client,'data_legacy_directory_identity_tombstones',`project_id=7 AND alias_digest=${literal('a'.repeat(64))}`,lock);
      const children=await readRows(client,'data_nas_directory_records','parent_id=1',lock);
      const workspaces=await readRows(client,'data_project_storage_workspaces','project_id=7',lock);
      const incomingRefs=[];
      for(const [table,where] of [['data_collaboration_file_tasks','target_directory_id=1'],['data_collaboration_file_task_items','source_directory_id=1 OR result_directory_id=1'],['data_file_resources','logical_directory_id=1'],['data_file_upload_entries','target_directory_id=1']]){
        const rows=await client.query(`SELECT id FROM ${ident(table)} WHERE ${where}${lock?' FOR UPDATE':''};`);for(const [id] of rows)incomingRefs.push({table,id});
      }
      const unexpectedEffects=(await client.query('SELECT id,source_id FROM effect_probe ORDER BY id;')).map(([id,source_id])=>({table:'effect_probe',id,source_id}));
      for(const row of await readRows(client,'data_legacy_directory_identity_tombstones',`NOT (project_id=7 AND alias_digest=${literal('a'.repeat(64))})`,lock))unexpectedEffects.push({table:'unexpected_tombstone',...row});
      return {directory,tombstones,children,workspaces,incomingRefs,unexpectedEffects};
    };
    const exact=async(table,row)=>{return Number((await client.query(`DELETE FROM ${ident(table)} WHERE ${Object.entries(row).map(([k,v])=>`BINARY ${ident(k)} <=> BINARY ${literal(v)}`).join(' AND ')};SELECT ROW_COUNT();`))[0][0]);};
    const token=Symbol('isolated-v82-sql');let afterLock=async()=>{},loseCommitAck=false,failAfterReceipt=false;
    const port={scope:'OWNED_ISOLATION',receiptDurability:'SQL_TRANSACTIONAL_RECORD',
      assertExecutionAuthorized(a){if(a.token!==token)throw new Error('INVALID_OWNED_AUTHORIZATION');},
      async transaction(work){await assertOwner();await client.query('SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ;START TRANSACTION;');let committed=false;
        try{const receipt=await work({
          async lockAndObserve(){const observed={...await pins(),snapshot:await snapshot(true)};await afterLock();return observed;},
          deleteDirectoryExact:r=>exact('data_nas_directory_records',r),
          async observeEffects(){return {...await pins(),snapshot:await snapshot(true)};},
          deleteTombstoneExact:r=>exact('data_legacy_directory_identity_tombstones',r),
          async appendEffectReceipt(r,expectedDigest){await client.query(`INSERT INTO effect_receipts VALUES(${literal(r.operationId)},${literal(expectedDigest)},${literal(JSON.stringify(r))});`);
            const saved=(await client.query(`SELECT prepared_digest,HEX(receipt) FROM effect_receipts WHERE operation_id=${literal(r.operationId)};`))[0];
            if(saved?.[0]!==expectedDigest||preparedReceiptDigest(JSON.parse(Buffer.from(saved[1],'hex').toString()))!==expectedDigest)throw new Error('SQL_RECEIPT_READBACK_MISMATCH');
            if(failAfterReceipt)throw new Error('FIXTURE_FAILURE_AFTER_SQL_RECEIPT');return {stored:true,durability:'SQL_TRANSACTIONAL_RECORD',preparedReceiptDigest:saved[0]};},
        });await client.query('COMMIT;');committed=true;if(loseCommitAck)throw new Error('SIMULATED_ACK_LOSS_AFTER_REAL_COMMIT');return {commitAcknowledged:true,receipt};
        }catch(e){if(!committed){try{await client.query('ROLLBACK;');e.rollbackAcknowledged=true;}catch{}}throw e;}
      },
    };
    const openPeer=async()=>{await assertOwner();const peer=new MysqlSession();peers.push(peer);await peer.query(`USE ${ident(schema)};SET SESSION innodb_lock_wait_timeout=1;`);return peer;};
    return {identity,schema,port,sourceHashes:{V82:hash(v82),V97:hash(source(97)),V98:hash(source(98))},
      authorization:{scope:'OWNED_ISOLATION',token,operationId:'owned_sql_'+randomBytes(8).toString('hex')},
      async review(){return freezeDirectoryDeleteReview({...await pins(),columnNames:columns.data_nas_directory_records,before:await snapshot()});},
      setOptions(options){afterLock=options.afterLock??afterLock;loseCommitAck=options.loseCommitAck??loseCommitAck;failAfterReceipt=options.failAfterReceipt??failAfterReceipt;},
      openPeer,
      async readback(){const c=await openPeer();try{return {directoryRows:await c.query('SELECT id FROM data_nas_directory_records ORDER BY id;'),
        tombstones:await readRows(c,'data_legacy_directory_identity_tombstones','1=1'),effects:await c.query('SELECT * FROM effect_probe;'),
        receipts:(await c.query('SELECT prepared_digest,HEX(receipt) FROM effect_receipts ORDER BY operation_id;')).map(r=>({digest:r[0],body:JSON.parse(Buffer.from(r[1],'hex').toString())}))};}finally{await c.close();}},
      async queryOwned(sql){await assertOwner();return client.query(sql);},
      async close(){for(const p of peers)await p.close();if(client.dead){await client.close();client=new MysqlSession();}await assertOwner();await client.query(`DROP DATABASE ${ident(schema)};`);created=false;
        const remainingSchemas=await client.query('SELECT SCHEMA_NAME FROM INFORMATION_SCHEMA.SCHEMATA ORDER BY SCHEMA_NAME;');
        const others=await client.query("SELECT ID,DB FROM INFORMATION_SCHEMA.PROCESSLIST WHERE ID<>CONNECTION_ID() AND USER<>'event_scheduler';");
        await client.close();return {schema,dropped:!remainingSchemas.flat().includes(schema),remainingSchemas:remainingSchemas.flat(),otherConnections:others,containerStopped:false};},
    };
  }catch(error){try{if(created){await assertOwner();await client.query(`DROP DATABASE ${ident(schema)};`);}}finally{for(const p of peers)await p.close();await client.close();}throw error;}
}

// Bounded persistent CLI session adapted from main owned-mysql-fixture; password remains inside container env.
class MysqlSession {
  constructor(account=null){
    const base=['exec','-i',...(account?['-e','MYSQL_PWD','-e','RESET_PEER_USER']:[]),container,'sh','-c'];
    this.child=spawn('docker',[...base,account
      ?'exec mysql -u"$RESET_PEER_USER" --default-character-set=utf8mb4 --batch --raw --silent --skip-column-names --unbuffered'
      :'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 --batch --raw --silent --skip-column-names --unbuffered'],
    {stdio:['pipe','pipe','pipe'],env:account?{...process.env,MYSQL_PWD:account.password,RESET_PEER_USER:account.user}:process.env});
    this.buffer='';this.pending=null;this.dead=false;
    this.child.stderr.on('data',bytes=>{const code=bytes.toString('utf8').match(/\bERROR ([0-9]{1,5}) \([A-Z0-9]{5}\)/)?.[1];
      if(code)this.mysqlErrorCode=code;});
    this.child.stdout.setEncoding('utf8');
    this.child.stdout.on('data',data=>{
      this.buffer+=data;
      if(this.buffer.length>16*1024*1024){this.fail();return;}
      let index;
      while((index=this.buffer.indexOf('\n'))>=0){
        const line=this.buffer.slice(0,index).replace(/\r$/,'');this.buffer=this.buffer.slice(index+1);
        if(!this.pending){this.fail();return;}
        if(line===this.pending.marker){const request=this.pending;this.pending=null;clearTimeout(request.timer);request.resolve(request.rows);}
        else this.pending.rows.push(line.split('\t'));
      }
    });
    this.child.on('error',()=>this.fail());this.child.on('exit',()=>this.fail());
    this.child.stdin.on('error',()=>this.fail());
  }
  query(sql){
    return new Promise((resolve,reject)=>{
      if(this.dead||this.pending){reject(new Error('OWNED_MYSQL_SESSION_UNAVAILABLE'));return;}
      const marker='RESET_END_'+randomBytes(16).toString('hex');
      const timer=setTimeout(()=>this.fail(),15000);
      this.pending={marker,resolve,reject,timer,rows:[]};
      this.child.stdin.write(sql+`\nSELECT '${marker}';\n`);
    });
  }
  fail(){this.dead=true;if(this.pending){clearTimeout(this.pending.timer);this.pending.reject(new Error('OWNED_MYSQL_QUERY_FAILED'
    +(this.mysqlErrorCode?'_'+this.mysqlErrorCode:'')));this.pending=null;}}
  async close(){
    this.dead=true;this.child.stdin.end();
    if(this.child.exitCode!==null)return;
    await new Promise(resolve=>{
      const timer=setTimeout(()=>{this.child.kill('SIGTERM');resolve();},3000);
      this.child.once('exit',()=>{clearTimeout(timer);resolve();});
    });
  }
}
