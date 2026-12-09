import sys
import unittest
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from cos_lifecycle import merge_rules, RULE


class LifecycleTests(unittest.TestCase):
    def test_only_appends_exact_prefix_and_preserves_other_rules(self):
        previous = {'Rule':[{'ID':'other','Filter':{'Prefix':'other/'},'Status':'Enabled','Expiration':{'Days':'45'}}]}
        merged = merge_rules(previous)
        self.assertEqual(merged['Rule'],previous['Rule']+[RULE])
        self.assertEqual(RULE['Filter']['Prefix'],'viewer-preview/panel/')
        self.assertEqual(RULE['Expiration']['Days'],30)
        self.assertEqual(merge_rules(merged),merged)

    def test_conflicting_rule_is_preserved(self):
        old = {'Rule':[{**RULE,'Expiration':{'Days':5}}]}
        with self.assertRaises(ValueError):
            merge_rules(old)
        self.assertEqual(old['Rule'][0]['Expiration'],{'Days':5})
