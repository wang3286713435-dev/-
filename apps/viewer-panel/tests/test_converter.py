import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest

PANEL = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(PANEL))
from converter import convert_ifc

SOURCE = PANEL.parents[1] / "scripts/dev/mobile-ifc-preview/fixtures/mac-native-preview-smoke.ifc"


class MacPreviewConversionTest(unittest.TestCase):
    def test_existing_model_is_never_replaced(self):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "artifacts"
            output.mkdir()
            (output / "model.frag").write_bytes(b"existing")
            with self.assertRaises(FileExistsError):
                convert_ifc(SOURCE, output)
            self.assertEqual((output / "model.frag").read_bytes(), b"existing")

    @unittest.skipUnless(os.environ.get("VIEWER_PANEL_TEST_DOCKER") == "1", "uses local Mac conversion images")
    def test_failed_conversion_does_not_publish_partial_package(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            source = work / "broken.ifc"
            source.write_bytes(b"ISO-10303-21;\nHEADER;\n")
            with self.assertRaisesRegex(RuntimeError, "IFC 语义读取失败"):
                convert_ifc(source, work / "artifacts")
            self.assertEqual(list(work.iterdir()), [source])

    @unittest.skipUnless(os.environ.get("VIEWER_PANEL_TEST_DOCKER") == "1", "uses local Mac conversion images")
    def test_real_ifc_to_viewer_package(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            output = work / "artifacts"
            output.mkdir()
            convert_ifc(SOURCE, output)
            self.assertEqual(list(work.iterdir()), [output])
            manifest = json.loads((output / "manifest.json").read_bytes())
            self.assertEqual(manifest["profile"], "MAC_NATIVE_PREVIEW")
            self.assertEqual(manifest["source"]["checksum"], hashlib.sha256(SOURCE.read_bytes()).hexdigest())
            descriptors = manifest["artifacts"] + manifest["localPreview"]["properties"]["shards"]
            for item in descriptors:
                data = (output / item["path"]).read_bytes()
                self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (item["sizeBytes"], item["checksum"]))
            self.assertGreater(len(manifest["localPreview"]["properties"]["shards"]), 0)
            actual = {p.relative_to(output).as_posix() for p in output.rglob("*") if p.is_file()}
            self.assertEqual(actual, {"manifest.json", *(item["path"] for item in descriptors)})
            frag = (output / "model.frag").read_bytes()
            self.assertEqual(manifest["geometryUnit"]["fragmentSha256"], hashlib.sha256(frag).hexdigest())

if __name__ == "__main__":
    unittest.main()
