"""Safety tests. Every HTTP call and runtime observation is mocked."""
import copy
import base64
import hashlib
import importlib.util
import json
from pathlib import Path
import plistlib
import subprocess
import tempfile
import unittest
from unittest.mock import patch, Mock
import xml.etree.ElementTree as ET

SPEC = importlib.util.spec_from_file_location(
    "disposable_reset", Path(__file__).with_name("datahub-disposable-minio-reset.py"))
reset = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(reset)


class CleanupTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)
        self.rows = [{"type": "Version", "key": "projects/503/files/中<&>/a.txt",
                      "versionId": "null", "size": 3,
                      "lastModified": "2026-11-01T00:00:00Z"}]
        self.manifest = self.base / "manifest.jsonl"
        self.manifest.write_text("\n".join(json.dumps(r) for r in self.rows) + "\n")
        self.properties = self.base / "application.properties"
        self.properties.write_text(
            "delivery.storage.minio.enabled=true\n"
            "delivery.storage.minio.endpoint=" + reset.ENDPOINT + "\n"
            "delivery.storage.minio.default-bucket=" + reset.BUCKET + "\n"
            "delivery.storage.minio.access-key=fake-key\n"
            "delivery.storage.minio.secret-key=fake-secret\n")
        self.plist = self.base / "service.plist"
        self.labels = ["com.zhuoyu.datahub.backend.fixture", "com.zhuoyu.bim.worker.gateway.fixture"]
        self.plist.write_bytes(plistlib.dumps({"Label": self.labels[0],
            "ProgramArguments": ["java", "--spring.config.additional-location=file:" + str(self.properties)]}))
        self.scope = {"schemaVersion": 1, "endpoint": reset.ENDPOINT, "bucket": reset.BUCKET,
                      "allowedProjectIds": [503], "allowedProjectPrefixes": ["projects/503/files/"],
                      "allowedPrefixes": ["objects/", "derivatives/", "staging/"],
                      "lastModifiedCutoff": "2026-11-11T00:00:00Z",
                      "manifest": {**self.pin(self.manifest), "rows": 1, "complete": True, "afterDrain": True},
                      "plist": self.pin(self.plist), "configurationSources": [self.pin(self.properties)],
                      "launchLabels": self.labels, "stopFile": str(self.base / "STOP")}
        self.scope_path = self.base / "scope.json"
        self.write_scope()

    def pin(self, path):
        return {"path": str(path), "sha256": reset.digest(path.read_bytes())}

    def write_scope(self):
        self.scope_path.write_text(json.dumps(self.scope))

    def xml_listing(self, rows, truncated="false"):
        root = ET.Element("ListVersionsResult", xmlns=reset.NS)
        for k, v in (("Name", reset.BUCKET), ("EncodingType", "url"), ("IsTruncated", truncated)):
            ET.SubElement(root, k).text = v
        for row in rows:
            el = ET.SubElement(root, row["type"])
            for k, v in (("Key", reset.urllib.parse.quote(row["key"], safe="")),
                         ("VersionId", row["versionId"]), ("Size", str(row["size"])),
                         ("LastModified", row["lastModified"])):
                ET.SubElement(el, k).text = v
        return reset.parse_xml(ET.tostring(root))

    def ack(self, rows):
        root = ET.Element("DeleteResult", xmlns=reset.NS)
        for row in rows:
            el = ET.SubElement(root, "Deleted")
            ET.SubElement(el, "Key").text = row["key"]
            ET.SubElement(el, "VersionId").text = row["versionId"]
        return reset.parse_xml(ET.tostring(root))

    def test_scope_refuses_endpoint_bucket_and_unfrozen_manifest(self):
        for field, value in (("endpoint", "http://127.0.0.1:9000"), ("bucket", "other-bucket")):
            with self.subTest(field=field):
                scope = copy.deepcopy(self.scope); scope[field] = value
                with self.assertRaises(reset.Refused): reset.validate_scope(scope)
        self.scope["manifest"]["afterDrain"] = False
        with self.assertRaisesRegex(reset.Refused, "MANIFEST_NOT_FROZEN"):
            reset.validate_scope(self.scope)

    def test_manifest_tampering_rejected(self):
        self.manifest.write_text(self.manifest.read_text() + "\n")
        with self.assertRaisesRegex(reset.Refused, "PINNED_FILE_CHANGED"):
            reset.load_manifest(self.scope)

    def test_readiness_probe_allowlist_is_exact_and_still_checks_version_and_cutoff(self):
        key = "smoke/readiness/012499c6-eb8c-491a-9eb8-dc4e27bc339e.txt"
        self.scope["allowedReadinessProbeKeys"] = [key]
        reset.validate_scope(self.scope)
        row = {**self.rows[0], "key": key}
        self.assertEqual(reset.normalize_row(row, self.scope)["key"], key)
        for change in ({"key": key.replace("012499c6", "112499c6")},
                       {"versionId": ""}, {"lastModified": "2026-11-12T00:00:00Z"}):
            with self.subTest(change=change), self.assertRaises(reset.Refused):
                reset.normalize_row({**row, **change}, self.scope)

    def test_readiness_probe_scope_rejects_wildcards_non_probe_paths_and_duplicates(self):
        key = "smoke/readiness/012499c6-eb8c-491a-9eb8-dc4e27bc339e.txt"
        for keys in (["smoke/readiness/*"], ["objects/a"], [key, key], ["smoke/readiness/../a"]):
            with self.subTest(keys=keys), self.assertRaisesRegex(reset.Refused, "INVALID_PROBE_ALLOWLIST"):
                reset.validate_scope({**self.scope, "allowedReadinessProbeKeys": keys})

    def test_key_kind_project_version_and_cutoff_fail_closed(self):
        bad = [("key", "other/system"), ("key", "projects/504/files/a"),
               ("key", "projects/503/uploads/a"), ("versionId", ""), ("versionId", None),
               ("lastModified", "2026-11-12T00:00:00Z"), ("type", "Unknown")]
        for k, v in bad:
            with self.subTest(field=k, value=v):
                row = {**self.rows[0], k: v}
                with self.assertRaises(reset.Refused): reset.normalize_row(row, self.scope)

    def test_config_binding_and_chain_changes_rejected(self):
        self.assertEqual(reset.credentials(self.scope), ("fake-key", "fake-secret"))
        self.properties.write_text(self.properties.read_text().replace(reset.BUCKET, "other"))
        with self.assertRaisesRegex(reset.Refused, "PINNED_FILE_CHANGED"):
            reset.credentials(self.scope)
        self.scope["configurationSources"] = [self.pin(self.properties)]
        with self.assertRaisesRegex(reset.Refused, "CONFIG_STORAGE_BINDING"):
            reset.credentials(self.scope)

    def test_stop_and_loaded_services_block(self):
        Path(self.scope["stopFile"]).touch()
        with self.assertRaisesRegex(reset.Refused, "STOP_REQUESTED"):
            reset.runtime_gate(self.scope)
        Path(self.scope["stopFile"]).unlink()
        with patch.object(reset.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, "", "")):
            with self.assertRaisesRegex(reset.Refused, "LAUNCH_SERVICE"):
                reset.runtime_gate(self.scope)

    def test_listening_port_blocks_after_launch_unloaded(self):
        results = [subprocess.CompletedProcess([], 113, "", "Could not find service")]*2
        results.append(subprocess.CompletedProcess([], 0, "1234\n", ""))
        with patch.object(reset.subprocess, "run", side_effect=results):
            with self.assertRaisesRegex(reset.Refused, "LISTENING_PORT"):
                reset.runtime_gate(self.scope)

    def test_xml_preserves_special_key_and_literal_null(self):
        body = reset.delete_body(self.rows)
        parsed = reset.parse_xml(body)
        obj = parsed.find("{*}Object")
        self.assertEqual(reset.value(obj, "Key"), self.rows[0]["key"])
        self.assertEqual(reset.value(obj, "VersionId"), "null")
        self.assertIn(b"&lt;&amp;&gt;", body)
        reset.check_delete_ack(self.ack(self.rows), self.rows)

    def test_200_partial_error_missing_or_duplicate_ack_fail(self):
        success = self.ack(self.rows)
        with_error = self.ack(self.rows); ET.SubElement(with_error, "Error")
        duplicate = self.ack(self.rows * 2)
        empty = self.ack([])
        wrong_version = self.ack([{**self.rows[0], "versionId": "other"}])
        for response in (with_error, duplicate, empty, wrong_version):
            with self.subTest(response=ET.tostring(response)):
                with self.assertRaises(reset.Refused): reset.check_delete_ack(response, self.rows)
        reset.check_delete_ack(success, self.rows)

    def test_incomplete_list_never_means_empty(self):
        client = Mock()
        root = self.xml_listing([])
        root.remove(root.find("{*}IsTruncated"))
        client.request.return_value = root
        with self.assertRaisesRegex(reset.Refused, "MISSING_LIST_COMPLETENESS"):
            reset.list_versions(client, lambda: None)

    def test_listing_decodes_form_encoded_spaces_and_literal_plus_in_keys_and_cursor(self):
        row = {**self.rows[0], "key": "projects/503/files/含 + %2B 空格.txt", "versionId": "%2B+opaque"}
        first = self.xml_listing([row], truncated="true")
        encoded = reset.urllib.parse.quote_plus(row["key"], safe="")
        first.find("{*}Version/{*}Key").text = encoded
        ns = "{" + reset.NS + "}"
        ET.SubElement(first, ns + "NextKeyMarker").text = encoded
        ET.SubElement(first, ns + "NextVersionIdMarker").text = row["versionId"]
        client = Mock()
        client.request.side_effect = [first, self.xml_listing([])]
        actual = reset.list_versions(client, lambda: None)[0]
        self.assertEqual(actual["key"], row["key"])
        self.assertEqual(actual["versionId"], row["versionId"])
        self.assertEqual(client.request.call_args_list[1].args[1]["key-marker"], row["key"])
        self.assertEqual(client.request.call_args_list[1].args[1]["version-id-marker"], row["versionId"])

    def test_listing_refuses_missing_encoding_and_malformed_encoded_keys(self):
        for encoded in ("broken%2", "bad%FF"):
            with self.subTest(encoded=encoded), self.assertRaises(reset.Refused):
                reset.decode_url_key(encoded)
        root = self.xml_listing(self.rows)
        root.remove(root.find("{*}EncodingType"))
        client = Mock(); client.request.return_value = root
        with self.assertRaisesRegex(reset.Refused, "UNEXPECTED_LIST_RESPONSE"):
            reset.list_versions(client, lambda: None)

    def test_signed_request_has_md5_and_http_403_is_not_retried(self):
        client = reset.S3("fake-key", "fake-secret")
        response = Mock()
        response.status = 200
        response.read.return_value = ET.tostring(self.ack(self.rows))
        context = Mock()
        context.__enter__ = Mock(return_value=response)
        context.__exit__ = Mock(return_value=False)
        client.opener = Mock()
        client.opener.open.return_value = context
        body = reset.delete_body(self.rows)
        client.request("POST", {"delete": ""}, body)
        request = client.opener.open.call_args.args[0]
        self.assertEqual(request.full_url, reset.ENDPOINT + "/" + reset.BUCKET + "?delete=")
        self.assertEqual(request.get_header("Content-md5"),
                         base64.b64encode(hashlib.md5(body).digest()).decode())
        self.assertIn("content-md5", request.get_header("Authorization"))
        client.opener.reset_mock()
        client.opener.open.side_effect = reset.urllib.error.HTTPError(
            request.full_url, 403, "Forbidden", {}, None)
        with self.assertRaisesRegex(reset.Refused, "S3_HTTP_403"):
            client.request("POST", {"delete": ""}, body)
        self.assertEqual(client.opener.open.call_count, 1)

    def test_runtime_is_checked_again_before_delete(self):
        client = Mock()
        client.request.side_effect = [self.xml_listing(self.rows)]
        # Initial gate, list-page gate, post-list gate; fourth gate precedes POST.
        calls = [None, None, None, reset.Refused("STOP_REQUESTED")]
        journal = self.base / "stopped-before-delete"
        with patch.object(reset, "S3", return_value=client), patch.object(reset, "runtime_gate", side_effect=calls):
            with self.assertRaisesRegex(reset.Refused, "STOP_REQUESTED"):
                reset.run(self.scope_path, journal, execute=True)
        self.assertEqual([c.args[0] for c in client.request.call_args_list], ["GET"])
        self.assertFalse((journal / "0001-intent.json").exists())

    def test_dry_run_never_posts_and_full_execution_verifies_zero(self):
        client = Mock()
        client.request.side_effect = [self.xml_listing(self.rows)]
        with patch.object(reset, "S3", return_value=client), patch.object(reset, "runtime_gate"):
            result = reset.run(self.scope_path)
        self.assertEqual(result["status"], "DRY_RUN_MATCHED")
        self.assertEqual([c.args[0] for c in client.request.call_args_list], ["GET"])
        client.reset_mock()
        client.request.side_effect = [self.xml_listing(self.rows), self.ack(self.rows), self.xml_listing([])]
        journal = self.base / "journal"
        with patch.object(reset, "S3", return_value=client), patch.object(reset, "runtime_gate"):
            result = reset.run(self.scope_path, journal, execute=True)
        self.assertEqual(result["status"], "COMPLETE_VERIFIED_EMPTY")
        self.assertEqual([c.args[0] for c in client.request.call_args_list], ["GET", "POST", "GET"])
        self.assertEqual((journal / "0001-intent.json").stat().st_mode & 0o777, 0o600)
        self.assertTrue((journal / "complete.json").exists())

    def test_partial_ack_stops_without_retry_and_leaves_journal(self):
        client = Mock()
        client.request.side_effect = [self.xml_listing(self.rows), self.ack([])]
        journal = self.base / "failed-journal"
        with patch.object(reset, "S3", return_value=client), patch.object(reset, "runtime_gate"):
            with self.assertRaisesRegex(reset.Refused, "DELETE_ACK_MISMATCH"):
                reset.run(self.scope_path, journal, execute=True)
        self.assertEqual(client.request.call_count, 2)
        self.assertTrue((journal / "0001-intent.json").exists())
        self.assertTrue((journal / "0001-response.json").exists())
        self.assertTrue((journal / "stopped.json").exists())
        self.assertFalse((journal / "complete.json").exists())

    def test_remaining_versions_are_not_reported_as_complete(self):
        client = Mock()
        client.request.side_effect = [self.xml_listing(self.rows), self.ack(self.rows), self.xml_listing(self.rows)]
        journal = self.base / "remaining-journal"
        with patch.object(reset, "S3", return_value=client), patch.object(reset, "runtime_gate"):
            with self.assertRaisesRegex(reset.Refused, "BUCKET_NOT_EMPTY"):
                reset.run(self.scope_path, journal, execute=True)
        self.assertFalse((journal / "complete.json").exists())


if __name__ == "__main__":
    unittest.main()
