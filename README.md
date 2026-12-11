# Zigs for Solana Seeker

**A private neobank in your pocket.** Check balances discreetly and require two of your three devices to approve spending. Solo wallets use one signer.

> **Installable APK (`v1.0.8-seeker`):** [Download `zigs-seeker-v1.0.8-demo.apk`](https://github.com/usezigs/zigs-seeker-submission/releases/download/v1.0.8-seeker/zigs-seeker-v1.0.8-demo.apk) · [All Releases](https://github.com/usezigs/zigs-seeker-submission/releases/tag/v1.0.8-seeker) · SHA-256: `8423d2255672cafa41925213fab8e08c80816dd2e24b055ae291200f4f4ee93a`

[Watch the showcase on YouTube (1:49)](https://youtu.be/GeTaw1I0nfc) · [Watch the verified Devnet walkthrough (2:50 MP4)](https://github.com/usezigs/zigs-seeker-submission/releases/download/v1.0.8-seeker/zigs-seeker-dark-demo.mp4) · [Try the Devnet funding flow](#judge-quick-start) · [What the submission demonstrates](SUBMISSION.md)

CoinGecko supplies public market prices. Zigs calculates the value on your phone, so checking the USD equivalent does not share your address or holdings with the price service. The funding transfer shown in the demo is public on Devnet.

## Verified on a physical Seeker

The judge APK was installed into a fresh, separate app sandbox. With the app in Dark mode and Solana Mobile Fake Wallet as the signer, Zigs displayed the CoinGecko SOL reference **before signing**. A transfer of **0.001 Devnet SOL** to the new Zigs wallet’s fee account finalized with a **0.000005 SOL** fee. The on-device receipt matched the transaction returned by Devnet RPC. This used free test tokens. [Inspect the finalized disposable transfer on Solana Explorer](https://explorer.solana.com/tx/4Qy4jY4GEhJ5r8bLz51zHZ3kBdm19BT6tPenNt4CeLwGKAPXFMe3XVKL4Exrrg4fwFEHLjSw4xsJgRn6349CutnQ?cluster=devnet).

To verify your own receipt, copy its public signature, sender and recipient from Explorer. Run the following command from the repo root, replacing the three placeholders.

```sh
node scripts/verify-devnet-transfer.mjs SIGNATURE SENDER RECIPIENT 1000000
```

### What was tested

| Check | Result |
| --- | --- |
| Physical Seeker, isolated fresh install | Devnet selected on first launch, authorization in Fake Wallet, timestamped CoinGecko price on the review screen, external signing, cluster submission, finalized receipt. |
| Android JVM tests | 15 passed across funding quotes, network selection, transfer encoding, QR signatures, and recovery-key derivation. |
| Android instrumentation | 6 selected cases passed on an isolated emulator. Two synthetic device states completed setup for both chains and restored without network access. Five portfolio tests covered private history, price-source requests, stale values, and partial balances. |
| Home-screen widget | The installed widget displayed fresh SOL and ZEC prices with CoinGecko attribution on an Android emulator. A tap masked both lines. No wallet address or holdings were required. |
| Worker tests | 10 passed, including sign-in verification, claim limits, and a cached CoinGecko request restricted to public market data. |

The hardware Seed Vault signing, two-phone NFC exchange, and live yield deposits were outside this test run. The video identifies the external signer and the simulated Earn screens.

## Screenshots

| Mask balances | See the price before signing | Confirm on Devnet | Check prices on the launcher |
| --- | --- | --- | --- |
| ![Dark-mode Zigs Home with masked balances](docs/screenshots/10_home_dark.png) | ![CoinGecko USD reference and Devnet test-SOL disclaimer](docs/screenshots/11_price_review.png) | ![Connected wallet signature confirmed on Solana Devnet](docs/screenshots/12_devnet_receipt.png) | ![Android emulator widget showing CoinGecko prices and privacy blur](docs/screenshots/14_prices_widget.png) |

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
- This build starts on **Devnet** unless a previous selection is saved. Always select **Devnet · test SOL** in the **Wallet** panel before connecting.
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
- Turns a Seeker in Airplane Mode into a device that signs Zigs requests offline (`AirgapProtocol.kt`, `AirgapCamera.kt`, `AirgapScreen.kt`).
- Monitors live Android Airplane Mode and network state (`Air-gapped · Airplane mode active` badge vs. active-network warning).
- Uses CameraX + ZXing to scan and display animated multi-frame QR codes (`ZIGS-AG:i/N:...`) with out-of-order frame reassembly and a paste fallback for single-device testing.
- Verifies the SHA-256 request digest locally before signing on dedicated Seed Vault path `m/44'/501'/49178'/0'` (or an explicitly labeled emulator test key when Seed Vault isn't present), then cryptographically verifies the returned Ed25519 signature back on the online device.

### 5. `.skr` Seeker IDs & Native Seeker Experience
- Server-side `.skr` reverse and forward resolution (`server/src/domains.js`) using Solana Mobile's official `@solana-mobile/skr-domain` on mainnet, displaying `name.skr` in connected wallet badges and resolving `name.skr` destinations in **Fund from Seeker**.
- Cinematic launch reveal (`SeekerLaunchSplash.kt`) with Solana green (`#14F195`) and purple (`#9945FF`) sweeping circularly inside the Zigs zebra lines, obsidian AMOLED OLED dark palette, full-screen double-tap approval ritual (`SeekerApprovalSheet.kt`) with live CoinGecko USD preview, `Signed on Seeker Seed Vault` receipt attestation, physical Volume Up → Volume Down air-gap confirm, haptic approval choreography (`SeekerHaptics.kt`), NFC tag invites and payment requests (`SeekerNfc.kt`), Quick Settings tile (`SeekerQuickTileService.kt`), deterministic Genesis Edition serial art, verified Seeker safety-number card, and a CoinGecko sparkline home-screen widget with one-tap privacy blur.

### Judge Quick-Start

1. The judge APK installs alongside the regular Zigs app and has its own wallet storage. Install it and open a disposable wallet in [Solana Mobile Fake Wallet](https://github.com/solana-mobile/mobile-wallet-adapter/releases/tag/v2.2.1) or another compatible wallet. Use free Devnet SOL for the transfer and its network fee.
2. For the same receiving account as the demo, create a **Just me → Just me on this device** wallet and choose **Testnet** on the naming screen. Open **Seeker** from Home, then go to **Wallet**. Select **Devnet · test SOL** before tapping **Connect with Seeker**. Check the network in the external wallet before authorizing. Zigs remembers a previous network choice.
3. In **Fund from Seeker**, select a Devnet destination or enter a disposable Devnet recipient. Enter **0.001 SOL**. The app fetches the SOL price, shows the source time, and computes the USD reference locally. Test SOL has no monetary value.
4. Tap **Review in wallet**. Check the reference, network, recipient, and amount. Tap **Continue to wallet**, verify the details again there, and approve. In Fake Wallet tap **Authorize**, then **Send transaction to cluster**. Return to Zigs and wait for **Confirmed**. **View on Solana Explorer** opens the receipt on Devnet.
5. The offline signer is a separate demo. Under **Offline signer**, try the sample request in Airplane Mode. A valid QR response proves the request was signed. It does not broadcast a transaction.

The portfolio reads mainnet holdings. On Devnet, use **Fund from Seeker** for the market reference. A missing or stale quote is labeled and can be retried.

---

## How CoinGecko API is used

All CoinGecko API requests are proxied through our live Cloudflare Worker (`https://seeker-api.zigs.app/api/market/prices`, source in `server/src/market.js`) so **no CoinGecko API key ever ships in the APK or repository**.

| Endpoint (Worker) | Upstream CoinGecko Data | Used For |
| --- | --- | --- |
| `GET /api/market/prices` | Simple price (SOL, ZEC, USDC + 24h change + timestamp) | In-app USD balance valuation, portfolio value chart (`PortfolioData.kt` / `PortfolioOverview.kt`), and the `Zigs prices` home-screen widget |

- **Privacy:** Zigs only fetches public SOL, ZEC, and USDC prices. Wallet balances and addresses are never sent to CoinGecko; portfolio history is computed and stored encrypted on the device.
- **Attribution:** The official `Price data by CoinGecko API` attribution badge is displayed directly on the portfolio chart and funding review with a link to CoinGecko. The widget includes text attribution.

---

## Building & Testing

### Prerequisites
- JDK 21, Android SDK (build-tools 36.0.0 / platform android-37.2), Node.js 22+.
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
./gradlew :app:assembleDebug -PzigsJudgeInstall=true -PzigsVersionCode=108 -PzigsVersionName=1.0.8-seeker
./gradlew :app:assembleRelease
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
