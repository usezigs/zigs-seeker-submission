# Play Store release checklist

This file tracks what the repository already provides for a Google Play release and what the
owner still has to supply. Nothing here creates accounts, uploads builds or handles real keys.

## Build a release bundle

```sh
./android/gradlew -p android :app:bundleRelease \
  -PzigsVersionCode=2 -PzigsVersionName=0.2.0
# -> android/app/build/outputs/bundle/release/app-release.aab
```

### Upload key

The release build signs with the upload key when all four values are set, either as
environment variables or in `android/keystore.properties` (git-ignored, as are `*.jks` and
`*.keystore`). Environment variables take precedence. Setting only some values fails the build.
With none set, the bundle is built unsigned.

| Environment variable | `keystore.properties` key |
| --- | --- |
| `ZIGS_UPLOAD_STORE_FILE` | `storeFile` (absolute, or relative to `android/`) |
| `ZIGS_UPLOAD_STORE_PASSWORD` | `storePassword` |
| `ZIGS_UPLOAD_KEY_ALIAS` | `keyAlias` |
| `ZIGS_UPLOAD_KEY_PASSWORD` | `keyPassword` |

Create the upload key once and keep it, with its passwords, outside the repository:

```sh
keytool -genkeypair -keystore zigs-upload.jks -alias upload \
  -keyalg RSA -keysize 4096 -validity 10000
```

Enroll in Play App Signing so Google holds the app signing key and the upload key can be reset.

### Versioning

- `versionCode` comes from `-PzigsVersionCode` or `ZIGS_VERSION_CODE` (default `1`). It must
  increase for every upload to any track. One universal bundle covers both ABIs, so no ABI offset
  is needed. A simple scheme is a release counter: 1, 2, 3, …
- `versionName` comes from `-PzigsVersionName` or `ZIGS_VERSION_NAME` (default `0.1.0`) and must
  look like `1.2.3` or `1.2.3-beta.1`. It is shown to users only.

## Done in the repository

| Area | State |
| --- | --- |
| Shrinking | R8 minification and resource shrinking on for `release`. `app/proguard-rules.pro` keeps the JNI bridge classes and their native `dispatch` methods. |
| Native libraries | `arm64-v8a` and `x86_64` only, for all six libraries (four Zigs, Tor, AndroidX graphics). Stored uncompressed (`extractNativeLibs=false`). |
| 16 KB page size | Every `.so` has 16 KB (`0x4000`) LOAD alignment (NDK r28 default, Tor 0.4.9.17 prebuilts), and the APK passes `zipalign -c -P 16`. |
| Native symbols | `debugSymbolLevel = SYMBOL_TABLE` puts symbol files in the bundle for Play crash reports. The R8 mapping file is included as well. |
| SDK levels | `minSdk` 33, `targetSdk` 36, `compileSdk` 37.2. |
| Network security | Release has `usesCleartextTraffic=false` and no network security config, so it trusts system CAs only and allows no cleartext. The loopback cleartext exception exists only in `src/debug`. |
| Backup | `allowBackup=false`, and `zigs_data_extraction.xml` excludes all domains from cloud backup and device transfer. Signing shares stay out of Google backups. Users move wallets with Zigs recovery files. |
| Debuggable | Release is not debuggable. |

## Permissions (merged release manifest)

| Permission | Why |
| --- | --- |
| `INTERNET` | Relay coordination, Zcash lightwalletd, Solana RPC, swap quotes, Tor. |
| `USE_BIOMETRIC` | Optional device protection for the saved signing share. |
| `POST_NOTIFICATIONS` | Optional private message notifications. Requested at runtime when the user turns them on. |
| `app.zigs.android.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Added by AndroidX Core. Signature-level, needs no declaration. |

There are no location, camera, contacts, SMS, storage, accounts, accessibility,
`QUERY_ALL_PACKAGES` or foreground service permissions. File import and export use the system
document picker. `<queries>` names only the configured website browser package.

## Data safety form (draft for the owner to confirm)

The app has no analytics, advertising or crash reporting SDKs. Wallet keys, signing shares and
recovery files stay on the device. Draft answers:

- **Data collected by the developer:** none stored in readable form. The Zigs relay receives
  end-to-end encrypted coordination records and Business workspace records.
- **Data shared with third parties:** **Financial info → Other financial info**. Wallet addresses and transactions go to blockchain services (Zcash lightwalletd,
  Solana RPC providers, Helius) and swap quotes to NEAR Intents, all for app functionality. The
  optional Laso card feature sends the Solana account and sign-in message to Laso.
- **Encryption in transit:** yes (HTTPS only, optional Tor).
- **Deletion:** wallets are deleted on the device. Business workspace data on the relay needs an
  owner-defined deletion path and a request URL before the form is submitted.
- **Device or other IDs:** none. Network services see the device IP unless Tor is used.

Confirm each item against the production services and the privacy policy before submitting.

## Digital Asset Links and app links

- The app handles only custom schemes today (`zigs://join`, `zigs://chat`, `zigs://pay/request/`,
  `zcash:`, `solana:`) and text shares, so no `assetlinks.json` is needed for the current links.
- **Website connection.** When `zigsWebsiteBrowserPackage` and
  `zigsWebsiteBrowserCertificateSha256` are set, the app checks the `use_as_origin` relation with
  `https://app.zigs.app` before opening a Custom Tabs message channel. The site must then
  publish `/.well-known/assetlinks.json` with that relation for `app.zigs.android`.
- **HTTPS app links (optional).** To open `https://<domain>/join/...` in the app, add an
  `android:autoVerify="true"` intent filter for the real domain and publish:

```json
[{
  "relation": ["delegate_permission/common.handle_all_urls",
               "delegate_permission/common.use_as_origin"],
  "target": {
    "namespace": "android_app",
    "package_name": "app.zigs.android",
    "sha256_cert_fingerprints": ["<Play app signing key SHA-256>", "<upload key SHA-256>"]
  }
}]
```

Take the fingerprints from **Play Console → App integrity → App signing**. The app signing
key fingerprint is the one users' devices see. Serve the file over HTTPS with
`Content-Type: application/json` and no redirects.

## Policy decisions

- **Plan payments (decided).** Optional Pro (0.2 SOL per wallet per month) and Business Pro
  (1 SOL per business per month) stay paid in SOL in the Play build. There is no Play Billing,
  and plan purchases are not hidden. Describe them in the store listing and in the reviewer
  notes (**App content → App access** instructions) as wallet payments: SOL sent from the
  user's own wallet, not a Google Play purchase.
  *Remaining risk:* Google Play's Payments policy generally requires Play Billing for in-app
  digital subscriptions, so review may still reject the build or ask for Play Billing. If it
  does, the options are adding Play Billing or removing plan purchases from the Play build.
- **Financial features declaration.** Declare a non-custodial cryptocurrency wallet in **App
  content → Financial features**. Check per-country rules for swaps and the Laso card feature.
- **Account deletion.** If Business workspaces count as accounts, Play requires in-app and web
  deletion paths.

## Still required from the owner

- [ ] Upload key (`keytool` above) stored safely, and Play App Signing enrollment.
- [ ] Google Play developer account and app entry for `app.zigs.android`.
- [ ] Store listing: name, short and full description, 512×512 icon, 1024×500 feature graphic,
      phone screenshots (2–8; optionally 7″ and 10″ tablet), category, contact email.
- [ ] Privacy policy URL, plus a matching Data safety form (draft above).
- [ ] Content rating questionnaire, target audience, ads declaration (no ads), financial features.
- [ ] `assetlinks.json` on the real domain with the Play app signing fingerprint, if website
      connection or HTTPS app links are enabled.
- [ ] Decision on account deletion (above).
- [ ] Review notes describing Pro and Business Pro as wallet payments in SOL (above).
- [ ] Testing on physical arm64 phones, including a 16 KB page size device or emulator image,
      before production rollout. Start with an internal testing track.

## Local verification

Run these after changing the build. Use a throwaway key that is never committed.

```sh
./android/gradlew -p android :app:bundleRelease
jarsigner -verify android/app/build/outputs/bundle/release/app-release.aab
java -jar bundletool.jar build-apks --bundle=android/app/build/outputs/bundle/release/app-release.aab \
  --output=zigs.apks --ks=<throwaway.jks> --ks-key-alias=<alias>
java -jar bundletool.jar install-apks --apks=zigs.apks
adb shell am start -W -n app.zigs.android/.MainActivity
```

To check 16 KB alignment, unzip the bundle and run
`llvm-readelf -lW base/lib/*/*.so` (every LOAD `Align` must be `0x4000`). Build a universal APK
with `--mode=universal` and run `zipalign -c -P 16 -v 4` on it.
