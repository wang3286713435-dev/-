import test from 'node:test';
import assert from 'node:assert/strict';
import {PerspectiveCamera,Vector3} from 'three';
import {createViewerRoamNavigation,quantizeRoamJoystick} from '../src/viewer-roam-navigation.mjs';

test('walking follows the current heading at a slow metric speed while preserving the starting height',()=>{
  const camera=new PerspectiveCamera(),target=new Vector3(0,0,-10);
  camera.position.set(0,3,0);camera.lookAt(target);
  const nav=createViewerRoamNavigation({camera,target,speedMetersPerSecond:.8});nav.enter({metersPerUnit:1});
  nav.move({forward:1,strafe:0});for(let i=0;i<10;i++)nav.step(.1);
  assert.equal(camera.position.y,3);assert(Math.abs(camera.position.z+.8)<1e-10);
  assert(Math.abs(camera.position.x)<1e-10);assert.equal(nav.getState().active,true);
  nav.exit();const position=camera.position.clone();nav.step(.1);assert(camera.position.equals(position));
});

test('the joystick has a quiet centre and eight snapped directions with bounded diagonal speed',()=>{
  assert.deepEqual(quantizeRoamJoystick(2,2,50),{forward:0,strafe:0,x:0,y:0});
  for(let i=0;i<8;i++){
    const angle=i*Math.PI/4,dx=Math.cos(angle)*80,dy=Math.sin(angle)*80,move=quantizeRoamJoystick(dx,dy,50);
    assert(Math.abs(Math.hypot(move.forward,move.strafe)-1)<1e-10);
    assert(Math.abs(move.strafe-Math.cos(angle))<1e-10);assert(Math.abs(move.forward+Math.sin(angle))<1e-10);
    assert(Math.hypot(move.x,move.y)<=50+1e-10);
  }
  const almostRight=quantizeRoamJoystick(50,8,50);assert.equal(almostRight.forward,0);assert.equal(almostRight.strafe,1);
});

test('metric scaling, diagonal normalization and looking up cannot accelerate walking or change Y',()=>{
  const camera=new PerspectiveCamera(),target=new Vector3(0,1200,-1000);camera.position.set(0,1200,0);camera.lookAt(target);
  const nav=createViewerRoamNavigation({camera,target,speedMetersPerSecond:.8});nav.enter({metersPerUnit:.001});nav.move({forward:1,strafe:1});nav.look(0,-10000);
  const start=camera.position.clone();for(let i=0;i<40;i++)nav.step(.025);
  assert(Math.abs(start.distanceTo(camera.position)-800)<1e-8);assert.equal(camera.position.y,1200);
  nav.clearInput();const end=camera.position.clone();assert.equal(nav.step(.1),false);assert(camera.position.equals(end));
  nav.exit();assert.throws(()=>nav.enter({metersPerUnit:0}),/unit/);
});

test('default and adjustable metric speed remain accurate through a normal low-FPS frame',()=>{
  const camera=new PerspectiveCamera(),target=new Vector3(0,3,-10);camera.position.set(0,3,0);camera.lookAt(target);
  const nav=createViewerRoamNavigation({camera,target});nav.enter({metersPerUnit:1});nav.move({forward:1,strafe:0});
  assert.equal(nav.getState().speedMetersPerSecond,2);nav.step(.5);assert(Math.abs(camera.position.z+1)<1e-10);
  assert.equal(nav.getState().actualSpeedMetersPerSecond,2);
  nav.setSpeed(4);nav.step(.5);assert(Math.abs(camera.position.z+3)<1e-10);assert.equal(nav.getState().actualSpeedMetersPerSecond,4);
  assert.throws(()=>nav.setSpeed(0),/speed/i);assert.equal(nav.getState().speedMetersPerSecond,4);
  nav.clearInput();assert.equal(nav.getState().actualSpeedMetersPerSecond,0);nav.exit();
});
