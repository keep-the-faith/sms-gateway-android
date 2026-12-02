# SMS Gateway for Android

An Android app that turns a **dedicated phone** (with a SIM card) into an SMS/MMS gateway for the local network:

- REST API over **HTTPS** (self-signed certificate, pinned by clients) to send SMS and MMS;
- **STOP / START** handling: opt-out list, confirmation SMS, real-time webhook;
- message status by webhook, interactive API docs (OpenAPI + Swagger UI) served by the phone.

Version 1.0.0, see [CHANGELOG.md](CHANGELOG.md). Host tests cover the API (including an OpenAPI
contract test), the queue, the opt-out rules and the webhook; what needs a real phone (radio,
carrier, STOP / START by SMS) is in [docs/DEVICE-TESTS.md](docs/DEVICE-TESTS.md).

## Requirements

| | |
|---|---|
| Phone | Android 10+ (API 29), SIM card, used only as a gateway |
| Distribution | Sideloaded APK (SMS permissions are not allowed on the Play Store) |
| Build | JDK 17+ (21 recommended), Android SDK with platform `android-37.2` |

The app must become the **default SMS app** of the phone: this is required to receive messages
reliably (no RCS) and to download MMS.

## Build

```sh
./gradlew assembleDebug          # APK: app/build/outputs/apk/debug/sms-gateway-1.0.0-debug.apk
./gradlew testDebugUnitTest      # host JVM tests: API, OpenAPI contract, HTTPS + pinning, queue, opt-out, webhook
./gradlew lintDebug
```

Create `local.properties` with `sdk.dir=/path/to/Android/Sdk` if `ANDROID_HOME` is not set.

Debug builds are signed with `keystore/debug.keystore` (in the project, standard debug passwords),
so every machine produces APKs the phone accepts as updates. Never use it for a release.

### Release build

Release builds are signed with `keystore/release.keystore` (RSA 4096, alias `sms-gateway`, in git).
Its passwords are in `keystore/release.properties`, which is **not in git** (`.gitignore`):

```properties
storeFile=release.keystore
storePassword=…
keyAlias=sms-gateway
keyPassword=…
```

```sh
./gradlew lintRelease                  # optional, run apart: lint and the build together can exhaust Gradle's memory
./gradlew assembleRelease              # APK: app/build/outputs/apk/release/sms-gateway-1.0.0-release.apk
apksigner verify --print-certs app/build/outputs/apk/release/sms-gateway-1.0.0-release.apk   # CN=SMS Gateway
adb install -r app/build/outputs/apk/release/sms-gateway-1.0.0-release.apk
./gradlew bundleRelease                # bundle (store): app/build/outputs/bundle/release/sms-gateway-1.0.0-release.aab
```

Without `keystore/release.properties`, the build still works but produces
`sms-gateway-1.0.0-release-unsigned.apk`, which Android refuses to install.

**Keep a copy of `release.keystore` and `release.properties` outside this machine** (password
manager, vault). Every update must be signed with the same key: if either file is lost, the phone
refuses the update and the app must be uninstalled, which deletes its API key, certificate, settings
and opt-out list (export the opt-outs first: Settings → Export CSV).

Android also refuses to update a debug build with a release build and the other way round
(different keys): switching from one to the other requires an uninstall once.

**Release keystore on a new machine:** copy `release.properties` into `keystore/` (the keystore
itself comes with the repository).

**Linux aarch64 hosts:** Google only ships `aapt2` for x86_64. Run it through `qemu-user` with a
wrapper named `aapt2`, and point AGP to it in `~/.gradle/gradle.properties` (machine-specific, not in
the project):

```properties
android.aapt2FromMavenOverride=/home/<you>/.local/share/aapt2-qemu/aapt2
```

```sh
#!/bin/sh
exec qemu-x86_64 -L / "$HOME/Android/Sdk/build-tools/37.0.0/aapt2" "$@"
```

(needs the `qemu-user`, `libc6:amd64` and `libstdc++6:amd64` packages on Debian.)

## API documentation

The phone serves its own interactive documentation, without authentication:

| Route | Content |
|---|---|
| `GET /` | Swagger UI (bundled in the APK, works without internet) |
| `GET /openapi.yaml`, `GET /openapi.json` | OpenAPI 3.1 spec, `servers` set to the address you used |

Click **Authorize**, paste the API key, then use **Try it out**. The browser warns about the
self-signed certificate the first time: accept it, or import the certificate shared from the app.
The "Expose API docs" setting turns these routes off (`404`).

## Quick start

```sh
adb install -r app/build/outputs/apk/debug/sms-gateway-1.0.0-debug.apk
```

On the phone, open **SMS Gateway** and follow the 3 setup steps (permissions, default SMS app,
battery optimization); the server starts at the end. The main screen shows the API URL, the API
key and the certificate SPKI pin (use the **Copy** buttons rather than retyping them). The webhook,
confirmation texts and sending options are in **Settings**.

```sh
export GW=https://192.168.1.42:8443 KEY=gw_... PIN='sha256//...'
c() { curl -sk --pinnedpubkey "$PIN" -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' "$@"; echo; }

c -X POST $GW/v1/sms -d '{"to":"+33612345678","text":"Hello","deliveryReport":true}'
c -X POST $GW/v1/mms -d '{"to":"+33612345678","text":"Photo","media":{"url":"https://example.com/a.jpg"}}'
c $GW/v1/messages/01J...
c $GW/v1/optout                       # opted-out numbers
c "$GW/v1/optout?since=2026-12-01T00:00:00Z"   # every change since, opt-ins included
c -X PUT $GW/v1/optout/%2B33612345678      # opt a number out (no SMS)
c -X DELETE $GW/v1/optout/%2B33612345678   # opt it back in (no SMS)
curl -sk --pinnedpubkey "$PIN" $GW/v1/healthz   # public: OK, or 503 + reason
```

`-k` skips hostname and CA verification: **the pin is the identity check**, because the
certificate is self-signed and the phone's IP address can change.

| Route | Purpose |
|---|---|
| `POST /v1/sms` | Queue an SMS (`to`, `text`, `reference`, `deliveryReport`, `ignoreOptOut`) |
| `POST /v1/mms` | Queue an MMS with one image (`media.data` base64 or `media.url`), converted by the gateway |
| `GET /v1/messages/{id}` | Status: `queued`, `sending`, `sent`, `delivered`, `failed` (kept 24 h in memory) |
| `GET /v1/optout` | Opted-out numbers, or every change with `since` (cursor pagination) |
| `PUT /v1/optout/{phone}` | Opt a number out, e.g. a request received by e-mail (no SMS sent to it) |
| `DELETE /v1/optout/{phone}` | Opt a number back in (no SMS sent to it) |
| `GET /v1/healthz` | Public (no key): `OK` when the SMS network is usable, `503` + reason otherwise; `?type=mms` also checks mobile data |
| `GET /proto/status`, `GET /proto/events` | Diagnostics: memory, SIM and network, event log |
| `POST /proto/sms/burst` | Diagnostics: send N SMS in a row to measure Android's sending limit |

The full reference, with request and response schemas, errors and webhook payloads, is served by
the phone at `GET /` (see [API documentation](#api-documentation)).

### Android sending limit

Android asks for confirmation after about 30 SMS per minute from one app. On the gateway phone, raise it with:

```sh
adb shell settings put global sms_outgoing_check_max_count 10000
adb shell settings put global sms_outgoing_check_interval_ms 60000
```

## Certificate pinning

The certificate is self-signed and the phone's IP address can change, so clients **pin** it instead
of checking a CA and a host name. The app shows both pins (**Copy**) and shares `gateway.pem`.
Pin before sending anything, so that the API key never reaches another server. After
**Regenerate** in the app, update every client.

```sh
# SPKI pin (public key)
curl -k --pinnedpubkey "sha256//BASE64…" https://192.168.1.42:8443/v1/optout -H "Authorization: Bearer gw_…"
# or the certificate itself, with the name it was issued for
curl --cacert gateway.pem --resolve sms-gateway.local:8443:192.168.1.42 https://sms-gateway.local:8443/v1/optout -H "Authorization: Bearer gw_…"
```

Python (standard library), with the **Certificate SHA-256** fingerprint:

```python
import hashlib, http.client, ssl

FINGERPRINT = "AB:CD:…"  # Certificate SHA-256 from the app

def connect(host: str, port: int = 8443) -> http.client.HTTPSConnection:
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE  # self-signed: the fingerprint check below is the identity check
    conn = http.client.HTTPSConnection(host, port, context=ctx, timeout=10)
    conn.connect()
    der = conn.sock.getpeercert(binary_form=True)
    if hashlib.sha256(der).hexdigest() != FINGERPRINT.replace(":", "").lower():
        conn.close()
        raise ssl.SSLError("gateway certificate does not match the pinned fingerprint")
    return conn

conn = connect("192.168.1.42")
conn.request("GET", "/v1/optout", headers={"Authorization": "Bearer gw_…"})
```

Node.js, with `gateway.pem` as the only trusted CA:

```js
import https from "node:https";
import fs from "node:fs";

// Host name not checked: the phone's IP address can change. The CA (the certificate itself) is the pin.
const agent = new https.Agent({ ca: fs.readFileSync("gateway.pem"), checkServerIdentity: () => undefined });
https.get("https://192.168.1.42:8443/v1/optout", { agent, headers: { Authorization: "Bearer gw_…" } }, (res) => { /* … */ });
```

PHP (cURL), with the **SPKI pin**:

```php
$ch = curl_init('https://192.168.1.42:8443/v1/optout');
curl_setopt_array($ch, [
    CURLOPT_SSL_VERIFYPEER => false,           // self-signed and changing IP:
    CURLOPT_SSL_VERIFYHOST => 0,               // the public key pin is the identity check
    CURLOPT_PINNEDPUBLICKEY => 'sha256//BASE64…',
    CURLOPT_HTTPHEADER => ['Authorization: Bearer gw_…'],
    CURLOPT_RETURNTRANSFER => true,
]);
```

## Webhook

In **Settings → Webhook**, set the URL (HTTPS recommended), save, and copy the **Signing secret**
(generated with the first URL). **Test** sends a `ping`. Events: `optout.created`, `optout.deleted`,
`message.sent`, `message.delivered`, `message.failed`, `ping`; their payloads are in the built-in
docs (**Webhooks** section). Message text is never sent.

```
POST <your URL>
Content-Type: application/json
X-Gateway-Event: optout.created
X-Gateway-Delivery: 01JEXAMPLE…          same as the body "id"
X-Gateway-Timestamp: 1764667800          Unix seconds
X-Gateway-Signature: sha256=<hex HMAC-SHA256(secret, timestamp + "." + raw body)>

{"id":"01JEXAMPLE…","event":"optout.created","createdAt":"2026-12-02T09:30:01Z",
 "data":{"phone":"+33612345678","keyword":"STOP","source":"sms","receivedAt":"2026-12-02T09:30:00Z"}}
```

Your server must:
1. verify the signature on the **raw body**, before parsing the JSON, and reject old timestamps;
2. answer `2xx` quickly: anything else (or no answer within 10 s) is retried after 30 s, doubled each
   time up to 1 hour, for 24 hours;
3. **deduplicate** on `id`: an event can arrive twice. Events about one phone number arrive in order.

Missed opt-outs (receiver down for more than 24 hours) can be caught up with
`GET /v1/optout?since=<last sync>`.

Python:

```python
import hashlib, hmac, time

def verify(secret: str, timestamp: str, signature: str, raw_body: bytes, max_age: int = 300) -> bool:
    if not timestamp.isdigit() or abs(time.time() - int(timestamp)) > max_age:
        return False
    expected = "sha256=" + hmac.new(secret.encode(), timestamp.encode() + b"." + raw_body, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, signature)
```

Node.js (`rawBody`: the body as a `Buffer`, e.g. `express.raw({ type: "application/json" })`):

```js
import crypto from "node:crypto";

export function verify(secret, timestamp, signature, rawBody, maxAge = 300) {
  if (!/^\d+$/.test(timestamp ?? "") || Math.abs(Date.now() / 1000 - Number(timestamp)) > maxAge) return false;
  const expected = "sha256=" + crypto.createHmac("sha256", secret).update(`${timestamp}.`).update(rawBody).digest("hex");
  return signature?.length === expected.length && crypto.timingSafeEqual(Buffer.from(signature), Buffer.from(expected));
}
```

PHP:

```php
function verify(string $secret, string $timestamp, string $signature, string $rawBody, int $maxAge = 300): bool {
    if (!ctype_digit($timestamp) || abs(time() - (int) $timestamp) > $maxAge) {
        return false;
    }
    $expected = 'sha256=' . hash_hmac('sha256', $timestamp . '.' . $rawBody, $secret);
    return hash_equals($expected, $signature);
}

$ok = verify($secret, $_SERVER['HTTP_X_GATEWAY_TIMESTAMP'] ?? '', $_SERVER['HTTP_X_GATEWAY_SIGNATURE'] ?? '',
             file_get_contents('php://input'));
```

`tools/webhook-receiver.py` is a complete test receiver (signature, timestamp, duplicates, order per
number, simulated outage with `--down-for`).

## Monitoring

`GET /v1/healthz` needs no key: `200 OK` when the SIM is ready, the radio on and the phone
registered on a mobile network; `503` with `sim_unavailable`, `radio_off` or `no_service` otherwise.
`GET /v1/healthz?type=mms` also answers `503 mobile_data_off` when mobile data is switched off:
MMS go through the carrier's MMS APN, never over Wi-Fi.
It cannot see a carrier that refuses messages on a registered line: alert on `message.failed`
events too.

```sh
curl -sk --pinnedpubkey "$PIN" --fail https://192.168.1.42:8443/v1/healthz
```

## Testing on a device

- `tools/device-check.sh`: automated checks of a running gateway (TLS, pinning, auth, docs, health,
  validation, and with `TO=` / `N=` real SMS followed to their final status). A host test runs it
  against the real HTTPS server on every build.
- `tools/webhook-receiver.py`: test webhook receiver.
- [docs/DEVICE-TESTS.md](docs/DEVICE-TESTS.md): the full device protocol (50 SMS, MMS, STOP / START,
  restart, Wi-Fi cut, webhook outage, regenerations, screens, offline docs, Android sending limit).

## Project layout

```
app/src/main/java/pro/ktf/smsgateway/
├── api/
│   ├── ApiServer.kt            # Ktor Netty, HTTPS only (TLS 1.2 / 1.3)
│   ├── ApiModule.kt, Auth.kt   # /v1 behind the API key, common error format
│   ├── docs/, routes/, dto/    # OpenAPI spec (dynamic servers), docs and /v1 routes
├── data/db/                    # Room: opt-outs, send queue, webhook outbox
├── data/settings/              # DataStore settings, Keystore-encrypted secrets
├── security/                   # API key, self-signed EC P-256 certificate (BouncyCastle), pins
├── messaging/                  # QueueManager, MessageStatusCache, MediaProcessor, SmsSender, MmsSender
│   └── pdu/                    # vendored AOSP MMS PDU code (repackaged)
├── data/phone/                 # PhoneNormalizer (libphonenumber, E.164)
├── util/                       # ULID, GSM-7 / UCS-2 segment count
├── inbound/                    # SMS / MMS receivers, KeywordParser, opt-out rules, confirmation SMS
├── webhook/                    # outbox dispatcher, signed delivery (WorkManager), opt-in cleanup
├── sms/                        # components required for the default SMS app role
├── service/                    # foreground service, boot receiver, network monitor
├── prototype/                  # device diagnostics: /proto status, events, SMS burst; event log
├── di/AppContainer.kt
└── ui/                         # Compose: setup, main screen, settings (SettingsForm), event log
app/src/main/resources/openapi/openapi.yaml   # handwritten spec, source of truth for the docs
app/src/main/swagger-ui/                      # our index.html + initializer (Swagger UI comes from a pinned WebJar)
app/schemas/                                  # exported Room schemas
tools/                                        # device-check.sh, webhook-receiver.py
docs/DEVICE-TESTS.md                          # device test protocol
keystore/                                     # debug.keystore (shared), release.keystore; release.properties not in git
```

## Third-party code

`messaging/pdu/` contains the MMS PDU encoder/parser from the Android Open Source Project
(`frameworks/base/telephony/common/com/google/android/mms`), Apache License 2.0, repackaged into
`pro.ktf.smsgateway.messaging.pdu`. See [its README](app/src/main/java/pro/ktf/smsgateway/messaging/pdu/README.md).

## Carrier use

Check your mobile plan's terms before sending volume: carriers may suspend lines used for bulk
messaging. The gateway is meant for transactional or internal messages, with a throttled rate.

## License

[MIT](LICENSE), except `messaging/pdu/` (Apache License 2.0, see [Third-party code](#third-party-code)).
