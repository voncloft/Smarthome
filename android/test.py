#!/usr/bin/env python3
"""Run isolated integration tests on an Android emulator, never a physical phone."""
import argparse
import importlib.util
import json
import shutil
import ssl
import subprocess
import threading
import zipfile
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('--sdk', required=True)
parser.add_argument('--serial', required=True)
parser.add_argument('--apk', required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parent
sdk = Path(args.sdk).resolve()
adb = sdk / 'platform-tools/adb'
bt = sdk / 'build-tools/36.0.0'
android = sdk / 'platforms/android-36/android.jar'
base = [str(adb), '-s', args.serial]


def run(command, **kwargs):
    return subprocess.run([str(x) for x in command], check=True, **kwargs)


if not args.serial.startswith('emulator-') or subprocess.check_output(
        base + ['shell', 'getprop', 'ro.kernel.qemu'], text=True).strip() != '1':
    parser.error('These tests require an emulator and must not run on a physical phone.')

work = root / 'build/integration'
if work.exists():
    shutil.rmtree(work)
for child in ['server', 'assets', 'classes', 'dex']:
    (work / child).mkdir(parents=True)
spec = importlib.util.spec_from_file_location('lights_sync', root.parent / 'phone_sync.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
module.atomic(work / 'server/Lights.json', {
    'apiKey': 'test-only-key', 'phoneHost': '127.0.0.1',
    'pingAutoOnAllGroups': False, 'audioReactiveAllGroups': False})
module.atomic(work / 'server/routines.json', {'version': 1, 'routines': []})
state = module.State(work / 'server')
server = module.ThreadingHTTPServer(('0.0.0.0', 0), module.Handler)
server.state = state
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain(state.cert, state.key)
server.socket = context.wrap_socket(server.socket, server_side=True)
threading.Thread(target=server.serve_forever, daemon=True).start()
(work / 'assets/pair.json').write_text(json.dumps({
    'host': '10.0.2.2', 'port': server.server_port,
    'fingerprint': state.fingerprint, 'token': state.config['token']}))
(work / 'AndroidManifest.xml').write_text('''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.voncloft.lights.tests"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/><application android:label="Lights Tests"/><instrumentation android:name="com.voncloft.lights.SmokeTest" android:targetPackage="com.voncloft.lights"/></manifest>''')
try:
    run([bt/'aapt2', 'link', '-o', work/'base.apk', '-I', android,
         '--manifest', work/'AndroidManifest.xml', '-A', work/'assets'])
    run(['javac', '--release', '8', '-cp', str(android)+':'+str(root/'build/classes'),
         '-d', work/'classes', root/'tests/SmokeTest.java', root/'tests/ReliabilityTest.java'])
    run(['jar', 'cf', work/'classes.jar', '-C', work/'classes', '.'])
    run([bt/'d8', '--lib', android, '--classpath', root/'build/classes.jar',
         '--min-api', '26', '--output', work/'dex', work/'classes.jar'])
    with zipfile.ZipFile(work/'base.apk', 'a') as archive:
        archive.write(work/'dex/classes.dex', 'classes.dex')
    run([bt/'zipalign', '-f', '4', work/'base.apk', work/'aligned.apk'])
    run([bt/'apksigner', 'sign', '--v4-signing-enabled', 'false', '--ks',
         root/'.signing/lights-release.p12', '--ks-pass', 'file:'+str(root/'.signing/password'),
         '--out', work/'test.apk', work/'aligned.apk'])
    run(base + ['install', '-r', str(Path(args.apk).resolve())])
    run(base + ['install', '-r', str(work/'test.apk')])
    for permission in ['POST_NOTIFICATIONS', 'RECORD_AUDIO']:
        run(base + ['shell', 'pm', 'grant', 'com.voncloft.lights', 'android.permission.'+permission])
    result = run(base + ['shell', 'am', 'instrument', '-w',
                        'com.voncloft.lights.tests/com.voncloft.lights.SmokeTest'],
                 text=True, stdout=subprocess.PIPE).stdout
    (work/'result.txt').write_text(result)
    print(result)
    if 'PASS:' not in result or 'FAIL' in result:
        raise SystemExit('Android integration tests failed.')
finally:
    server.shutdown()
    server.server_close()
