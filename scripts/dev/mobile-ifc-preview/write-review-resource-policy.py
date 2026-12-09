#!/usr/bin/env python3
"""Build an explicit candidate resource policy from already verified local artifacts."""
import argparse,hashlib,importlib.util,json,os
from pathlib import Path
spec=importlib.util.spec_from_file_location('federation_policy_source',Path(__file__).with_name('serve-federation-preview.py'))
source=importlib.util.module_from_spec(spec);spec.loader.exec_module(source)

def build_policy(config,binding):
 state=source.load_configuration(config)
 if binding['projectId']!='503' or len(binding['sources'])!=4:raise ValueError('This isolated fixture admits exactly project503/four sources')
 by_hash={row['fragmentSha256']:i for i,row in enumerate(binding['sources'])}
 source_indexes={member['key']:by_hash[member['geometryUnit']['fragmentSha256']] for member in state['catalog']['members']}
 routes=[]
 for path,asset in sorted(state['routes'].items()):
  key=path.split('/')[2]
  if path.endswith('/model.frag') or '/properties/' in path or path.endswith('/properties.json'):action='VIEW_COMPONENT_PROPERTIES'
  elif path.endswith('/model-metadata.json') or path.endswith('/manifest.json') or path.endswith('/component-index.json') or path.endswith('/relations.json') or 'engineering-classification' in path or 'model-appearance' in path:action='VIEW_COMPONENT_LIST'
  else:action='VIEW_MODEL'
  route={'path':path,'requiredAction':action,'sourceIndexes':[source_indexes[key]],'sha256':asset['checksum'],'sizeBytes':asset['sizeBytes']}
  if path.endswith('/model-metadata.json'):route['alternativeActions']=['VIEW_COMPONENT_PROPERTIES']
  if path.endswith('/model.frag'):route['additionalRequiredActions']=['VIEW_COMPONENT_LIST']
  routes.append(route)
 content=state['catalogBytes']
 routes.append({'path':'/assets/federation.json','requiredAction':'VIEW_MODEL','sourceIndexes':list(range(len(binding['sources']))),'sha256':hashlib.sha256(content).hexdigest(),'sizeBytes':len(content)})
 grants=[{'userId':str(user),'memberId':str(member),'authVersion':1,'sourceIndexes':[0,1,2,3],'allowedActions':['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']} for user,member in [(7,1),(8,2)]]
 return {'schemaVersion':'bim-viewer-candidate-resource-policy/1','projectId':'503','binding':binding,'routes':routes,'grants':grants}
if __name__=='__main__':
 parser=argparse.ArgumentParser();parser.add_argument('--config',type=Path,required=True);parser.add_argument('--binding',type=Path,required=True);parser.add_argument('--output',type=Path,required=True);args=parser.parse_args()
 policy=build_policy(args.config,json.loads(args.binding.read_text()))
 content=json.dumps(policy,ensure_ascii=False,separators=(',',':')).encode()
 with open(args.output,'wb') as stream:os.chmod(args.output,0o600);stream.write(content)
 print(json.dumps({'routes':len(policy['routes']),'bytes':len(content),'sha256':hashlib.sha256(content).hexdigest(),'scope':'isolated test users7/8; four fixed project503 sources'},ensure_ascii=False))
