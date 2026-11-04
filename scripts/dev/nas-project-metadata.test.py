import base64,hashlib,importlib.util,json,os,pathlib,tempfile,unittest
MODULE=pathlib.Path(__file__).resolve().parents[1]/'ops/native/nas-project-metadata.py'
spec=importlib.util.spec_from_file_location('nas_metadata',MODULE);helper=importlib.util.module_from_spec(spec);spec.loader.exec_module(helper)
class MetadataTest(unittest.TestCase):
 def setUp(self):
  self.temp=tempfile.TemporaryDirectory(prefix='nas-metadata-test-');self.addCleanup(self.temp.cleanup)
  self.authority=pathlib.Path(self.temp.name).resolve();self.root=self.authority/'project';self.root.mkdir()
  self.doc={'documentType':'ZHUOYU_PROJECT_ATTRIBUTES','schemaVersion':1,'projectId':51,'projectCode':'ZY-0051','projectName':'Project','projectProgressPercent':None,'budgetAmount':None,'currencyCode':'CNY','contractClientName':None,'responsiblePerson':None,'plannedStartDate':None,'plannedDeliveryDate':None,'version':1,'updatedAt':'2026-11-05T00:00:00Z'}
  self.body=(json.dumps(self.doc,separators=(',',':'))+'\n').encode()
 def request(self,operation='CREATE_OR_VERIFY',body=None):
  a=self.authority.stat();r=self.root.stat();body=self.body if body is None else body
  return {'protocolVersion':1,'operationId':'metadata-test-1','operation':operation,'authority':str(self.authority),'root':str(self.root),'authorityDev':a.st_dev,'authorityIno':a.st_ino,'rootDev':r.st_dev,'rootIno':r.st_ino,'projectId':51,'contentBase64':base64.b64encode(body).decode() if operation=='CREATE_OR_VERIFY' else None,'contentSha256':hashlib.sha256(body).hexdigest() if operation=='CREATE_OR_VERIFY' else None,'timeoutSeconds':5}
 def test_real_create_read_and_exact_retry_preserve_identity(self):
  request=self.request();first=helper.execute(request);file=self.root/helper.NAME;before=file.stat()
  self.assertEqual('CREATED',first['status']);self.assertEqual(self.body,file.read_bytes())
  retry=helper.execute(request);self.assertEqual('ALREADY_PRESENT',retry['status']);self.assertEqual(before.st_ino,file.stat().st_ino)
  read=helper.execute(self.request('READ'));self.assertEqual(self.body,base64.b64decode(read['contentBase64']))
  self.assertEqual(hashlib.sha256(self.body).hexdigest(),read['sha256'])
 def test_unknown_existing_file_and_changed_document_are_never_overwritten(self):
  file=self.root/helper.NAME;file.write_bytes(b'foreign file')
  with self.assertRaises(helper.Rejected) as error:helper.execute(self.request())
  self.assertEqual('EXISTING_CONTENT_CONFLICT',error.exception.reason);self.assertEqual(b'foreign file',file.read_bytes())
 def test_symlink_and_hardlink_metadata_are_rejected(self):
  target=self.authority/'outside';target.write_bytes(self.body);file=self.root/helper.NAME;file.symlink_to(target)
  with self.assertRaises(helper.Rejected):helper.execute(self.request())
  self.assertEqual(self.body,target.read_bytes());file.unlink();os.link(target,file)
  with self.assertRaises(helper.Rejected):helper.execute(self.request())
 def test_replaced_root_before_io_leaves_both_roots_unwritten(self):
  request=self.request();old=self.authority/'moved'
  def replace():self.root.rename(old);self.root.mkdir()
  with self.assertRaises(helper.Rejected) as error:helper.execute(request,after_root_open=replace)
  self.assertEqual('SOURCE_CHANGED',error.exception.reason);self.assertFalse((old/helper.NAME).exists());self.assertFalse((self.root/helper.NAME).exists())
 def test_partial_write_is_preserved_and_retry_never_overwrites_it(self):
  request=self.request()
  def partial(fd):os.write(fd,b'{partial');raise OSError('injected write failure')
  with self.assertRaises(helper.Rejected) as error:helper.execute(request,after_file_create=partial)
  self.assertTrue(error.exception.may_have_written);self.assertEqual(b'{partial',(self.root/helper.NAME).read_bytes())
  with self.assertRaises(helper.Rejected) as retry:helper.execute(request)
  self.assertEqual('EXISTING_CONTENT_CONFLICT',retry.exception.reason);self.assertEqual(b'{partial',(self.root/helper.NAME).read_bytes())
 def test_unknown_ack_keeps_complete_file_and_exact_retry_recovers(self):
  request=self.request()
  def lost_ack():raise OSError('injected unknown ACK')
  with self.assertRaises(helper.Rejected) as error:helper.execute(request,after_write=lost_ack)
  self.assertTrue(error.exception.may_have_written);self.assertEqual(self.body,(self.root/helper.NAME).read_bytes())
  self.assertEqual('ALREADY_PRESENT',helper.execute(request)['status'])
 def test_root_changed_after_write_reports_unknown_without_touching_replacement(self):
  request=self.request();old=self.authority/'moved'
  def replace():self.root.rename(old);self.root.mkdir()
  with self.assertRaises(helper.Rejected) as error:helper.execute(request,after_write=replace)
  self.assertTrue(error.exception.may_have_written);self.assertEqual(self.body,(old/helper.NAME).read_bytes());self.assertFalse((self.root/helper.NAME).exists())
 def test_traversal_symlink_roots_and_nested_roots_are_rejected(self):
  request=self.request();request['root']=str(self.authority)+'/project/../project'
  with self.assertRaises(helper.Rejected):helper.execute(request)
  link=self.authority/'link';link.symlink_to(self.root,target_is_directory=True);request=self.request();request['root']=str(link)
  with self.assertRaises(helper.Rejected):helper.execute(request)
  nested=self.root/'nested';nested.mkdir();request=self.request();request['root']=str(nested)
  with self.assertRaises(helper.Rejected):helper.execute(request)
 def test_bounded_read_rejects_large_or_special_existing_content(self):
  file=self.root/helper.NAME;file.write_bytes(b'x'*(16384+1))
  with self.assertRaises(helper.Rejected):helper.execute(self.request('READ'))
  file.unlink();os.mkfifo(file)
  with self.assertRaises(helper.Rejected):helper.execute(self.request('READ'))
 def test_different_project_or_checksum_cannot_be_created(self):
  request=self.request();request['projectId']=52
  with self.assertRaises(helper.Rejected):helper.execute(request)
  request=self.request();request['contentSha256']='0'*64
  with self.assertRaises(helper.Rejected):helper.execute(request)
  self.assertFalse((self.root/helper.NAME).exists())
if __name__=='__main__':unittest.main(verbosity=2)
