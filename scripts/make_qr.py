"""Download the published APK, verify its sha256, and render a QR code pointing at it."""
from pathlib import Path
import sys, json, urllib.request, hashlib
sys.path.insert(0, str(Path.home()/'.aki/tmp/mishi-toolchain/python-libs'))
import qrcode
from PIL import Image, ImageDraw, ImageFont
ROOT = Path(__file__).resolve().parents[1]
release = json.loads((ROOT/'dist/publication.json').read_text(encoding='utf-8'))
asset = next(a for a in release['assets'] if a['name'].endswith('.apk'))
url = asset['browser_download_url']
with urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': 'BTScannerReleaseVerifier'}), timeout=120) as r:
    data = r.read()
sha = hashlib.sha256(data).hexdigest()
assert sha == (ROOT/'dist/SHA256SUMS.txt').read_text().split()[0], 'remote APK hash mismatch'
qr = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_M, box_size=10, border=4)
qr.add_data(url); qr.make(fit=True)
img = qr.make_image(fill_color='#232f3e', back_color='white').convert('RGB')
canvas = Image.new('RGB', (img.width + 80, img.height + 170), '#ff9900')
canvas.paste(img, (40, 95))
d = ImageDraw.Draw(canvas)
fonts = Path('C:/Windows/Fonts')
d.text((canvas.width//2, 30), 'BT Scanner', font=ImageFont.truetype(str(fonts/'georgiab.ttf'), 40), fill='#232f3e', anchor='mt')
d.text((canvas.width//2, canvas.height-50), 'Descargar BT Scanner ' + asset['name'][10:-4] + ' · Android 8.0+',
       font=ImageFont.truetype(str(fonts/'segoeui.ttf'), 20), fill='#232f3e', anchor='mt')
canvas.save(ROOT/'dist/BTScanner-QR.png')
(ROOT/'dist/download-url.txt').write_text(url + '\n', encoding='utf-8')
print(json.dumps({'url': url, 'remote_sha256': sha, 'qr': str(ROOT/'dist/BTScanner-QR.png')}, indent=2))
