/** Budget display resolution and SDK screen-size LOD, never source geometry. */
export function resolveViewerRenderBudget({width,height,devicePixelRatio=1,triangleCount=0,geometryCount=0,mobile=false,roaming=false,loading=false}={}){
 if(![width,height,devicePixelRatio].every(value=>Number.isFinite(value)&&value>0))throw new TypeError('Finite display dimensions required');
 const large=triangleCount>=4000000||geometryCount>=20000;
 const ceiling=mobile?1.25:2;
 const pixels=loading?(mobile?450000:750000):large?(mobile?(roaming?450000:600000):(roaming?600000:1000000)):Infinity;
 return Object.freeze({profile:loading?'BOOTSTRAP_BALANCED':large?(roaming?'ROAM_BALANCED':'BALANCED_LARGE_SCENE'):'DETAIL',
  pixelRatio:Math.min(devicePixelRatio,ceiling,Math.sqrt(pixels/(width*height))),
  graphicsQuality:loading?(mobile?.15:.25):large?(mobile?(roaming?.12:.2):(roaming?.2:.35)):1,
  roamLodFieldOfView:mobile?100:85,maxDrawingPixels:pixels,sourceGeometryChanged:false});
}
