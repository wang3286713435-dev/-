import test from 'node:test';
import assert from 'node:assert/strict';
import {PerspectiveCamera,Vector3} from 'three';
import {captureCameraPose,hasCameraPoseChanged} from '../src/viewer-camera-pose.mjs';
test('stationary Orbit acknowledgements and equivalent quaternion signs do not request new worker views',()=>{
 const camera=new PerspectiveCamera(42,1,.1,10000);camera.position.set(30,40,20);const target=new Vector3();camera.lookAt(target);
 const previous=captureCameraPose(camera,target);camera.quaternion.set(-camera.quaternion.x,-camera.quaternion.y,-camera.quaternion.z,-camera.quaternion.w);
 assert.equal(hasCameraPoseChanged(previous,captureCameraPose(camera,target)),false);
 camera.position.x+=1e-11;assert.equal(hasCameraPoseChanged(previous,captureCameraPose(camera,target)),false);
 camera.position.x+=.001;assert.equal(hasCameraPoseChanged(previous,captureCameraPose(camera,target)),true);
 camera.position.x=30;camera.aspect=1.5;camera.updateProjectionMatrix();assert.equal(hasCameraPoseChanged(previous,captureCameraPose(camera,target)),true);
});
