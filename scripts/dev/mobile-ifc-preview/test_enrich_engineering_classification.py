import importlib.util
from pathlib import Path
import tempfile
import unittest


PATH = Path(__file__).with_name("enrich-engineering-classification.py")
SPEC = importlib.util.spec_from_file_location("enrich_classification", PATH)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class SourceMetadataTest(unittest.TestCase):
    def test_unicode_type_names_are_decoded_without_reinterpreting_literal_backslashes(self):
        self.assertEqual(MODULE.step_string("'J-\\X2\\55464E1A7ED96C347BA1\\X0\\'"), "J-商业给水管")
        self.assertEqual(MODULE.step_string("'ELO-231 - 74\\X2\\00B0\\X0\\C'"), "ELO-231 - 74°C")
        self.assertEqual(MODULE.step_string("'O''Brien'"), "O'Brien")
        self.assertEqual(MODULE.step_string("'literal\\\\X2\\\\'"), "literal\\X2\\")
        self.assertIsNone(MODULE.step_string("$"))
        self.assertEqual(MODULE.step_string("''"), "")
        with self.assertRaises(ValueError):
            MODULE.step_string("'\\X2\\not-hex\\X0\\'")

    def test_types_keep_distinct_global_ids_and_system_membership_includes_untyped_geometry(self):
        guid = lambda number: "0" + str(number).zfill(21)
        index = [{"localId": number, "sourceStableId": guid(number), "ifcClass": kind}
                 for number, kind in [(10, "IfcFlowSegment"), (20, "IfcFlowFitting"), (30, "IfcSpace")]]
        base = {"schemaVersion": "bim-lw-engineering-classification-evidence/1", "deriveEvidence": {},
                "summary": {"geometryInstanceCount": 3, "resolvedInstanceCount": 2, "unresolvedInstanceCount": 1},
                "instances": [{**{"localId": c["localId"], "sourceStableId": c["sourceStableId"], "sourceIfcClass": c["ifcClass"]},
                               "typeId": type_id, "relId": rel_id, "resolvedIfcTypeClass": kind, "predefinedType": "NOTDEFINED"}
                              for c, type_id, rel_id, kind in [(index[0], 100, 110, "IfcPipeSegmentType"),
                                                              (index[1], 101, 111, "IfcPipeFittingType")]],
                "unresolved": [{"localId": 30, "sourceStableId": guid(30), "sourceIfcClass": "IfcSpace",
                                "reason": "NO_EXPLICIT_TYPE_RELATIONSHIP"}]}
        lines = [f"#{c['localId']}={c['ifcClass'].upper()}('{c['sourceStableId']}',$,'instance-name',$,$,$,$,$);" for c in index]
        lines += [f"#100=IFCPIPESEGMENTTYPE('{guid(100)}',$,'标准',$,$,(#400),$,'tag-100',$,.NOTDEFINED.);",
                  f"#101=IFCPIPEFITTINGTYPE('{guid(101)}',$,'标准',$,$,(#400),$,'tag-101',$,.NOTDEFINED.);",
                  f"#110=IFCRELDEFINESBYTYPE('{guid(110)}',$,$,$,(#10),#100);",
                  f"#111=IFCRELDEFINESBYTYPE('{guid(111)}',$,$,$,(#20),#101);",
                  f"#200=IFCSYSTEM('{guid(200)}',$,'S（B） 11',$,$);",
                  f"#201=IFCRELASSIGNSTOGROUP('{guid(201)}',$,$,$,(#10,#30,#999),$,#200);",
                  f"#400=IFCPROPERTYSET('{guid(400)}',$,'其他(Type)',$,(#500,#501));",
                  "#500=IFCPROPERTYSINGLEVALUE('族名称',$,IFCTEXT('管道类型'),$);",
                  "#501=IFCPROPERTYSINGLEVALUE('DN',$,IFCLENGTHMEASURE(25.),#700);",
                  "#700=IFCSIUNIT(*,.LENGTHUNIT.,.MILLI.,.METRE.);"]
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "fixture.ifc"
            source.write_text("\n".join(lines) + "\n")
            result, receipt = MODULE.enrich_source(source, base, index)
        self.assertEqual(result["schemaVersion"], "bim-lw-engineering-classification-evidence/2")
        self.assertEqual(len(result["types"]), 2)
        self.assertNotEqual(result["types"][0]["typeGlobalId"], result["types"][1]["typeGlobalId"])
        self.assertEqual([row["typeName"] for row in result["types"]], ["标准", "标准"])
        self.assertEqual(result["types"][0]["familyName"], "管道类型")
        self.assertEqual(result["types"][0]["specificationProperties"][0]["value"], 25)
        self.assertEqual(result["types"][0]["specificationProperties"][0]["unitId"], 700)
        self.assertEqual(result["instances"][0]["systemIds"], [200])
        self.assertEqual(result["instances"][1]["systemIds"], [])
        self.assertEqual(result["unresolved"][0]["systemIds"], [200])
        self.assertEqual(result["memberships"], [{"systemId": 200, "relationshipId": 201, "localIds": [10, 30]}])
        self.assertEqual(result["systems"][0]["instanceCount"], 2)
        self.assertEqual(receipt["typePropertyCount"], 2)
        self.assertEqual(base["schemaVersion"], "bim-lw-engineering-classification-evidence/1")

    def test_base_sidecar_identity_and_hash_bindings_are_never_relaxed_for_enrichment(self):
        component = {"localId": 10, "sourceStableId": "0" + "1" * 21, "ifcClass": "IfcFlowSegment"}
        base = {"schemaVersion": "bim-lw-engineering-classification-evidence/1", "sourceSha256": "a" * 64,
                "sourceSizeBytes": 100, "sourceIfcSchema": "IFC2X3", "baseArtifactManifestSha256": "b" * 64,
                "componentIndexSha256": "c" * 64,
                "deriveEvidence": {"method": "IFC_REL_DEFINES_BY_TYPE_V1", "noNameInference": True, "originalIfcClassPreserved": True},
                "instances": [{"localId": 10, "sourceStableId": component["sourceStableId"], "sourceIfcClass": component["ifcClass"],
                               "typeId": 100, "relId": 110}], "unresolved": [],
                "summary": {"geometryInstanceCount": 1, "resolvedInstanceCount": 1, "unresolvedInstanceCount": 0}}
        arguments = {"source_sha256": "a" * 64, "source_size": 100, "manifest_sha256": "b" * 64, "index_sha256": "c" * 64}
        MODULE.validate_base_classification(base, [component], **arguments)
        with self.assertRaises(ValueError):
            MODULE.validate_base_classification(base, [component], **{**arguments, "index_sha256": "d" * 64})
        base["instances"][0]["sourceStableId"] = "0" + "2" * 21
        with self.assertRaises(ValueError):
            MODULE.validate_base_classification(base, [component], **arguments)


if __name__ == "__main__":
    unittest.main()
