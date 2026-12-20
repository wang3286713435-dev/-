import {sha256} from '@noble/hashes/sha2.js';
import {bytesToHex} from '@noble/hashes/utils.js';
import {sha256Hex} from './viewer-sha256.mjs';
const digest=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value);
const result=(status,unit=null,fragmentSha256=null)=>Object.freeze({status,unit:unit?Object.freeze(unit):null,fragmentSha256});

/** Trusted host metadata for the CONVERTED geometry frame, never IFC source units.
 * This is an in-memory mount option, not a new Worker/server wire schema.
 * The host obtains the unit from its converter; the core binds it to bytes that
 * were actually loaded. Missing/invalid facts retain uncalibrated model units.
 */
export function bindGeometryUnit(configuration,{actualFragmentSha256}={}) {
  if(configuration==null)return result('MISSING');
  const symbol=typeof configuration.symbol==='string'?configuration.symbol.trim():'';
  if(configuration.evidence!=='CONVERTER_GEOMETRY_FRAME'||!digest(configuration.fragmentSha256)
    ||!symbol||symbol.length>24||/[\u0000-\u001f\u007f]/.test(symbol)
    ||!Number.isFinite(configuration.metersPerUnit)||configuration.metersPerUnit<=0)return result('INVALID');
  if(!digest(actualFragmentSha256))return result('UNVERIFIED');
  if(configuration.fragmentSha256!==actualFragmentSha256)return result('BINDING_MISMATCH');
  return result('BOUND',{symbol,metersPerUnit:configuration.metersPerUnit},actualFragmentSha256);
}

export function bindGeometryUnitToBytes(configuration,bytes) {
  const pending=bindGeometryUnit(configuration);
  if(pending.status!=='UNVERIFIED')return pending;
  const view=bytes instanceof Uint8Array?bytes:bytes instanceof ArrayBuffer?new Uint8Array(bytes):null;
  if(!view)return pending;
  return bindGeometryUnit(configuration,{actualFragmentSha256:bytesToHex(sha256(view))});
}

export async function bindGeometryUnitToBytesAsync(configuration,bytes) {
  const pending=bindGeometryUnit(configuration);
  if(pending.status!=='UNVERIFIED')return pending;
  const view=bytes instanceof Uint8Array?bytes:bytes instanceof ArrayBuffer?new Uint8Array(bytes):null;
  if(!view)return pending;
  return bindGeometryUnit(configuration,{actualFragmentSha256:await sha256Hex(view)});
}
