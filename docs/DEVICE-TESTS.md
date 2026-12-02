# Device tests

Everything the host tests cannot prove: the radio, the carrier, Android's background limits and
the screens. Use a test phone you can read (`TO`) and, for STOP / START, a second phone that can
text the gateway.

Host tests already cover the API contract (every documented response, example and webhook payload
validated against `openapi.yaml`), the opt-out rules, the confirmation limits, the webhook ordering
and signature, and `tools/device-check.sh` itself (run against the real HTTPS server on the host).

## 0. Setup

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On the phone: finish the 3 setup steps (permissions, **default SMS app**, battery). The main
screen must show `● Running`, no "Setup incomplete" card, and the SIM line with the carrier and
signal. Then on the computer:

```sh
export GW=https://192.168.1.42:8443 KEY=gw_... PIN='sha256//...'   # Copy buttons on the main screen
export TO=+336XXXXXXXX                                             # a phone you can read
c() { curl -sk --pinnedpubkey "$PIN" -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' "$@"; echo; }
```

Webhook receiver on the computer (same network), then in the app **Settings → Webhook URL**
`http://<computer IP>:8080/`, **Save**, copy the **Signing secret**, and **Test** (expect `HTTP 200`
and a `ping` line on the receiver):

```sh
WEBHOOK_SECRET=whsec_... tools/webhook-receiver.py --log events.jsonl
```

The receiver rejects bad signatures and old timestamps, and flags duplicates and events out of order
per phone number. Leave it running for the whole protocol.

## 1. Automated API checks

```sh
tools/device-check.sh                       # TLS, pinning, auth, docs, health, validation
TO=$TO tools/device-check.sh                # + one SMS followed to "delivered"
TO=$TO N=50 tools/device-check.sh           # 50 SMS in a row with delivery reports
```

Expected: all `✓`. With the default 5 s delay, 50 SMS take about 4.5 minutes. If Android shows a
"large number of SMS" dialog, apply the ADB workaround (§7) and run again.
On the receiver: one `message.sent` and one `message.delivered` per SMS, no `OUT OF ORDER`.
If messages stay `sent`: the carrier returns no delivery reports (documented limitation).

## 2. MMS

```sh
# A large photo (~8 MB) and an animated GIF:
c -X POST $GW/v1/mms -d "{\"to\":\"$TO\",\"subject\":\"Big\",\"text\":\"8 MB photo\",\"media\":{\"contentType\":\"image/jpeg\",\"data\":\"$(base64 -w0 big.jpg)\"}}"
c -X POST $GW/v1/mms -d "{\"to\":\"$TO\",\"text\":\"GIF\",\"media\":{\"url\":\"https://…/anim.gif\"}}"
c $GW/v1/messages/<id>
```

Expected: `202` with `mediaBytes` under the limit (and `warnings: ["media_converted_static"]` for a
GIF too big to stay animated), then `sent`, and the MMS received with image, text and subject,
the photo upright. Try once with mobile data **off** and Wi-Fi on: Android must still send it.

## 3. STOP / START

From the second phone, text the gateway number:

| Step | Send | Expected on the second phone | Expected events (receiver) |
|---|---|---|---|
| 1 | `STOP` | STOP confirmation SMS | `optout.created` (`source: sms`), then `message.sent` `system:optout-confirmation` |
| 2 | `Stop.` again | nothing | nothing |
| 3 | `start` | START confirmation SMS | `optout.deleted` (`keyword: START`), `message.sent` `system:optin-confirmation` |
| 4 | `STOP` | **no** second STOP confirmation (24 h limit) | `optout.created` only |
| 5 | `START` | **no** second START confirmation | `optout.deleted` only |
| 6 | `STOP` by **MMS** (text "STOP" + any photo) | nothing (24 h limit) | `optout.created` with `source: mms` |
| 7 | `hello` | nothing | nothing; the message is not stored on the phone |

Meanwhile, `c "$GW/v1/optout?since=2026-01-01T00:00:00Z"` follows each change, and
`c -X POST $GW/v1/sms -d "{\"to\":\"<second phone>\",\"text\":\"x\"}"` returns `409 opted_out`
after steps 1, 4 and 6.

Then: `c -X DELETE $GW/v1/optout/%2B33…` → `204`, `optout.deleted` with `source: api`, **no SMS**
to the second phone; a second `DELETE` → `404`. A START from a number that never opted out sends
nothing.

`c -X PUT $GW/v1/optout/%2B33…` → `204`, `optout.created` with `source: api` and `keyword: null`,
**no SMS**; a second `PUT` → `204` with no new event; a `POST /v1/sms` to that number → `409`.

STOP while queued: set **Delay between sends** to 60 s, queue 3 SMS to the second phone, send
`STOP` from it before they go out: they end `failed` / `opted_out` (screen and `message.failed`),
and the STOP confirmation goes out first (high priority).

## 4. Resilience

| Check | How | Expected |
|---|---|---|
| Restart with a queue | Delay 30 s, queue 5 SMS, force-stop the app (Settings → Apps), reopen | The queue resumes; every SMS ends `sent`; nothing sent twice |
| Reboot | Reboot the phone, do not open the app | Notification back after boot; `tools/device-check.sh` passes |
| Screen off | Screen off 10 min, then run `tools/device-check.sh` | All `✓` |
| Wi-Fi cut | Turn Wi-Fi off 2 min while SMS are queued, then on | SMS still sent (radio); API answers again at the same URL once Wi-Fi is back |
| Webhook offline | Stop the receiver, send 3 SMS and a STOP, wait 2 min, restart it with `--down-for 60` | 503s, then every event delivered once, in order per number (no `OUT OF ORDER`) |
| Certificate regenerated | Main screen → Certificate → Regenerate | Old pin refused (`curl` exit 90), new pin works; the server restarted by itself |
| API key regenerated | Main screen → API key → Regenerate | Old key `401` at once, new key works |
| Port change | Settings → Port 9443 → Save | Server on the new port within seconds; queue untouched |
| Health | Airplane mode on, `curl -sk --pinnedpubkey "$PIN" $GW/v1/healthz` | `503 radio_off` (if Wi-Fi stays on), `OK` again after |

## 5. Screens

- Setup: each step turns to `✓ Done` once allowed; "Start the gateway" starts the server.
- Main screen: Copy buttons, Docs opens Swagger UI, Share .pem sends a file that
  `curl --cacert gateway.pem --resolve sms-gateway.local:8443:<ip> https://sms-gateway.local:8443/v1/healthz` accepts.
- Progress: queue 10 SMS; the circle goes 0/10 → 10/10, then "Queue empty", "Last batch: 10 sent".
- List: numbers masked (`+33 6 •• •• 56 78`), confirmations labelled, failures in red with the reason.
- Settings: an emoji in a confirmation text is refused, 161 characters too; Export CSV opens the
  file picker and the file opens in a spreadsheet.

## 6. Swagger UI without internet

From a computer on the gateway network with **no internet access**: open the API URL, accept the
certificate warning, **Authorize** with the key, then **Try it out** on every endpoint. Everything
must load (no CDN) and each call must answer.

## 7. Android sending limit and resource use

Android asks the user to confirm after about 30 SMS per minute from one app (`SmsUsageMonitor`).

1. Current values: `c $GW/proto/status` → `smsUsageMonitor`, or
   `adb shell settings get global sms_outgoing_check_max_count` (`null` = default, 30 per 60 s on AOSP).
2. Burst without the workaround (sends **real** SMS to your own number):
   ```sh
   c -X POST $GW/proto/sms/burst -d "{\"to\":\"$TO\",\"count\":40,\"intervalMs\":0,\"perMessageTimeoutMs\":20000}"
   c $GW/proto/sms/burst     # poll until running=false
   ```
   Expected around message 31: a system dialog on the phone, so items become `timeout`, or
   `limit_exceeded` if the dialog is refused. Note the index.
3. Apply the workaround, wait 1 minute, repeat the burst: expected 40 × `ok`, no dialog.
   ```sh
   adb shell settings put global sms_outgoing_check_max_count 10000
   adb shell settings put global sms_outgoing_check_interval_ms 60000
   ```

Resource use: `c $GW/proto/status` gives `server.startupMs`, `memory.pssKb` and
`memory.heapUsedKb`. Read them after start and after ~100 requests
(`for i in $(seq 100); do c $GW/proto/status >/dev/null; done`): PSS should stay stable and under
~150 MB.

## Results (to fill in)

| Check | Result | Notes |
|---|---|---|
| device-check (no SMS) | | |
| 1 SMS + delivery report | | |
| 50 SMS in a row | | time, failures |
| MMS 8 MB photo | | mediaBytes |
| MMS animated GIF | | warning? |
| STOP / START table (7 steps) | | |
| DELETE | | |
| STOP while queued | | |
| Restart with a queue | | |
| Reboot | | |
| Screen off | | |
| Wi-Fi cut | | |
| Webhook offline then back | | |
| Certificate / key regeneration | | |
| Port change | | |
| Screens | | |
| Swagger UI offline | | |
| Sending limit (dialog at #, workaround) | | |
| Memory after 100 requests | | PSS |
