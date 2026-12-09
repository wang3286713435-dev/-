import {Euler,Vector3} from 'three';

export function quantizeRoamJoystick(dx,dy,radius) {
  if(![dx,dy,radius].every(Number.isFinite)||radius<=0)throw new TypeError('Invalid roaming joystick');
  const extent=Math.min(1,Math.hypot(dx,dy)/radius);
  if(extent<=.18)return {forward:0,strafe:0,x:0,y:0};
  const angle=Math.round(Math.atan2(dy,dx)/(Math.PI/4))*Math.PI/4;
  const x=Math.abs(Math.cos(angle))<1e-12?0:Math.cos(angle),y=Math.abs(Math.sin(angle))<1e-12?0:Math.sin(angle);
  const strength=Math.min(1,(extent-.18)/.82);
  return {forward:-y*strength||0,strafe:x*strength,x:x*extent*radius,y:y*extent*radius};
}

/** Camera motion only. The caller owns input, rendering and Orbit ownership. */
export function createViewerRoamNavigation({camera,target,speedMetersPerSecond=2}={}) {
  if(!camera?.isPerspectiveCamera||!target?.isVector3||!Number.isFinite(speedMetersPerSecond)||speedMetersPerSecond<=0)throw new TypeError('Invalid roaming camera');
  const euler=new Euler(0,0,0,'YXZ'),direction=new Vector3();
  let active=false,height=null,metersPerUnit=null,yaw=0,pitch=0,distance=1,forward=0,strafe=0;
  let speed=speedMetersPerSecond,actualSpeed=0;
  const orient=()=>{
    camera.quaternion.setFromEuler(euler.set(pitch,yaw,0,'YXZ'));
    camera.getWorldDirection(direction);target.copy(camera.position).addScaledVector(direction,distance);
    camera.updateMatrixWorld(true);
  };
  return Object.freeze({
    enter({metersPerUnit:unit}={}) {
      if(active)return false;
      if(!Number.isFinite(unit)||unit<=0)throw new TypeError('Roaming needs a calibrated geometry unit');
      metersPerUnit=unit;height=camera.position.y;distance=Math.max(1/unit,camera.position.distanceTo(target));
      euler.setFromQuaternion(camera.quaternion,'YXZ');yaw=euler.y;pitch=Math.max(-Math.PI/2+.01,Math.min(Math.PI/2-.01,euler.x));
      forward=strafe=actualSpeed=0;active=true;camera.up.set(0,1,0);orient();return true;
    },
    move(value) {
      if(!Number.isFinite(value?.forward)||!Number.isFinite(value?.strafe))throw new TypeError('Invalid roaming movement');
      const length=Math.max(1,Math.hypot(value.forward,value.strafe));forward=value.forward/length;strafe=value.strafe/length;
      if(!forward&&!strafe)actualSpeed=0;
    },
    setSpeed(value){if(!Number.isFinite(value)||value<.2||value>10)throw new RangeError('Roaming speed must be 0.2–10 m/s');speed=value;return speed;},
    look(dx,dy) {
      if(!active||![dx,dy].every(Number.isFinite)||dx===0&&dy===0)return false;
      yaw-=dx*.0025;pitch=Math.max(-Math.PI/2+.01,Math.min(Math.PI/2-.01,pitch-dy*.0025));orient();return true;
    },
    step(seconds) {
      if(!Number.isFinite(seconds)||seconds<0)throw new TypeError('Invalid roaming frame time');
      if(!active||!seconds||!forward&&!strafe)return false;
      // A normal 0.5s frame must still cover 0.5s of travel. Blur/visibility
      // clear input; this ceiling only protects an exceptional long stall.
      const step=Math.min(seconds,1)*speed/metersPerUnit;
      actualSpeed=step*metersPerUnit*Math.hypot(forward,strafe)/seconds;
      camera.position.x+=(Math.cos(yaw)*strafe-Math.sin(yaw)*forward)*step;
      camera.position.z+=(-Math.sin(yaw)*strafe-Math.cos(yaw)*forward)*step;
      camera.position.y=height;orient();return true;
    },
    clearInput(){forward=strafe=actualSpeed=0;},
    exit(){if(!active)return false;active=false;forward=strafe=actualSpeed=0;return true;},
    isMoving:()=>active&&Boolean(forward||strafe),
    getState:()=>Object.freeze({active,lockedHeight:active?height:null,metersPerUnit:active?metersPerUnit:null,speedMetersPerSecond:speed,actualSpeedMetersPerSecond:active?actualSpeed:0,moving:active&&Boolean(forward||strafe)}),
  });
}
