"""Compila BT Scanner en una APK firmada con JDK 17 + Android Build Tools (sin Gradle).
Dependencia única: libs/zxing-core-3.5.3.jar (Apache 2.0), se convierte a dex junto a la app.
Variables: JAVA_HOME, ANDROID_BUILD_TOOLS, ANDROID_JAR, BTS_KEYSTORE, BTS_STORE_PASS.
"""
from pathlib import Path
import os, subprocess, zipfile, hashlib, json, sys, shutil, re

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'app/src/main'
BUILD = ROOT / 'build'
DIST = ROOT / 'dist'
ZXING = ROOT / 'libs/zxing-core-3.5.3.jar'
missing = [n for n in ('JAVA_HOME', 'ANDROID_BUILD_TOOLS', 'ANDROID_JAR', 'BTS_KEYSTORE', 'BTS_STORE_PASS') if not os.environ.get(n)]
if missing: sys.exit('Missing build environment variables: ' + ', '.join(missing))
JAVA = Path(os.environ['JAVA_HOME']) / 'bin'
TOOLS = Path(os.environ['ANDROID_BUILD_TOOLS'])
ANDROID = Path(os.environ['ANDROID_JAR'])
KEY = Path(os.environ['BTS_KEYSTORE'])
if not KEY.exists(): sys.exit('Provide an existing BTS_KEYSTORE. Keep your signing key private.')
if hashlib.sha1(ZXING.read_bytes()).hexdigest() != 'ca1349214a356cd7958651b2d5a0e1f3811a9c4b': sys.exit('zxing jar checksum mismatch')
for stale in [BUILD / 'classes', BUILD / 'dex', BUILD / 'generated']:
    if stale.exists(): shutil.rmtree(stale)
for p in [BUILD, DIST, BUILD / 'classes', BUILD / 'dex', BUILD / 'generated']:
    p.mkdir(parents=True, exist_ok=True)
def run(*args):
    subprocess.run([str(x) for x in args], check=True)
exe = '.exe' if os.name == 'nt' else ''
run(TOOLS / ('aapt2' + exe), 'compile', '--dir', SRC / 'res', '-o', BUILD / 'resources.zip')
run(TOOLS / ('aapt2' + exe), 'link', '-o', BUILD / 'base.apk', '-I', ANDROID,
    '--manifest', SRC / 'AndroidManifest.xml', '--java', BUILD / 'generated',
    '--min-sdk-version', '26', '--target-sdk-version', '35', BUILD / 'resources.zip')
sources = list((SRC / 'java').rglob('*.java')) + list((BUILD / 'generated').rglob('*.java'))
run(JAVA / ('javac' + exe), '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options',
    '-bootclasspath', ANDROID, '-classpath', ZXING, '-d', BUILD / 'classes', *sources)
run(JAVA / ('java' + exe), '-cp', TOOLS / 'lib/d8.jar', 'com.android.tools.r8.D8',
    '--release', '--min-api', '26', '--lib', ANDROID, '--output', BUILD / 'dex',
    ZXING, *list((BUILD / 'classes').rglob('*.class')))
with zipfile.ZipFile(BUILD / 'base.apk', 'a', zipfile.ZIP_DEFLATED) as apk:
    for dex in sorted((BUILD / 'dex').glob('*.dex')): apk.write(dex, dex.name)
run(TOOLS / ('zipalign' + exe), '-f', '4', BUILD / 'base.apk', BUILD / 'aligned.apk')
VERSION = re.search(r'versionName="([^"]+)"', (SRC / 'AndroidManifest.xml').read_text(encoding='utf-8')).group(1)
output = DIST / f'BTScanner-{VERSION}.apk'
run(JAVA / ('java' + exe), '-jar', TOOLS / 'lib/apksigner.jar', 'sign',
    '--ks', KEY, '--ks-key-alias', 'btscanner', '--ks-pass', 'env:BTS_STORE_PASS',
    '--key-pass', 'env:BTS_STORE_PASS', '--out', output, BUILD / 'aligned.apk')
run(JAVA / ('java' + exe), '-jar', TOOLS / 'lib/apksigner.jar', 'verify', '--verbose', '--print-certs', output)
run(TOOLS / ('zipalign' + exe), '-c', '4', output)
run(TOOLS / ('aapt2' + exe), 'dump', 'badging', output)
sha = hashlib.sha256(output.read_bytes()).hexdigest()
(DIST / 'SHA256SUMS.txt').write_text(f'{sha}  {output.name}\n', encoding='utf-8')
print(json.dumps({'apk': str(output), 'bytes': output.stat().st_size, 'sha256': sha}, indent=2))
