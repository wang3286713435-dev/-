import test from 'node:test';
import assert from 'node:assert/strict';
import {renderViewerShell} from '../src/viewer-shell.mjs';

test('overall and highlight opacity use separate native collapsed disclosures with labelled ranges',()=>{
 const root={innerHTML:'',querySelector:()=>({})};renderViewerShell(root);
 for(const [id,label] of [['model-opacity','整体不透明度上限'],['selection-opacity','选中高亮不透明度']]){
  const pattern=new RegExp('<details[^>]*>[\\s\\S]*?<input[^>]*id="'+id+'"[\\s\\S]*?</details>');
  const disclosure=root.innerHTML.match(pattern)?.[0];assert(disclosure,'missing collapsed '+id);
  assert(!/<details[^>]*\bopen\b/.test(disclosure));assert(disclosure.includes(label));
  assert.match(disclosure,/<summary[^>]*>/);assert(disclosure.includes('aria-label="'+label+'"'));
 }
});
