# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0] - 2026-12-20

First release.

### Added

- HTTPS API on the local network (Ktor Netty, TLS 1.2 / 1.3), with a self-signed EC P-256
  certificate generated on the phone and pinned by clients (SHA-256 fingerprint, SPKI pin,
  shareable `gateway.pem`). API key (`gw_…`) checked in constant time. Secrets encrypted with a key
  from the Android Keystore.
- `POST /v1/sms`: numbers normalized to E.164, text up to 1600 characters (GSM-7 / UCS-2 segment
  count returned), optional delivery report, client `reference`, `ignoreOptOut` behind a setting.
- `POST /v1/mms`: one image as base64 or URL, converted when received (orientation, metadata
  removed, resized and compressed to fit the carrier and app MMS limits; animated GIFs kept when
  they fit). The carrier's answer (M-Send.conf) is checked: a refused MMS fails with its reason
  (`mms_service_denied`, `mms_lack_of_prepaid`, `mms_rejected`…), never `sent`.
- `GET /v1/messages/{id}`: status from the queue, or from memory for 24 hours once finished.
  `error` is also set while a message waits for a retry (`queued` or `sending` after a failed
  attempt, e.g. `mms_no_data_network`).
- Send queue stored in Room: system messages first, one send at a time with a configurable delay,
  capacity limit, retries of transient errors, resumes after a restart.
- STOP / START by SMS and MMS (the gateway is the default SMS app; other messages are ignored, never
  stored): opt-out list, confirmation SMS only when the status changes, at most one per number and
  type every 24 hours. `GET /v1/optout` (current list or changes since a date),
  `PUT /v1/optout/{phone}` and `DELETE /v1/optout/{phone}` (no SMS sent).
- Webhook: `optout.*`, `message.*` and `ping` events, HMAC-SHA256 signature, outbox delivered in
  order per phone number, retried for 24 hours. The "Test" button sends a `ping` and tells what to
  check when it fails (URL, signing secret and clock, redirect, server error).
- `GET /v1/healthz` (no key): `OK` when the SMS network is usable, `503` with the reason otherwise.
  `?type=mms` also checks that mobile data is on (`503 mobile_data_off`).
- Interactive API docs served by the phone (Swagger UI bundled, OpenAPI 3.1 spec with the
  `webhooks` section), can be turned off.
- Screens: setup (permissions, default SMS app, battery), main screen (URL, key, certificate,
  webhook, SIM, batch progress, messages with masked numbers), settings (sending, SIM, keywords,
  confirmation texts, webhook, CSV export of opt-outs), event log (one `sms.result` /
  `mms.result` entry per send attempt, failures included).
- Foreground service kept awake with the screen off, restarted at boot.
- Tests on the host, including an OpenAPI contract test (every example, real response and webhook
  payload validated against the spec). `tools/device-check.sh`, `tools/webhook-receiver.py` and the
  device protocol in `docs/DEVICE-TESTS.md`.
- Release signing with `keystore/release.keystore`, passwords kept out of git.
- MIT license.
