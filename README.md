# BT Scanner

Convierte un móvil Android en un escáner de códigos de barras que manda cada lectura a un PC por **Bluetooth LE**, como una pistola de escaneo.

- El móvil hace de periférico Bluetooth LE (servidor GATT) y anuncia un servicio propio.
- En el PC, una página web (Chrome o Edge, con Web Bluetooth) se conecta al móvil y recibe las lecturas.
- La web confirma cada lectura y el móvil la marca como **Recibido** (verde) o con error (rojo).

## La app

- Lee CODE 128 (incl. GS1-128/SSCC), CODE 39/93, EAN-13/8, UPC-A/E, ITF, QR, DataMatrix y PDF417 (ZXing).
- Gatillo **ESCANEAR** (mantener o tocar), también con los botones de volumen.
- Modo continuo (ignora el mismo código 2,5 s), linterna, entrada manual.
- Historial de las últimas 40 lecturas; toca una para reenviarla.
- Pitido y vibración; se mantiene conectada en segundo plano (notificación con botón *Apagar*).
- Se actualiza sola desde las releases de este repositorio (siempre pregunta antes de instalar).
- Android 8.0 o superior. Sin anuncios ni analítica; Internet solo para buscar actualizaciones.

## Protocolo (para conectar tu propia web)

Servicio `6e5a0001-5c1d-4b6f-9a2e-a7b3c0de2026`

| Característica | UUID | Sentido | Mensajes |
|---|---|---|---|
| SCAN | `6e5a0002-5c1d-4b6f-9a2e-a7b3c0de2026` | móvil → PC (notify) | `S\tid\tformato\tcódigo`, `H\tversión\tnombre` |
| CMD | `6e5a0003-5c1d-4b6f-9a2e-a7b3c0de2026` | PC → móvil (write) | `A\tid\tok\|err\ttexto` (confirmación), `P\tpágina`, `M\taviso` |

Texto ASCII, campos separados por TAB y codificados con `encodeURIComponent`, cada línea termina en `\n`.
Las notificaciones llegan troceadas al tamaño del MTU (mínimo 20 bytes): junta los trozos hasta el `\n`.

```js
const dev = await navigator.bluetooth.requestDevice({ filters: [{ services: ['6e5a0001-5c1d-4b6f-9a2e-a7b3c0de2026'] }] });
const svc = await (await dev.gatt.connect()).getPrimaryService('6e5a0001-5c1d-4b6f-9a2e-a7b3c0de2026');
const scan = await svc.getCharacteristic('6e5a0002-5c1d-4b6f-9a2e-a7b3c0de2026');
const cmd = await svc.getCharacteristic('6e5a0003-5c1d-4b6f-9a2e-a7b3c0de2026');
let buf = '';
scan.addEventListener('characteristicvaluechanged', e => {
  buf += new TextDecoder().decode(e.target.value);
  let i; while ((i = buf.indexOf('\n')) >= 0) {
    const f = buf.slice(0, i).split('\t').map((x, k) => k ? decodeURIComponent(x) : x); buf = buf.slice(i + 1);
    if (f[0] === 'S') { console.log('Leído', f[3]); cmd.writeValue(new TextEncoder().encode(`A\t${f[1]}\tok\tRecibido\n`)); }
  }
});
await scan.startNotifications();
```

## Compilar

`python scripts/build.py` con JDK 17 y Android Build Tools (sin Gradle). Variables: `JAVA_HOME`, `ANDROID_BUILD_TOOLS`, `ANDROID_JAR`, `BTS_KEYSTORE`, `BTS_STORE_PASS`.
Pruebas en el PC (protocolo + lectura de códigos en fotogramas sintéticos): `tests/java/.../LogicTest.java`.

ZXing core 3.5.3 (Apache 2.0) incluido en `libs/`.
