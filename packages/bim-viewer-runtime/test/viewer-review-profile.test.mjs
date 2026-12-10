import test from 'node:test';
import assert from 'node:assert/strict';
import {validateViewerReviewProfile} from '../src/viewer-review-profile.mjs';

test('display profile accepts only bounded authoritative names with no credential or image fields',()=>{
 const profile=validateViewerReviewProfile({displayName:'  项目成员  ',username:' company.member '});
 assert.deepEqual(profile,{displayName:'项目成员',username:'company.member'});assert(Object.isFrozen(profile));assert.deepEqual(validateViewerReviewProfile({displayName:' ',username:null}),{displayName:null,username:null});
});

test('profile rejects credentials, private image URLs, input loginName, active properties and unbounded names',()=>{
 const profile={displayName:'成员',username:null};
 for(const value of [{...profile,csrfToken:'must-not-cross'},{...profile,avatarUrl:'https://private.invalid/object'},{...profile,avatar:new Blob(['x'],{type:'image/png'})},{...profile,loginName:'phone-or-input-is-not-authoritative-username'},{...profile,displayName:'a\nb'},{...profile,displayName:'a\u202eb'},{...profile,username:'x'.repeat(257)}])assert.throws(()=>validateViewerReviewProfile(value));
 const active={...profile};Object.defineProperty(active,'displayName',{get(){throw new Error('active getter must not execute');}});assert.throws(()=>validateViewerReviewProfile(active),/账号显示资料无效/);
});
