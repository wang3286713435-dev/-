import importlib.util,tempfile,unittest,json,hashlib
from pathlib import Path
spec=importlib.util.spec_from_file_location('cos_cache',Path(__file__).with_name('cache-viewer-to-cos.py'))
cache=importlib.util.module_from_spec(spec);spec.loader.exec_module(cache)
class CacheTests(unittest.TestCase):
 def test_encoding_is_lossless_and_identity_is_content_based(self):
  import gzip
  data=b'{"component":"same"}'*1000
  value=cache.encode_object(data)
  self.assertEqual(gzip.decompress(value['body']),data)
  self.assertEqual(value['sourceSha256'],hashlib.sha256(data).hexdigest())
  self.assertEqual(value['contentEncoding'],'gzip')
  self.assertEqual(cache.encode_object(b'{}')['body'],b'{}')
 def test_signature_expiry_is_bounded_and_route_has_no_local_paths(self):
  self.assertEqual(cache.signature_lifetime(2000,1000),1000)
  with self.assertRaises(ValueError):cache.signature_lifetime(1000,1000)
  self.assertEqual(cache.object_key('v035-abcd','A','model.frag'),'viewer-preview/v035-abcd/models/A/assets/model.frag')
  for key,name in [('../A','model.frag'),('A','../model.ifc'),('A','private.key')]:
   with self.assertRaises(ValueError):cache.object_key('v035-abcd',key,name)
 def test_cache_host_is_explicitly_admitted_and_does_not_follow_arbitrary_credentials(self):
  host=cache.cache_host({'bucket':'zhuoyu-viewer-preview-1410265976','region':'ap-guangzhou'})
  self.assertEqual(host,'zhuoyu-viewer-preview-1410265976.cos.ap-guangzhou.myqcloud.com')
  with self.assertRaises(ValueError):cache.cache_host({'bucket':'other-1410265976','region':'ap-guangzhou'})
if __name__=='__main__':unittest.main()

class CacheUploadTests(unittest.TestCase):
 def test_new_objects_use_sdk_header_names_for_verifiable_metadata(self):
  import io,time
  with tempfile.TemporaryDirectory() as temp:
   path=Path(temp)/'model.frag';path.write_bytes(b'test');digest=hashlib.sha256(b'test').hexdigest();deadline=int(time.time())+120
   row={'path':str(path),'modelKey':'A','name':'model.frag','route':'/models/A/assets/model.frag','sourceSha256':digest,'sizeBytes':4,'objectKey':'viewer-preview/p/models/A/assets/model.frag'}
   class Missing(Exception):
    def get_status_code(self):return 404
   class Body:
    def get_raw_stream(self):return io.BytesIO(b'test')
   class Client:
    def head_object(self,**kwargs):raise Missing()
    def put_object(self,**kwargs):self.upload=kwargs
    def get_object(self,**kwargs):return {'Body':Body()}
    def get_presigned_url(self,**kwargs):return 'https://example.invalid/?q-sign-time=1000%3B'+str(deadline)
   client=Client();cache.upload_cache({'objects':[row]},client,'zhuoyu-viewer-preview-1410265976',deadline)
   self.assertEqual(client.upload['Metadata'],{'x-cos-meta-source-sha256':digest,'x-cos-meta-stored-sha256':digest})
 def test_existing_corrupt_cache_is_rejected_without_overwrite(self):
  import io,time
  with tempfile.TemporaryDirectory() as temp:
   path=Path(temp)/'model.frag';path.write_bytes(b'original')
   row={'path':str(path),'modelKey':'A','name':'model.frag','route':'/models/A/assets/model.frag','sourceSha256':hashlib.sha256(b'original').hexdigest(),'sizeBytes':8,'objectKey':'viewer-preview/p/models/A/assets/model.frag'}
   class Body:
    def get_raw_stream(self):return io.BytesIO(b'corrupt')
   class Client:
    puts=0
    def head_object(self,**kwargs):return {}
    def put_object(self,**kwargs):self.puts+=1
    def get_object(self,**kwargs):return {'Body':Body()}
   client=Client()
   with self.assertRaisesRegex(ValueError,'integrity'):cache.upload_cache({'objects':[row]},client,'zhuoyu-viewer-preview-1410265976',int(time.time())+120)
   self.assertEqual(client.puts,0)
 def test_changed_local_artifact_never_reaches_cloud(self):
  import time
  with tempfile.TemporaryDirectory() as temp:
   path=Path(temp)/'model.frag';path.write_bytes(b'changed')
   row={'path':str(path),'sourceSha256':hashlib.sha256(b'original').hexdigest(),'sizeBytes':8}
   with self.assertRaisesRegex(ValueError,'changed'):cache.upload_cache({'objects':[row]},None,'zhuoyu-viewer-preview-1410265976',int(time.time())+120)
