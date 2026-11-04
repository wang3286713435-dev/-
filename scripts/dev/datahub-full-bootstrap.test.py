#!/usr/bin/env python3
"""Real private process-group cleanup tests; no application, Docker, NAS or network."""
import importlib.util
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import time
import unittest

SCRIPT=Path(__file__).with_name('datahub-full-bootstrap.py')
spec=importlib.util.spec_from_file_location('bootstrap_fixture',SCRIPT)
fixture=importlib.util.module_from_spec(spec);spec.loader.exec_module(fixture)

class OwnedGroupCleanupTest(unittest.TestCase):
    def test_naturally_completed_process_is_not_signalled(self):
        child=subprocess.Popen([sys.executable,'-c','pass'],start_new_session=True)
        child.wait(timeout=5)
        receipt=fixture.stop_owned_process_group(child,0.2)
        self.assertTrue(receipt['complete']);self.assertEqual([],receipt['signals'])

    def test_sigterm_harness_closes_parent_and_child_group(self):
        with tempfile.TemporaryDirectory(prefix='datahub-process-test-') as raw:
            directory=Path(raw);ready=directory/'ready';receipt=directory/'receipt'
            # The harness is signalled directly; it runs the same cleanup helper in finally.
            harness_code='''import importlib.util,json,signal,subprocess,sys,time
from pathlib import Path
spec=importlib.util.spec_from_file_location('fixture',sys.argv[1]);f=importlib.util.module_from_spec(spec);spec.loader.exec_module(f)
child=subprocess.Popen([sys.executable,'-c',"import subprocess,sys,time;subprocess.Popen([sys.executable,'-c','import time;time.sleep(60)']);time.sleep(60)"],start_new_session=True)
def stop(*args):raise KeyboardInterrupt()
signal.signal(signal.SIGTERM,stop)
Path(sys.argv[2]).write_text(str(child.pid))
try:time.sleep(60)
except KeyboardInterrupt:pass
finally:Path(sys.argv[3]).write_text(json.dumps(f.stop_owned_process_group(child,0.5)))
'''
            harness=subprocess.Popen([sys.executable,'-c',harness_code,str(SCRIPT),str(ready),str(receipt)])
            try:
                deadline=time.monotonic()+5
                while not ready.exists() and time.monotonic()<deadline:time.sleep(0.02)
                self.assertTrue(ready.exists());time.sleep(0.2)
                harness.terminate();harness.wait(timeout=5)
                result=json.loads(receipt.read_text());self.assertTrue(result['complete'])
                self.assertGreaterEqual(len(result['signals'][0]['livePids']),2)
                self.assertEqual([],fixture.live_process_group(int(ready.read_text())))
            finally:
                if harness.poll() is None:harness.kill();harness.wait()

    def test_exited_parent_still_cleans_its_stubborn_child(self):
        with tempfile.TemporaryDirectory(prefix='datahub-process-test-') as raw:
            ready=Path(raw)/'ready'
            child_code="import signal,time;from pathlib import Path;signal.signal(signal.SIGTERM,signal.SIG_IGN);Path("+repr(str(ready))+").write_text('ready');time.sleep(60)"
            parent_code="import subprocess,sys,time;subprocess.Popen([sys.executable,'-c',"+repr(child_code)+"]);time.sleep(0.3)"
            parent=subprocess.Popen([sys.executable,'-c',parent_code],start_new_session=True)
            try:
                parent.wait(timeout=5);self.assertTrue(ready.exists())
                result=fixture.stop_owned_process_group(parent,0.2)
                self.assertTrue(result['complete'])
                self.assertEqual(['SIGTERM','SIGKILL'],[entry['signal'] for entry in result['signals']])
                self.assertTrue(all(parent.pid not in entry['livePids'] for entry in result['signals']))
                self.assertEqual([],fixture.live_process_group(parent.pid))
            finally:
                fixture.stop_owned_process_group(parent,0.1)

if __name__=='__main__':unittest.main()
