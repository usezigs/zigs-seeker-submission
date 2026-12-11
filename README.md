# Zigs — Solana Seeker Edition

**The first private multisig neobank for shielded Zcash and Solana — directly from your Solana Seeker.**

> **Installable APK (`v1.0.7-seeker`):** [Download `zigs-seeker-v1.0.7-debug.apk`](https://github.com/usezigs/zigs-seeker-submission/releases/download/v1.0.7-seeker/zigs-seeker-v1.0.7-debug.apk) · [All Releases](https://github.com/usezigs/zigs-seeker-submission/releases/tag/v1.0.7-seeker) · SHA-256: `63a196fd83dcab5fce1e92dc0ec11a6ea84cd08396d70b96bef0cd2d0db27457`

Zigs is a native Android (Kotlin + Jetpack Compose) private neobank powered by threshold FROST signing (2-of-3 multi-device or 1-of-1 solo), shielded Zcash & Solana accounts, Private Earn vaults, a unified **Spend** hub (Virtual Cards, Flexa POS SDK, and white-label Bitrefill Gift Cards), embedded Tor privacy, encrypted messaging, and CoinGecko portfolio valuation — extended with Seeker-exclusive hardware custody, permanent Genesis Token Pro, `.skr` Seeker IDs, NFC tap-to-pair/pay, and an Air-Gapped Offline Seeker Signer mode.

- **Full Private Multisig Neobank (inside the APK):** 2-of-3 threshold and 1-of-1 wallets, shielded Zcash + Solana accounts, mobile-first native UX (floating 5-tab pill bar, Vault Hub bottom sheet, scrubbable portfolio charts, tactile numpad + slide-to-confirm, FROST approval ring, Signal-style verified chat), Private Earn (6-vault deck with compounding curve), unified **Spend** (`Cards · Flexa · Gift cards`), unified **Activity** (`Approvals · History`), embedded Tor transport, and local-only CoinGecko USD portfolio charts.
- **Exclusive to Solana Seeker:** Seed Vault hardware co-signer & anti-phishing recovery (`m/44'/501'/49177'/0'`), Air-Gapped Offline Seeker Signer (`004 / OFFLINE SIGNER`), permanent complimentary Zigs Pro via Seeker Genesis Token, Seeker Connect + `.skr` Seeker IDs, NFC tap-to-pair & tap-to-pay (`005 / NFC TAP`), obsidian double-tap / slide-to-sign approval ritual with CoinGecko USD preview, `Signed on Seeker Seed Vault` receipt badges, Android Quick Settings tile, and a CoinGecko sparkline privacy widget.

## Screenshots

| Solana Seeker Edition Launch | Welcome (Seeker Connect) | Connected on Devnet | Offline Seeker Signer |
| :---: | :---: | :---: | :---: |
| ![Launch](docs/screenshots/00_seeker_splash.png) | ![Welcome](docs/screenshots/01_welcome.png) | ![Connected](docs/screenshots/04_connected.png) | ![Offline Signer](docs/screenshots/05_offline_signer.png) |

---

## Hackathon Scope & Origin

This repository contains the submission source snapshot for the linked APK.

- **Official template:** Scaffolded from Solana Mobile's [`kotlin-compose-minimal`](https://templates.solanamobile.com/) template (Kotlin, Jetpack Compose, Seeker Connect).
- **Built from 1 December onward:** The native Android client (started 2 December) and all Seeker Edition features in `app/src/main/java/app/zigs/android/seeker/` and `server/`.
- **Prebuilt Zigs core:** The older Rust cryptographic engine (Zcash FROST, Solana FROST signer, private Solana scanner and prover) predates 1 December and ships as prebuilt `.so` libraries in `app/src/main/jniLibs/` (`arm64-v8a` and `x86_64`) with published `SHA256SUMS`. Every line of Android UI, Seeker Connect, Seed Vault, Genesis Token verification, and CoinGecko integration is open source in this repository.

Verify the prebuilt native libraries:

```sh
cd app/src/main/jniLibs && sha256sum -c SHA256SUMS
```

---

## How Solana Mobile is used

### 1. Seeker Connect & Fund from Seeker
- Uses `com.solanamobile:seeker-connect:0.2.0` and `com.solanamobile:seeker-connect-compose:0.2.0` (`SeekerConnectButton`, `SeekerConnectDialogs`, `WalletAvailability`).
- Detects `CERTIFIED` (Seeker Seed Vault Wallet), `OTHER` (Mobile Wallet Adapter wallets, including Fake Wallet), or `NONE`.
- A fresh install starts on **Mainnet**. To test with free SOL, select **Devnet · test SOL** in the **Wallet** panel before connecting.
- Builds deterministic Solana System Program transfer transactions (`SolanaTransfer.kt`), hands them to the connected wallet for approval via `signAndSendTransactions`, polls confirmation on Solana JSON-RPC, and links to Solana Explorer.

### 2. Seeker Genesis Token Verification & Permanent Complimentary Pro
- Server-side verification in `server/` (Cloudflare Worker + Durable Object) using `@solana-mobile/skr-genesis-token` and `@solana/wallet-standard-util`.
- Flow:
  1. The Worker issues a single-use **Sign-In With Solana (SIWS)** challenge bound to `https://app.zigs.app` (`solana:mainnet`, 5-minute TTL).
  2. The user signs once in their Seeker wallet (proving wallet control; moves no funds).
  3. The Worker consumes the nonce atomically, verifies the Ed25519 signature against the submitted Base58 address (never trusting a client-provided public key), and checks Solana **mainnet** for a non-zero Seeker Genesis Token (SGT) balance.
  4. Verified Seeker owners receive **permanent complimentary Zigs Pro** covering up to `SEEKER_WALLETS_PER_DEVICE` (default 10) wallets per Seeker.
- **Privacy:** The server stores only HMAC-SHA256 hashes of the SGT mint and Zigs wallet IDs — never the Seeker's public Solana address.

### 3. Seed Vault Recovery (Anti-Phishing Derivation Path)
- Uses `com.solanamobile:seedvault-wallet-sdk:0.4.0` (`com.solanamobile.seedvault.ACCESS_SEED_VAULT`).
- Locks and unlocks a Zigs encrypted recovery file with a Zigs-only BIP-44 derivation path (`m/44'/501'/49177'/0'`) inside Seed Vault, derived through HKDF-SHA256 (`SeedVaultKey.kt`).
- Because ordinary dApps connected over MWA never sign on this Zigs-only path, a phished generic MWA signature cannot open a Zigs recovery file.
- The recovery file only contains **this device's signing share**; spending in multi-signer mode still requires threshold approval from the other signers.

### 4. Air-Gapped Offline Seeker Signer (`004 / OFFLINE SIGNER`)
- Turns a Seeker in Airplane Mode into a Coldcard-style hardware co-signer inside Zigs (`AirgapProtocol.kt`, `AirgapCamera.kt`, `AirgapScreen.kt`).
- Monitors live Android Airplane Mode and network state (`Air-gapped · Airplane mode active` badge vs. active-network warning).
- Uses CameraX + ZXing to scan and display animated multi-frame QR codes (`ZIGS-AG:i/N:...`) with out-of-order frame reassembly and a paste fallback for single-device testing.
- Verifies the SHA-256 request digest locally before signing on dedicated Seed Vault path `m/44'/501'/49178'/0'` (or an explicitly labeled emulator test key when Seed Vault isn't present), then cryptographically verifies the returned Ed25519 signature back on the online device.

### 5. `.skr` Seeker IDs & Native Seeker Experience
- Server-side `.skr` reverse and forward resolution (`server/src/domains.js`) using Solana Mobile's official `@solana-mobile/skr-domain` on mainnet, displaying `name.skr` in connected wallet badges and resolving `name.skr` destinations in **Fund from Seeker**.
- Cinematic launch reveal (`SeekerLaunchSplash.kt`) with Solana green (`#14F195`) and purple (`#9945FF`) sweeping circularly inside the Zigs zebra lines, obsidian AMOLED OLED dark palette, full-screen double-tap approval ritual (`SeekerApprovalSheet.kt`) with live CoinGecko USD preview, `Signed on Seeker Seed Vault` receipt attestation, physical Volume Up → Volume Down air-gap confirm, haptic approval choreography (`SeekerHaptics.kt`), NFC tap-to-pair & tap-to-pay (`SeekerNfc.kt`), Quick Settings tile (`SeekerQuickTileService.kt`), deterministic Genesis Edition serial art, verified Seeker safety-number card, and a CoinGecko sparkline home-screen widget with one-tap privacy blur.

### Judge Quick-Start

1. Install the APK linked above on a Seeker or on an Android device or emulator with [Solana Mobile Fake Wallet](https://github.com/solana-mobile/mobile-wallet-adapter/releases) installed. Use a disposable wallet with devnet test SOL.
2. Open **Zigs** and go to **Seeker Hub**. On the Welcome screen, tap **Connect with Seeker** to open the hub.
3. In the **Wallet** panel, select **Devnet · test SOL** and check the network badge. Then tap **Connect with Seeker** in that panel and authorize in your test wallet.
4. Open **Fund from Seeker**, review the transfer, approve it in the connected wallet, and wait for confirmation. Open the Solana Explorer link to see the devnet transaction.
5. Open the portfolio chart to see CoinGecko-powered prices and USD values.

To try the offline signer separately, open **Seeker** → **Open Offline Signer** → **Try air-gapped demo**.

---

## How CoinGecko API is used

All CoinGecko API requests are proxied through our live Cloudflare Worker (`https://seeker-api.zigs.app/api/market/prices`, source in `server/src/market.js`) so **no CoinGecko API key ever ships in the APK or repository**.

| Endpoint (Worker) | Upstream CoinGecko Data | Used For |
| --- | --- | --- |
| `GET /api/market/prices` | Simple price (SOL, ZEC, USDC + 24h change + timestamp) | In-app USD balance valuation, portfolio value chart (`PortfolioData.kt` / `PortfolioOverview.kt`), and the `Zigs prices` home-screen widget |

- **Privacy:** Zigs only fetches public SOL, ZEC, and USDC prices. Wallet balances and addresses are never sent to CoinGecko; portfolio history is computed and stored encrypted on the device.
- **Attribution:** The official `Price data by CoinGecko API` attribution badge is displayed directly on the in-app portfolio chart and home-screen widget and links to CoinGecko.

---

## Building & Testing

### Prerequisites
- JDK 21, Android SDK (API 36 / compileSdk 37), Node.js 22+.
- Copy `.env.example` to `server/.dev.vars` if running the Worker locally.

### 1. Run Worker Tests & Local Server

```sh
cd server
npm ci
npm test
```

Run locally with Wrangler (requires `server/.dev.vars`):

```sh
npm run dev
```

### 2. Run Android Unit Tests & Build APKs

```sh
./gradlew :app:testDebugUnitTest --tests 'app.zigs.android.seeker.*'
./gradlew :app:assembleDebug :app:assembleRelease
```

To point the APK at your own deployed Worker:

```sh
./gradlew :app:assembleDebug -PzigsSeekerApi=https://your-worker.workers.dev/
```

Outputs:
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/app-release-unsigned.apk`

### 3. Test with Fake Wallet (Emulator or Any Android Phone)
1. Install [Solana Mobile Fake Wallet](https://github.com/solana-mobile/mobile-wallet-adapter/releases/tag/v2.2.1) on an Android emulator or device.
2. Install `app-debug.apk` (`adb install app/build/outputs/apk/debug/app-debug.apk`).
3. Follow the [Judge Quick-Start](#judge-quick-start). In **Seeker Hub**, select **Devnet · test SOL** before connecting, then authorize in Fake Wallet and test **Fund from Seeker**. Once a wallet is open, CoinGecko powers the in-app portfolio price chart and USD balances.
4. Note: Fake Wallet does not hold a mainnet Seeker Genesis Token, so Genesis Token verification returns the expected "no Seeker Genesis Token" message on an emulator and unlocks complimentary Pro on a real Seeker.

---

## Deploying the Seeker Worker

From `server/`:

```sh
cd server
npm ci
npx wrangler secret put COINGECKO_API_KEY
npx wrangler secret put SOLANA_MAINNET_RPC_URL
npx wrangler secret put CLAIM_HMAC_KEY
npm run deploy
```

Then build the APK with `-PzigsSeekerApi=https://<your-worker-url>/`.

---

## License

Licensed under **AGPL-3.0-only**. See [`LICENSE`](LICENSE) and [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
