"""No Docker needed: semantic mesh recursion and publication boundary checks."""
import ast
import importlib.util
from pathlib import Path
import json
import tempfile
import unittest

HERE = Path(__file__).resolve().parent


class Entity:
    def __init__(self, identity, kind="IfcShapeRepresentation", **values):
        self.identity, self.kind = identity, kind
        self.__dict__.update(values)

    def id(self):
        return self.identity

    def is_a(self, kind=None):
        return self.kind == kind if kind else self.kind


class SemanticTests(unittest.TestCase):
    def test_mapped_representation_is_semantic_only_and_cycles_rejected(self):
        # Extract pure function without importing IfcOpenShell or its geometry module.
        tree = ast.parse((HERE / "mac-native-semantic-inventory.py").read_text())
        function = next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == "representation_record")
        namespace = {"MESH_TOKENS": ("brep", "csg", "clipping", "mesh", "solid", "surface", "swept", "tessellation")}
        exec(compile(ast.Module(body=[function], type_ignores=[]), "semantic-pure", "exec"), namespace)
        read = namespace["representation_record"]
        body = Entity(3, RepresentationIdentifier="Body", RepresentationType="SweptSolid", Items=[])
        mapping = Entity(2, "IfcMappedItem", MappingSource=Entity(5, MappedRepresentation=body))
        top = Entity(1, RepresentationIdentifier="Other", RepresentationType="MappedRepresentation", Items=[mapping])
        self.assertTrue(read(top)["semanticMeshCandidate"])
        self.assertFalse(read(Entity(6, RepresentationIdentifier="Axis", RepresentationType="Curve3D", Items=[]))["semanticMeshCandidate"])
        body.Items.append(Entity(7, "IfcMappedItem", MappingSource=Entity(8, MappedRepresentation=top)))
        with self.assertRaisesRegex(ValueError, "Cyclic"):
            read(top)

    def test_verifier_rejects_ready_or_other_profiles_before_reading_source(self):
        spec = importlib.util.spec_from_file_location("mac_native_preview_runner", HERE / "convert-mac-native-preview.py")
        runner = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(runner)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = {"manifestSchemaVersion": "bim-lw-local-preview-artifact-set/1", "profile": "MAC_NATIVE_PREVIEW",
                        "publicationState": "LOCAL_PREVIEW_ONLY", "readyForBimView": True, "standardCandidateCompliant": False}
            (root / "manifest.json").write_text(json.dumps(manifest))
            with self.assertRaisesRegex(ValueError, "publication boundary"):
                runner.verify_artifacts(root, root, {})
            manifest.update(profile="MAC_PREVIEW_SHARDED", readyForBimView=False)
            (root / "manifest.json").write_text(json.dumps(manifest))
            with self.assertRaisesRegex(ValueError, "publication boundary"):
                runner.verify_artifacts(root, root, {})


if __name__ == "__main__":
    unittest.main()
