"""Publica en GitHub (flavio26/bt-scanner) el código de la app y la APK firmada. Nunca claves, build/ ni el userscript interno."""
from pathlib import Path
import subprocess, json, base64, hashlib, sys, re
GH = Path.home()/'.aki/tmp/mishi-toolchain/gh/bin/gh.exe'
ROOT = Path(__file__).resolve().parents[1]
OWNER, NAME = 'flavio26', 'bt-scanner'
REPO = f'{OWNER}/{NAME}'
def gh(*args, data=None, ok=False):
    p = subprocess.run([str(GH), *args], input=json.dumps(data) if data is not None else None,
                       text=True, encoding='utf-8', capture_output=True)
    if p.returncode and not ok: raise RuntimeError(p.stderr)
    return p.stdout if not p.returncode else None
def api(path, data=None, method=None):
    args = ['api', path]
    if method: args += ['--method', method]
    if data is not None: args += ['--input', '-']
    return json.loads(gh(*args, data=data))
if api('user')['login'].lower() != OWNER: sys.exit('STOP: el usuario de GitHub autenticado no es ' + OWNER)
VERSION = re.search(r'versionName="([^"]+)"', (ROOT/'app/src/main/AndroidManifest.xml').read_text(encoding='utf-8')).group(1)
TAG = 'v' + VERSION
apk = ROOT/f'dist/BTScanner-{VERSION}.apk'
sums = ROOT/'dist/SHA256SUMS.txt'
assert hashlib.sha256(apk.read_bytes()).hexdigest() == sums.read_text().split()[0], 'SHA256SUMS no coincide con la APK'
paths = [ROOT/'README.md', ROOT/'.gitignore', ROOT/'libs/zxing-core-3.5.3.jar'] + sorted((ROOT/'app/src/main').rglob('*'))
paths += sorted((ROOT/'scripts').glob('*.py')) + sorted((ROOT/'tests/java').rglob('*.java'))
paths = [p for p in paths if p.is_file()]
BAD = re.compile(rb'amazon|corp\.|fc ?research|midway|zaz1', re.I)
for p in paths:
    assert p.suffix.lower() not in ('.jks', '.key', '.pem', '.keystore', '.log'), p
    assert 'userscript' not in p.parts and 'build' not in p.parts and 'dist' not in p.parts, p
    assert p.stat().st_size < 2_000_000, p
    if p.suffix != '.jar' and p.name != 'publish.py': assert not BAD.search(p.read_bytes()), f'referencia interna en {p}'
print('Publicando:', *[p.relative_to(ROOT).as_posix() for p in paths], sep='\n', flush=True)
existing = gh('api', f'repos/{REPO}', ok=True)
repo = json.loads(existing) if existing else api('user/repos', {'name': NAME,
    'description': 'BT Scanner: el móvil Android como escáner de códigos de barras por Bluetooth LE para el PC (Web Bluetooth).',
    'private': False, 'auto_init': True})
branch = repo['default_branch']
parent = api(f'repos/{REPO}/git/ref/heads/{branch}')['object']['sha']
base = api(f'repos/{REPO}/git/commits/{parent}')['tree']['sha']
tree = []
for p in paths:
    blob = api(f'repos/{REPO}/git/blobs', {'content': base64.b64encode(p.read_bytes()).decode(), 'encoding': 'base64'})
    tree.append({'path': p.relative_to(ROOT).as_posix(), 'mode': '100644', 'type': 'blob', 'sha': blob['sha']})
newtree = api(f'repos/{REPO}/git/trees', {'base_tree': base, 'tree': tree})
commit = api(f'repos/{REPO}/git/commits', {'message': f'BT Scanner {VERSION}', 'tree': newtree['sha'], 'parents': [parent]})
api(f'repos/{REPO}/git/refs/heads/{branch}', {'sha': commit['sha'], 'force': False}, method='PATCH')
notes = (f'BT Scanner {VERSION}. Android 8.0 o superior.\n\n'
         'El móvil como escáner de códigos de barras para el PC por Bluetooth LE:\n'
         '- CODE 128 / GS1-128, CODE 39/93, EAN, UPC, ITF, QR, DataMatrix, PDF417.\n'
         '- Gatillo en pantalla o con los botones de volumen, modo continuo, linterna.\n'
         '- Confirmación de cada lectura desde el PC (verde/rojo) e historial con reenvío.\n'
         '- Se actualiza desde esta página (pregunta antes de instalar).\n\n'
         'APK firmada; compruébala con SHA256SUMS.txt.')
if gh('api', f'repos/{REPO}/releases/tags/{TAG}', ok=True): sys.exit(f'STOP: la release {TAG} ya existe; sube versionName')
api(f'repos/{REPO}/releases', {'tag_name': TAG, 'target_commitish': commit['sha'], 'name': f'BT Scanner {VERSION}',
    'body': notes, 'draft': False, 'prerelease': False})
print(gh('release', 'upload', TAG, str(apk), str(sums), '--repo', REPO), flush=True)
release = api(f'repos/{REPO}/releases/tags/{TAG}')
(ROOT/'dist/publication.json').write_text(json.dumps(release, indent=2), encoding='utf-8')
print(json.dumps({'repo': repo['html_url'], 'release': release['html_url'],
    'assets': [(a['name'], a['browser_download_url']) for a in release['assets']]}, indent=2))
