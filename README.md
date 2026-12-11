# Zigs for Solana Seeker

**A private neobank in your pocket.** Set a price alert without opening your wallet. When it’s time to fund the wallet, see the USD reference before signing. For shared custody, choose any two of three devices to approve a private payment.

[**Install the Android demo**](https://github.com/usezigs/zigs-seeker-submission/releases/download/v1.0.10-seeker/zigs-seeker-v1.0.10-demo.apk) · [Watch the YouTube showcase](https://youtu.be/GeTaw1I0nfc) · [Submission summary](SUBMISSION.md)

Judge build `v1.0.10-seeker` · APK SHA-256 `c15dadd459bca6fba6bb8a9c6c0093c0e70812a2f55f6944eee2061f995a5136`

## What to try first

| If you have… | Try this | What you can see |
| --- | --- | --- |
| An Android phone, no wallet or tokens | Add **Zigs prices** to the launcher. Tap the price area, select SOL, ZEC or USDC and enter a USD target or start at 5% above or below the fresh quote. | The current CoinGecko price and source time. Android checks for crossings on this phone. No address, holdings or target go to CoinGecko. |
| A compatible external wallet with Devnet SOL | Follow the [funding steps](#judge-quick-start). Select **Devnet · test SOL** in Zigs before connecting. | A timestamped reference before approval, an external wallet signature and a public Devnet receipt. |
| A laptop with Node.js | Run `node scripts/verify-private-approval.mjs` from this checkout. No install or account needed. | Independent verification of the Android group signature over a synthetic private payment. Changing the proposal body invalidates the signature. |

## What has been demonstrated

- **Offline price review in v1.0.10.** Both review screens show the asset’s cached CoinGecko source date and time. After five minutes the estimate expires and the USD amount disappears. The amount in the asset remains available for review.
- **Private Devnet settlement.** The current Devnet shielded pool was upgraded on December 11. This build refuses to prove against that unverified revision. The separate public Devnet funding flow is available.

- **Public funding on Android.** In the earlier `v1.0.8-seeker` demo, Solana Mobile Fake Wallet signed **0.001 Devnet SOL** to the Zigs fee account. The transfer finalized with a **0.000005 SOL** fee. [Inspect the disposable receipt](https://explorer.solana.com/tx/4Qy4jY4GEhJ5r8bLz51zHZ3kBdm19BT6tPenNt4CeLwGKAPXFMe3XVKL4Exrrg4fwFEHLjSw4xsJgRn6349CutnQ?cluster=devnet). It records a public transfer of test tokens.
- **Private payment approval in v1.0.9.** A **physical Solana Saga and an Android emulator** running the judge APK reviewed a synthetic **0.2 SOL** shielded payment. A separate pair of emulators repeated the same test. Each refused to aggregate with one signature share. Both verified the same signature once the two contributions were exchanged. This test used public test keys, a fixed chain snapshot and no funds. It did not broadcast a payment. [Reproduce the test and inspect the evidence](docs/evidence/README.md).
- **Local price alerts.** The judge build fetched a timestamped quote and 24-hour change. On an emulator, the native editor saved and removed a target, and a separately injected price crossing triggered an Android notification with CoinGecko attribution. [See the price screen](docs/evidence/price-alerts.png). Background checks depend on Android scheduling.
- **Limits.** Hardware Seed Vault signing, two-phone NFC and live yield deposits are outside these results. The Earn strategies show simulations. The APK is a judge build.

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
- Cinematic launch reveal (`SeekerLaunchSplash.kt`) with Solana green (`#14F195`) and purple (`#9945FF`) sweeping circularly inside the Zigs zebra lines, obsidian AMOLED OLED dark palette, full-screen approval review (`SeekerApprovalSheet.kt`) with live CoinGecko USD preview, wallet-specific receipt labels, physical Volume Up → Volume Down air-gap confirm, haptic approval choreography (`SeekerHaptics.kt`), NFC tag invites and payment requests (`SeekerNfc.kt`), Quick Settings tile (`SeekerQuickTileService.kt`), deterministic Genesis Edition serial art, verified Seeker safety-number card, and a CoinGecko sparkline home-screen widget with one-tap privacy blur.

### Judge Quick-Start

1. The judge APK installs alongside the regular Zigs app and has its own wallet storage. Install it and open a disposable wallet in [Solana Mobile Fake Wallet](https://github.com/solana-mobile/mobile-wallet-adapter/releases/tag/v2.2.1) or another compatible wallet. Use free Devnet SOL for the transfer and its network fee.
2. For the same receiving account as the demo, create a **Just me → Just me on this device** wallet and choose **Testnet** on the naming screen. Open **Seeker** from Home, then go to **Wallet**. Select **Devnet · test SOL** before tapping **Connect with Seeker**. Check the network in the external wallet before authorizing. Zigs remembers a previous network choice.
3. In **Fund from Seeker**, select a Devnet destination or enter a disposable Devnet recipient. Enter **0.001 SOL**. The app fetches the SOL price, shows the source time, and computes the USD reference locally. Test SOL has no monetary value.
4. Tap **Review in wallet**. Check the reference, network, recipient, and amount. Tap **Continue to wallet**, verify the details again there, and approve. In Fake Wallet tap **Authorize**, then **Send transaction to cluster**. Return to Zigs and wait for **Confirmed**. **View on Solana Explorer** opens the receipt on Devnet.
5. The offline signer is a separate demo. Under **Offline signer**, try the sample request in Airplane Mode. A valid QR response proves the request was signed. It does not broadcast a transaction.

On the wallet naming screen, **Testnet** selects Zcash test funds and the private Solana Devnet account. In Seeker Hub, **Devnet** selects the external wallet connection.

The portfolio reads mainnet holdings. On Devnet, use **Fund from Seeker** for the market reference. A missing or stale quote is labeled and can be retried.

---

## How CoinGecko API is used

All CoinGecko API requests are proxied through our live Cloudflare Worker (`https://seeker-api.zigs.app/api/market/prices`, source in `server/src/market.js`) so **no CoinGecko API key ever ships in the APK or repository**.

| Endpoint (Worker) | Upstream CoinGecko Data | Used For |
| --- | --- | --- |
| `GET /api/market/prices` | Simple price (SOL, ZEC, USDC + 24h change + timestamp) | In-app USD balance valuation, portfolio value chart (`PortfolioData.kt` / `PortfolioOverview.kt`), the `Zigs prices` launcher widget, and on-device above/below price alerts |

- **Privacy:** Zigs only fetches public SOL, ZEC, and USDC prices. Wallet balances and addresses are never sent to CoinGecko; portfolio history is computed and stored encrypted on the device. Alert targets are saved in app-private local storage. Two fresh, successive observations must cross the selected target before the phone notifies. A stale or duplicate sample does not trigger an alert.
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
./gradlew :app:assembleDebug -PzigsJudgeInstall=true -PzigsVersionCode=109 -PzigsVersionName=1.0.9-seeker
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
