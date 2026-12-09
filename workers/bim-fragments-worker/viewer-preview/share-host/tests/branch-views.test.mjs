import assert from 'node:assert/strict';
import test from 'node:test';
import {shareLink} from '../frontend/assets/branch-views.mjs';

const base='https://viewer-preview.zhuoyusmart.top/p/beam/';
const id='a'.repeat(32);
test('a copied link must point to the matching child of this exact share',()=>{
  const url=new URL('b/'+id+'/?share='+('x'.repeat(43)),base);
  assert.equal(shareLink(url.href,id,base),url.href);
  for(const invalid of [base+'?share=parent',url.href.replace(id,'b'.repeat(32)),url.href.replace('.top/','.example/'),url.origin+url.pathname]){
    assert.throws(()=>shareLink(invalid,id,base));
  }
});
