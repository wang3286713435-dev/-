import hashlib
import importlib.util
import json
import os
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest import mock

HERE=Path(__file__).resolve().parent


def module(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    value=importlib.util.module_from_spec(spec);spec.loader.exec_module(value)
    return value


fixtures=module('server_bundle_fixtures',HERE/'test_serve_federation_preview.py')
builder=module('server_bundle',HERE/'build-server-bundle.py')


class BundleTests(unittest.TestCase):
    def test_source_building_frame_is_not_lost_while_relocating_the_bundle(self):
        config=json.loads(self.config.read_text())
        for member,frame in zip(config['members'],fixtures.building_frames(self.members)):member['sourceFrame']=frame
        self.config.write_bytes(fixtures.encoded(config));self.build()
        with tarfile.open(self.output,'r:gz') as archive:packed=json.load(archive.extractfile('release/federation.json'))
        self.assertEqual(packed['members'][1]['sourceFrame'],config['members'][1]['sourceFrame'])
    def setUp(self):
        self.temporary=tempfile.TemporaryDirectory(prefix='viewer-bundle-')
        self.root=Path(self.temporary.name).resolve()
        self.dist=self.root/'dist';self.dist.mkdir()
        (self.dist/'index.html').write_text('<html><head></head>Viewer fixture</html>')
        (self.dist/'assets').mkdir();(self.dist/'assets/app-fixture.js').write_text('export const fixture=true;')
        self.config=self.root/'federation.json'
        self.members=[fixtures.sample(self.root,key) for key in ('A','P')]
        self.config.write_bytes(fixtures.encoded({'schemaVersion':'bim-viewer-federation-server/1','coordinateSystemKey':'TEST_SHARED_FRAME','members':self.members}))
        self.output=self.root/'viewer-fixture.tar.gz'

    def tearDown(self):
        self.temporary.cleanup()

    def build(self,**options):
        return builder.build_bundle(self.dist,self.config,self.output,viewer_version='0.3.5-fixture',**options)

    def test_roundtrip_keeps_all_declared_model_routes_and_has_no_local_paths(self):
        result=self.build()
        self.assertEqual(result['modelArtifactFileCount'],20)
        with tarfile.open(self.output,'r:gz') as archive:
            names=archive.getnames()
            self.assertIn('release/scripts/dev/mobile-ifc-preview/serve-temporary-share.py',names)
            receipt=json.load(archive.extractfile('release/BUNDLE-RECEIPT.json'))
            self.assertEqual(receipt['viewerVersion'],'0.3.5-fixture')
            self.assertNotIn(str(self.root),json.dumps(receipt))
            config=json.load(archive.extractfile('release/federation.json'))
            self.assertEqual(config['members'][0]['artifactsDirectory'],'models/A/artifacts')
            self.assertEqual(config['members'][0]['expectedSourceSha256'],self.members[0]['expectedSourceSha256'])
            target=self.root/'relocated';target.mkdir();archive.extractall(target)
        state=fixtures.server_module.load_configuration(target/'release/federation.json')
        self.assertEqual(state['verification']['verifiedArtifactFileCount'],20)
        self.assertEqual([x['resourcePrefix'] for x in state['catalog']['members']],['/models/A','/models/P'])
        self.assertEqual(self.output.stat().st_mode&0o777,0o600)
        for info in names:self.assertTrue(info.startswith('release/') and '..' not in Path(info).parts)

    def test_known_private_share_config_in_dist_is_rejected_without_output(self):
        (self.dist/'assets/gateway.json').write_text('{"token":"DO_NOT_PACKAGE_FIXTURE_SECRET"}')
        with self.assertRaisesRegex(ValueError,'Private share configuration'):
            self.build()
        self.assertFalse(self.output.exists())

    def test_existing_output_and_output_symlink_are_not_replaced(self):
        self.output.write_bytes(b'KEEP_EXISTING')
        with self.assertRaises(FileExistsError):self.build()
        self.assertEqual(self.output.read_bytes(),b'KEEP_EXISTING')
        self.output.unlink();target=self.root/'protected-file';target.write_bytes(b'KEEP_TARGET');self.output.symlink_to(target)
        with self.assertRaises(FileExistsError):self.build()
        self.assertEqual(target.read_bytes(),b'KEEP_TARGET')

    def test_hash_mismatch_and_symlinked_shard_fail_before_output(self):
        fragment=Path(self.members[0]['artifactsDirectory'])/'model.frag'
        original=fragment.read_bytes();fragment.write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError,'SHA mismatch'):self.build()
        self.assertFalse(self.output.exists());fragment.write_bytes(original)
        shard=Path(self.members[0]['artifactsDirectory'])/'properties/component-16.json'
        held=self.root/'held-shard';shard.rename(held);shard.symlink_to(held)
        with self.assertRaises(ValueError):self.build()
        self.assertFalse(self.output.exists())

    def test_prepare_only_verifies_without_creating_archive(self):
        summary=self.build(prepare_only=True)
        self.assertTrue(summary['preparedOnly']);self.assertEqual(summary['modelArtifactFileCount'],20)
        self.assertFalse(self.output.exists())
        fragment=Path(self.members[0]['artifactsDirectory'])/'model.frag';fragment.write_bytes(b'bad')
        with self.assertRaises(ValueError):self.build(prepare_only=True)
        self.assertFalse(self.output.exists())

    def test_only_admitted_bytes_and_whitelisted_config_enter_archive(self):
        root=Path(self.members[0]['artifactsDirectory'])
        (root/'original.ifc').write_bytes(b'PRIVATE_ORIGINAL_IFC')
        (root/'gateway.json').write_bytes(b'PRIVATE_GATEWAY_TOKEN')
        (root/'properties/component-17.json').write_bytes(b'UNDECLARED_PROPERTY')
        (self.dist/'input.ifc').write_bytes(b'PRIVATE_STATIC_IFC')
        (self.dist/'private.pem').write_bytes(b'PRIVATE_KEY')
        config=json.loads(self.config.read_text());config['token']='PRIVATE_CONFIG_TOKEN';config['members'][0]['secret']='PRIVATE_MEMBER_TOKEN'
        self.config.write_bytes(fixtures.encoded(config))
        result=self.build()
        self.assertFalse(result['credentialsIncluded']);self.assertFalse(result['sourceIfcIncluded'])
        with tarfile.open(self.output,'r:gz') as archive:
            names=archive.getnames();self.assertEqual(len(names),result['archiveFileCount'])
            for member in archive:
                self.assertTrue(member.isfile());self.assertFalse(member.issym() or member.islnk())
                self.assertFalse(member.name.endswith(('.ifc','.pem')))
                content=archive.extractfile(member).read()
                for marker in (b'PRIVATE_ORIGINAL_IFC',b'PRIVATE_GATEWAY_TOKEN',b'UNDECLARED_PROPERTY',b'PRIVATE_CONFIG_TOKEN',b'PRIVATE_MEMBER_TOKEN',str(self.root).encode()):
                    self.assertNotIn(marker,content)
            receipt=json.load(archive.extractfile('release/BUNDLE-RECEIPT.json'))
            for file in receipt['files']:
                content=archive.extractfile(file['path']).read()
                self.assertEqual(hashlib.sha256(content).hexdigest(),file['sha256'])
                self.assertEqual(len(content),file['sizeBytes'])

    def test_file_mutation_after_admission_removes_partial_archive(self):
        original=builder.tar_verified_file;changed=False
        def mutate_then_pack(archive,name,snapshot):
            nonlocal changed
            if not changed:
                changed=True;path=snapshot['path'];info=path.stat();data=path.read_bytes()
                path.write_bytes(bytes([data[0]^1])+data[1:])
                os.utime(path,ns=(info.st_atime_ns,info.st_mtime_ns))
            return original(archive,name,snapshot)
        with mock.patch.object(builder,'tar_verified_file',side_effect=mutate_then_pack):
            with self.assertRaisesRegex(ValueError,'changed while packing'):self.build()
        self.assertTrue(changed);self.assertFalse(self.output.exists())


if __name__=='__main__':unittest.main()
