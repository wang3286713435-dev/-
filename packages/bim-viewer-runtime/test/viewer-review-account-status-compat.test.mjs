import test from 'node:test';
import assert from 'node:assert/strict';
import {postViewerReviewAccountStatus} from '../../../workers/bim-fragments-worker/viewer-preview/review-bridge/account-status-messages.mjs';
import {VIEWER_REVIEW_BRIDGE_PROTOCOL} from '../src/viewer-review-bridge.mjs';

test('an already-open strict three-field host receives project access even when profile arrives before enter',()=>{
 const profile=Object.freeze({displayName:'真实项目成员',username:'official.member'}),messages=[],legacyStates=[];let currentState=null;
 const port={postMessage(message){
  messages.push(message);if(message.protocol!==VIEWER_REVIEW_BRIDGE_PROTOCOL||message.type!=='account-status')return;
  // The published 4573 host accepts exactly these original three fields.
  const keys=['status','projectId','projectAccess'];if(Object.keys(message.state).length===keys.length&&keys.every(key=>Object.hasOwn(message.state,key)))legacyStates.push(message.state);
  // The current host also accepts the strictly scoped optional profile extension.
  currentState=message.state;
 }};
 postViewerReviewAccountStatus(port,{status:'authenticated',projectId:'844',projectAccess:'unknown',profile});
 postViewerReviewAccountStatus(port,{status:'authenticated',projectId:'844',projectAccess:'allowed',profile});
 assert.deepEqual(legacyStates.map(state=>state.projectAccess),['unknown','allowed']);assert.equal(legacyStates.at(-1).projectId,'844');assert.equal(messages.length,4);assert.deepEqual(messages.map(message=>Object.hasOwn(message.state,'profile')),[false,true,false,true]);assert.equal(currentState.projectAccess,'allowed');assert.deepEqual(currentState.profile,profile,'legacy-first must not erase the newer host profile at the end of the batch');
 postViewerReviewAccountStatus(port,{status:'guest',projectId:'844',projectAccess:'unknown'});assert.equal(messages.length,5,'a state without profile is sent once');assert.equal(legacyStates.at(-1).status,'guest');assert.equal(currentState.profile,undefined);
});
