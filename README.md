# ⏻ PC Power

Enciende y apaga el PC de casa desde el móvil Android con un único botón grande, dentro de la app, en un **widget** de la pantalla de inicio o desde **Ajustes rápidos**.

```
pc-power/
├── android/   → app Android (Kotlin + Jetpack Compose + widget con Glance)
├── agent/     → agente para Windows (Python): apaga el PC y dice si está encendido
└── README.md  → esta guía
```

## Cómo funciona

| Acción | Qué hace la app | ¿Necesita algo encendido en el PC? |
|---|---|---|
| **Encender** | Manda un paquete *Wake-on-LAN* (UDP, puertos 9 y 7) al broadcast de la red y a la IP del PC | No: lo despierta la tarjeta de red |
| **Apagar** | `POST http://IP_PC:8765/shutdown` con `Authorization: Bearer <token>` | Sí: el agente |
| **Estado** | `GET /status` cada 3 s con la app abierta (el widget: tras cada acción, cada 3 s hasta confirmarla, y cada 15 min). Responde → encendido; no responde en 2 s → apagado | Sí: el agente |

El botón:

- **Apagado** → levantado, icono gris. **Un toque** lo enciende.
- **Encendido** → hundido, icono y anillo verdes. **Mantener pulsado 1 s** (el anillo se llena en rojo) lo apaga.
- Mientras se confirma, el anillo gira ("Encendiendo…" / "Apagando…"). Si en 90 s no cambia el estado, vuelve atrás y ofrece **Reintentar**.
- En el widget y en Ajustes rápidos, apagar pide un **segundo toque** en menos de 5 s ("¿Apagar? Toca otra vez").

---

## 1. Preparar el PC (una sola vez)

### 1.1 BIOS/UEFI
Entra en la BIOS (normalmente pulsando `Supr` o `F2` al arrancar) y busca en *Power Management* / *Advanced*:

- **Wake on LAN**, **Power On By PCI-E**, **Resume by PCI-E Device** o similar → **Enabled**.
- **ErP Ready**, **EuP 2013**, **Deep Sleep** o **Deep Power Off** → **Disabled** (si no, la tarjeta de red se queda sin corriente al apagar).

Cada fabricante lo llama distinto; en ASUS suele estar en *Advanced → APM*, en MSI en *Settings → Advanced → Wake Up Event Setup*, en Gigabyte en *Settings → Platform Power*.

### 1.2 Adaptador de red
1. Clic derecho en Inicio → **Administrador de dispositivos** → *Adaptadores de red* → tu tarjeta **Ethernet** → **Propiedades**.
2. Pestaña **Opciones avanzadas**:
   - **Wake on Magic Packet** → **Activado**.
   - Si existen: *Wake on pattern match* → Activado; *Energy Efficient Ethernet* / *Green Ethernet* → Desactivado; *Shutdown Wake-On-Lan* → Activado.
3. Pestaña **Administración de energía**:
   - ✅ Permitir que este dispositivo reactive el equipo.
   - ✅ Permitir solo un paquete mágico para reactivar el equipo.

### 1.3 Desactivar el inicio rápido de Windows
Con el inicio rápido activado, "apagar" en realidad hiberna a medias y muchas tarjetas no despiertan.

1. **Panel de control → Opciones de energía → Elegir el comportamiento de los botones de inicio/apagado**.
2. **Cambiar la configuración actualmente no disponible**.
3. Desmarca **Activar inicio rápido (recomendado)** → **Guardar cambios**.

(El instalador del agente avisa si sigue activado.)

### 1.4 Cable Ethernet
El PC tiene que estar conectado **por cable** al router. El Wake-on-LAN por Wi-Fi casi nunca funciona con el PC apagado.

### 1.5 IP fija para el PC
En el router (normalmente `http://192.168.1.1`), busca **DHCP → Reserva de direcciones / IP estática** y asigna siempre la misma IP a la MAC del PC. Así la app siempre lo encuentra.

### 1.6 Cómo saber la MAC y la IP
Abre *Símbolo del sistema* y escribe:

```
ipconfig /all
```

En el bloque de tu adaptador **Ethernet** mira **Dirección física** (la MAC, p. ej. `A8-5E-45-12-34-56`) y **Dirección IPv4**. No hace falta apuntarlas si usas el QR del agente.

### 1.7 Red privada
En **Configuración → Red e Internet → Ethernet**, el tipo de perfil de red debe ser **Privada**. El firewall solo abre el puerto del agente en redes privadas.

---

## 2. Instalar el agente en Windows

### Opción A (recomendada): descargar el agente ya compilado
1. Ve a la última release: <https://github.com/alebarzal/pc-power/releases/latest>.
2. Descarga **PCPower-agente.zip** y descomprímelo en cualquier carpeta.
3. Doble clic en **install.bat** y acepta el permiso de administrador.

### Opción B: compilarlo tú
1. Instala Python 3.10 o superior desde <https://www.python.org/downloads/> marcando **Add python.exe to PATH**.
2. En la carpeta `agent\`, doble clic en **build.bat** (crea la carpeta `agent\dist\PCPower\` con `PCPower.exe`).
3. Doble clic en **install.bat**.

### Qué hace `install.bat`
- Copia la carpeta del agente (`PCPower.exe` y sus archivos) a `C:\Program Files\PCPower\`. Va en carpeta y no en un solo `.exe` para que arranque al instante al encender el PC (un `.exe` único se descomprime cada vez y tardaba unos 20 s más).
- Crea la configuración en `%APPDATA%\PCPower\config.json` con un **token** aleatorio.
- Registra la tarea programada **PC Power Agente**, que arranca el agente **con Windows, antes de iniciar sesión**, sin ventana (cuenta SYSTEM). Así la app ve el PC encendido aunque esté en la pantalla de bloqueo.
- Pone el **icono de la bandeja** al iniciar sesión (estado, *Mostrar QR para la app*, abrir la carpeta de configuración, salir).
- Abre el puerto **8765/TCP** en el Firewall de Windows **solo para redes privadas**.
- Abre en el navegador una página con el **QR** para configurar la app.

Para quitarlo: **uninstall.bat** (deja la configuración en `%APPDATA%\PCPower`).

### Configuración del agente (`%APPDATA%\PCPower\config.json`)

```json
{
  "port": 8765,
  "token": "…generado…",
  "shutdown_delay": 5,
  "kill_before_shutdown": [],
  "name": ""
}
```

- `kill_before_shutdown`: procesos que se cierran a la fuerza antes de apagar/suspender, por si alguno bloquea el apagado. Ejemplo: `["Steam.exe", "EpicGamesLauncher.exe"]`.
- `name`: nombre que verá la app (vacío = nombre del equipo).
- Tras cambiar algo, reinicia el PC (o ejecuta otra vez `install.bat`).
- El registro está en `%APPDATA%\PCPower\agent.log`.

### API del agente

| Método | Ruta | Token | Respuesta |
|---|---|---|---|
| GET | `/status` | no | `{"online": true, "hostname": "...", "uptime": "...", "version": "1.0.0"}` |
| POST | `/shutdown` | sí | apaga (`shutdown /s /t 5`) |
| POST | `/sleep` | sí | suspende |
| POST | `/hibernate` | sí | hiberna (`shutdown /h`) |
| POST | `/cancel` | sí | cancela el apagado (`shutdown /a`) |
| POST | `/ping` | sí | comprueba el token, no hace nada |
| POST | `/wake` | sí | despierta **otro** equipo: `{"mac": "...", "broadcast": "..."}` (relé para fuera de casa) |

---

## 3. Instalar la app en el móvil

1. En el Samsung, abre la última release (<https://github.com/alebarzal/pc-power/releases/latest>) y descarga **pc-power-X.Y.Z.apk**.
2. Ábrelo. La primera vez Android pedirá permitir **instalar aplicaciones de origen desconocido** para el navegador o "Mis archivos": actívalo y vuelve atrás.
3. Abre **PC Power → ⚙ Ajustes → Escanear QR** y apunta al QR que abrió el instalador (o, en el PC, icono de la bandeja → *Mostrar QR para la app*).
4. Revisa los datos, pulsa **Probar conexión** (debe decir "✔ Conectado… token correcto") y **Guardar**.
5. Widget: mantén pulsado en la pantalla de inicio → **Widgets** → **PC Power**. Ocupa 1×1, como una app (botón redondo y estado debajo); si lo agrandas a 2×2 o más se ve como una tarjeta.
6. Ajustes rápidos: despliega el panel → lápiz de editar → arrastra **PC** a los iconos activos.

El escáner de QR es el de Google Play Services: no pide permiso de cámara.

### Ajustes de la app
- Nombre, MAC (`AA:BB:CC:DD:EE:FF`), IP y broadcast (se rellena solo a partir de la IP; editable).
- Puerto y token del agente.
- **Al apagar**: Apagar / Suspender / Hibernar.
- **Fuera de casa**: estado por internet (llega con el QR), y opcionalmente Tailscale, relé y enlaces de Alexa (ver sección 5).
- Todo se guarda **cifrado** (AES-GCM con clave del Android Keystore).

---

## 4. Comprobar que funciona

1. Con el PC encendido y la app configurada, el botón debe estar **hundido y verde** ("Encendido").
2. **Mantén pulsado 1 s** → "Apagando…" → a los pocos segundos el PC se apaga y el botón se levanta ("Apagado").
3. Espera a que el PC esté totalmente apagado (luces apagadas, ventiladores parados).
4. **Toca el botón** → "Encendiendo…" → el PC arranca. Cuando Windows carga el agente (antes incluso de iniciar sesión), el botón pasa a verde.

Si no enciende:
- Comprueba que el **LED de la tarjeta de red** sigue encendido con el PC apagado. Si está apagado, revisa *ErP* en la BIOS (1.1).
- Revisa el inicio rápido (1.3) y las opciones del adaptador (1.2).
- Prueba a despertarlo desde una suspensión (más fácil) para separar problemas de BIOS.
- La MAC tiene que ser la del adaptador **Ethernet**, no la del Wi-Fi.

Si no apaga o sale "Apagado" con el PC encendido:
- Pulsa **Probar conexión** en Ajustes.
- La red de Windows debe ser **Privada** (1.7).
- Mira `%APPDATA%\PCPower\agent.log`.

---

## 5. Fuera de casa

### Estado y apagado por internet (sin VPN, recomendado)

Desde el agente 1.1.0 y la app 1.3.0 no hace falta nada más: al escanear el QR del agente, la app recibe un **canal secreto** (128 bits aleatorios) en un broker MQTT público ([broker.hivemq.com](https://www.hivemq.com/mqtt/public-mqtt-broker/), por TLS en el puerto 8883).

- El agente deja publicado en `pcpower/<canal>/estado` que el PC está encendido. Si el PC se apaga, se suspende o se queda sin red, el broker publica solo `{"online": false}` (el *last will* de MQTT), en menos de un segundo si el apagado es normal y en unos 45 s si se corta de golpe.
- Fuera de casa, la app lee ese estado (cada 8 s con la app abierta), así que el botón, el widget y Ajustes rápidos muestran si el PC está encendido, y **mantener pulsado apaga** igual que en casa.
- Las órdenes (`pcpower/<canal>/orden`) van firmadas con HMAC-SHA256 del token: el token nunca sale del móvil ni del PC, cada orden caduca a los 2 minutos y no se puede repetir.
- Quien no conozca el canal no ve nada; quien lo conozca solo ve si el PC está encendido, su nombre y desde cuándo. Para desactivarlo, pon `"cloud": false` en `config.json` y reinicia el agente.

Para **encender** desde fuera sigue haciendo falta algo siempre encendido en casa: Alexa (abajo) o un relé.

### Con Tailscale (opcional)

1. Instala [Tailscale](https://tailscale.com) en el PC y en el móvil con la misma cuenta.
2. En la app, **Ajustes → Fuera de casa**, pon la IP de Tailscale del PC (`100.x.y.z`) o su nombre.
3. La red de Tailscale en Windows suele salir como **Pública**; para permitir el agente por ella, en PowerShell como administrador:
   ```powershell
   New-NetFirewallRule -DisplayName "PC Power (Tailscale)" -Direction Inbound -Protocol TCP -LocalPort 8765 -RemoteAddress 100.64.0.0/10 -Action Allow
   ```

Con eso ya puedes **ver el estado y apagar** desde cualquier sitio.

**Encender desde fuera** necesita otro equipo de casa **siempre encendido** (otro PC, un mini PC, una Raspberry con Windows…) con el agente y Tailscale: en la app pon su `IP_tailscale:8765` como **Relé** y su token. La app le pide (`POST /wake`) que mande el paquete mágico dentro de casa.

### Encender y apagar desde fuera con Alexa (sin relé)

Si ya enciendes y apagas el PC con Alexa mediante una skill (p. ej. RemoteRelay), el Echo de casa hace de relé. PC Power puede lanzar esas órdenes a través de rutinas:

1. En [virtualsmarthome.xyz](https://www.virtualsmarthome.xyz/url_routine_trigger/) (con la misma cuenta de Amazon que Alexa) crea **dos** disparadores, p. ej. «Encender PC» y «Apagar PC», y activa la skill **URL Routine Trigger** en la app de Alexa. Cada disparador aparece como un timbre.
2. En la app de Alexa crea dos rutinas:
   - **Cuando** suene «Encender PC» → **Acción**: el PC, estado **Encendido**.
   - **Cuando** suene «Apagar PC» → **Acción**: el PC, estado **Apagado**.
3. Copia el enlace **JSON response** de cada disparador y pégalo en PC Power, **Ajustes → Fuera de casa → Enlace de Alexa para encender / para apagar**. Se guardan cifrados: quien tenga esos enlaces puede encender o apagar tu PC.

Cuando el móvil no está en la Wi-Fi de casa (otra red o datos móviles):

- **Encender**: el botón grande usa el relé si lo hay y, si no, Alexa. Con el estado por internet (o Tailscale) la app confirma cuándo ha arrancado.
- **Apagar**: por internet o Tailscale, la app habla con el agente como en casa. Si no puede saber el estado (agente sin nube, sin conexión con el broker), muestra **«Fuera de casa»** y un botón **«Apagar con Alexa»** (pide confirmación).
- **Sin sonido de timbre**: cada disparador aparece en Alexa como un timbre. En la app de Alexa → **Dispositivos** → el timbre → ⚙️ → **Notificaciones**, desactiva el anuncio del timbre en los dos.

---

## 6. Compilar y publicar (para mí)

Requisitos: Android Studio (o JDK 17+ y el SDK de Android), `gh` con sesión iniciada.

```powershell
cd android
.\crear-keystore.ps1          # solo la primera vez: crea pcpower-release.jks y keystore.properties
.\gradlew.bat assembleRelease # APK en android\app\build\outputs\apk\release\app-release.apk
```

> **Haz copia** de `android\pcpower-release.jks` y `android\keystore.properties`. Sin ellos, las versiones nuevas no se instalan encima de la anterior. No se suben al repositorio.

Publicar una versión:

1. Sube `versionCode` y `versionName` en `android/app/build.gradle.kts`.
2. Añade la entrada nueva **arriba** en `android/app/src/main/assets/changelog.json`.
3. Si cambia el agente: sube `VERSION` en `agent/pcpower_agent.py` y `AGENT_LATEST` en `build.gradle.kts` (la app avisa si el agente del PC es más viejo).
4. Ejecuta:
   ```powershell
   .\publicar.ps1 1.0.1
   ```
   Compila la APK firmada, hace commit y push, y crea la release `v1.0.1` con la APK. GitHub Actions prueba el agente, compila `PCPower.exe` y adjunta **PCPower-agente.zip** a la misma release.

   **O desde GitHub, sin compilar en el PC:** basta con hacer push de los pasos 1-3. El workflow **App Android** compila la APK en cada push que toque `android/` y, si esa versión aún no tiene release, crea `vX.Y.Z` con la APK firmada y lanza el del agente para adjuntar el zip. Para firmar con tu clave necesita los secretos `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD` y `KEY_ALIAS`; súbelos una vez con:
   ```powershell
   cd android
   .\subir-keystore.ps1
   ```
   Sin esos secretos la APK se compila (descargable en el run de Actions) pero no se publica.

### Actualizaciones en la app
- **Novedades**: la primera vez que se abre una versión nueva aparece una hoja con lo nuevo y, plegadas, las versiones anteriores (de `changelog.json`).
- **Aviso de versión nueva**: al abrir la app se consulta `releases/latest` de GitHub; si hay una mayor, aparece un aviso con sus notas y **Actualizar**. Sin internet no se muestra nada.
- **Actualizar desde la app** (desde la 1.2.0): **Actualizar** descarga la APK de la release con barra de progreso (se puede cancelar), comprueba que es de PC Power y más nueva, y abre el instalador de Android. La primera vez Android pide permitir a PC Power **instalar aplicaciones**; al volver, la instalación sigue sola. Android siempre pide confirmar con un toque, y solo acepta la APK si está firmada con la misma clave.
- **Actualización de prueba**: toca **7 veces** el número de versión en Ajustes para simular la `9.9.9` y ver el aviso; **Actualizar** muestra una descarga simulada sin instalar nada. Otros 7 toques la desactivan.

### Pruebas del agente
```powershell
cd agent
python -m unittest test_agent -v
```
Las acciones de energía se sustituyen por funciones falsas: no apaga nada.

---

## Seguridad
- Todas las órdenes exigen el token (comparación en tiempo constante). `/status` no lo exige y solo dice nombre, tiempo encendido y versión.
- El puerto solo se abre en **redes privadas**.
- La app solo habla HTTP con direcciones privadas (`192.168.x`, `10.x`, `172.16–31.x`), de Tailscale (`100.64.0.0/10`) o locales: nunca manda el token a Internet. GitHub va siempre por HTTPS.
- El token se guarda cifrado en el móvil y en `%APPDATA%\PCPower\config.json` en el PC. Si crees que alguien lo tiene, deja `"token": ""` en el archivo, reinicia el PC y vuelve a escanear el QR.
