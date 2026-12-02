# Vendored AOSP MMS PDU code

Source: `platform/frameworks/base`, `telephony/common/com/google/android/mms/` (branch `main`),
Apache License 2.0 — the original license headers are kept in each file.

Local changes (mechanical):
- `com.google.android.mms` and `com.google.android.mms.pdu` repackaged into this package, so these
  classes never clash with the hidden copy in the platform boot classpath;
- `@UnsupportedAppUsage` annotations and their imports removed;
- `PduPersister` and the `util` package are not vendored (they rely on hidden APIs).
