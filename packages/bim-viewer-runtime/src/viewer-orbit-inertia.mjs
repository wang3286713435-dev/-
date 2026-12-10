/** Clear OrbitControls' pending angular/pan deltas through its public update
 * API while retaining the current view. Call after claiming input ownership;
 * the host suppresses transient change notifications during this synchronous
 * drain. No private OrbitControls fields are read or modified. */
export function clearViewerOrbitInertia(controls,camera) {
  if(controls?.enableDamping!==true||typeof controls.update!=='function'||!controls.target?.clone
    ||!camera?.position?.clone||!camera.quaternion?.clone)return false;
  const position=camera.position.clone(),quaternion=camera.quaternion.clone(),target=controls.target.clone();
  const zoom=camera.zoom,damping=controls.enableDamping,autoRotate=controls.autoRotate;
  const restore=()=>{
    camera.position.copy(position);camera.quaternion.copy(quaternion);controls.target.copy(target);
    if(typeof zoom==='number')camera.zoom=zoom;
    camera.updateProjectionMatrix?.();camera.updateMatrixWorld?.(true);
  };
  controls.enableDamping=false;controls.autoRotate=false;
  try {
    controls.update();restore();
    // Synchronize the controller's public view to the restored pose after the
    // pending movement has been consumed, so release cannot revive that tail.
    controls.update();return true;
  } finally {restore();controls.enableDamping=damping;controls.autoRotate=autoRotate;}
}
