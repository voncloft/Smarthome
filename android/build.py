#!/usr/bin/env python3
"""Build a signed, dependency-free APK with official Android SDK tools."""
import argparse,os,secrets,shutil,subprocess,zipfile
import xml.etree.ElementTree as ET
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('--sdk',default=os.environ.get('ANDROID_SDK_ROOT'));p.add_argument('--out');a=p.parse_args()
if not a.sdk:p.error('--sdk or ANDROID_SDK_ROOT is required')
root=Path(__file__).resolve().parent;sdk=Path(a.sdk).resolve();tools=sdk/'build-tools/36.0.0';android=sdk/'platforms/android-36/android.jar';build=root/'build';build.mkdir(exist_ok=True)
def run(args):subprocess.run([str(x) for x in args],cwd=root,check=True)
for name in ['gen','classes','dex']:
 d=build/name
 if d.exists():shutil.rmtree(d)
 d.mkdir()
run([tools/'aapt2','compile','--dir',root/'res','-o',build/'resources.zip'])
run([tools/'aapt2','link','-o',build/'base.apk','-I',android,'--manifest',root/'AndroidManifest.xml','--java',build/'gen','-A',root/'assets',build/'resources.zip'])
sources=list((root/'src').rglob('*.java'))+list((build/'gen').rglob('*.java'))
run(['javac','-encoding','UTF-8','--release','8','-classpath',android,'-d',build/'classes',*sources])
run(['jar','cf',build/'classes.jar','-C',build/'classes','.'])
run([tools/'d8','--release','--lib',android,'--min-api','26','--output',build/'dex',build/'classes.jar'])
shutil.copy2(build/'base.apk',build/'unsigned.apk')
with zipfile.ZipFile(build/'unsigned.apk','a',compression=zipfile.ZIP_DEFLATED) as z:
 for f in (build/'dex').glob('*.dex'):z.write(f,f.name)
run([tools/'zipalign','-f','4',build/'unsigned.apk',build/'aligned.apk'])
signing=root/'.signing';signing.mkdir(mode=0o700,exist_ok=True);signing.chmod(0o700);password=signing/'password';key=signing/'lights-release.p12'
if not key.exists():
 password.write_text(secrets.token_urlsafe(32));password.chmod(0o600)
 run(['keytool','-genkeypair','-keystore',key,'-storepass:file',password,'-keypass:file',password,'-alias','lights','-keyalg','RSA','-keysize','3072','-validity','10000','-dname','CN=Voncloft Lights, O=Personal apps','-storetype','PKCS12'])
 key.chmod(0o600)
version=ET.parse(root/'AndroidManifest.xml').getroot().attrib['{http://schemas.android.com/apk/res/android}versionName']
out=Path(a.out).resolve() if a.out else build/f'Lights-{version}.apk';out.parent.mkdir(parents=True,exist_ok=True)
run([tools/'apksigner','sign','--v4-signing-enabled','false','--ks',key,'--ks-key-alias','lights','--ks-pass','file:'+str(password),'--out',out,build/'aligned.apk'])
run([tools/'apksigner','verify','--verbose',out]);print('APK:',out)
