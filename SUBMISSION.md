# Zigs · Solana Seeker Edition — Hackathon Submission Pack

*(100% anonymous draft — ready to paste into Superteam Earn and X.)*

---

## Superteam Earn Submission Copy

### Tagline
The first private multisig neobank for Zcash and Solana — directly from your Solana Seeker.

### Short Description
**Zigs** is the first **private multisig neobank for shielded Zcash and Solana**, built natively for the Solana Seeker in Kotlin & Jetpack Compose. Instead of trusting a single phone or exposing your financial life on-chain, Zigs combines threshold FROST multisig security (2-of-3 or 1-of-1), shielded Zcash + Solana accounts, embedded Tor privacy, encrypted messaging, and CoinGecko-valued portfolio tracking — with hardware-backed Seed Vault custody, an air-gapped Offline Seeker Signer, `.skr` Seeker IDs, NFC tap-to-pair/pay, and permanent complimentary Zigs Pro for verified Seeker owners.

---

### The Full Private Multisig Neobank (Inside the APK)
Zigs ships as a complete, production-grade native Android private neobank powered by our Rust FROST engine (`libzigs_core.so`):
- **Threshold Multisig Custody (2-of-3 & 1-of-1):** Distribute signing shares across multiple devices (e.g. your Seeker, a spare phone, and a recovery signer) so no single lost or compromised device can move funds — while preserving 1-of-1 solo mode when you want it.
- **Shielded Zcash & Solana in One Place:** Native shielded Zcash + Solana accounts, chain sync, Private Earn (6-vault deck + scrubbable compounding curve), unified **Spend** hub (3D-tilting virtual Cards, native `co.flexa:spend` POS bridge, and anonymous Bitrefill Gift Cards), unified **Activity** (`Approvals · History`), and CSV export.
- **Mobile-First Native Craft:** Floating 5-tab pill bar, swipeable Vault Hub sheet, custom tactile numpad + slide-to-confirm, finger-scrubbable asset charts, live `FrostQuorumTheater` signer ring, Signal-style verified chat bubbles, 5-level haptic grammar, and reduced-motion-aware skeleton loaders.
- **Privacy by Architecture:** Embedded Tor transport mode, end-to-end encrypted device coordination & messaging, locally computed encrypted portfolio history, and zero wallet addresses or balances ever sent to third-party price APIs.
- **Clean CoinGecko Portfolio Valuation:** Server-side proxied `GET /api/market/prices` powers live USD balances, in-app portfolio value charts, approval-sheet USD previews, and the home-screen sparkline widget — with official CoinGecko attribution and zero API keys in the APK.

---

### Exclusive to Solana Seeker
Features built specifically around the Seeker's hardware, Seed Vault, Genesis Token, and `.skr` ecosystem:
1. **Hardware-Backed Seed Vault Recovery (`m/44'/501'/49177'/0'`):** Locks and unlocks encrypted Zigs recovery files on a dedicated Zigs-only Seed Vault derivation path via HKDF-SHA256 — phished generic MWA signatures can never open your recovery file.
2. **Air-Gapped Offline Seeker Signer (`004 / OFFLINE SIGNER`):** Put any Seeker into Airplane Mode to turn it into a Coldcard-style hardware co-signer over animated multi-frame QR codes (`ZIGS-AG:i/N:...`), CameraX + ZXing scanning, physical Volume Up → Volume Down confirm cadence, Seed Vault signing (`m/44'/501'/49178'/0'`), and cryptographic Ed25519 verification back on the online device.
3. **Permanent Complimentary Zigs Pro via Seeker Genesis Token:** Server-side SIWS + Solana mainnet Genesis Token ownership check (`server/src/seeker.js`) unlocks lifetime free Zigs Pro for every wallet on a verified Seeker (default cap 10 wallets/device), storing only HMAC-SHA256 hashes — never the Seeker's public address.
4. **Seeker Connect + `.skr` Seeker IDs:** Native Seeker Connect funding (Devnet default for judges, Mainnet supported) with official `@solana-mobile/skr-domain` reverse & forward `.skr` resolution.
5. **Seeker NFC Tap-to-Pair & Tap-to-Pay (`005 / NFC TAP`):** Hold two Seekers back-to-back to exchange threshold co-signer invites (`zigs://join?...`) or pass shielded/Solana payment requests (`solana:` / `zcash:`), with instant QR fallback.
6. **Seeker-Native Craft & UX:** Circular green/purple zebra-line launch reveal, true AMOLED OLED dark palette, full-screen obsidian double-tap approval ritual with live CoinGecko USD preview, `Signed on Seeker Seed Vault` receipt attestation badges, verified Seeker metallic safety-number card, deterministic Genesis Edition serial art, haptic approval choreography, Android Quick Settings tile (`Zigs Offline Signer`), and a CoinGecko sparkline home-screen widget with one-tap privacy blur.

---

### Judge Test Script

1. Install the [submission APK](https://github.com/usezigs/zigs-seeker-submission/releases/download/v1.0.7-seeker/zigs-seeker-v1.0.7-debug.apk) on a Seeker or an Android device or emulator with Fake Wallet. Use a disposable wallet with devnet test SOL.
2. Open Zigs, tap **Connect with Seeker**, and connect on **Devnet**.
3. Open **Fund from Seeker**, approve the transfer in the connected wallet, and wait for confirmation. The Solana Explorer link opens the devnet transaction.
4. Show the portfolio chart and its CoinGecko price attribution.

---

## X / Twitter Launch Post Draft (Anonymous)

> Meet **Zigs · Solana Seeker Edition** — the first **private multisig neobank** for shielded Zcash and Solana, built natively for the @solanamobile Seeker.
>
> **The full private neobank in your pocket:**
> - 2-of-3 threshold FROST multisig (plus 1-of-1 mode) — no single lost phone can move funds
> - Shielded Zcash + Solana accounts, embedded Tor mode, encrypted messaging & local-only CoinGecko portfolio charts
>
> **Exclusive to Solana Seeker:**
> - Hardware-backed Seed Vault co-signer & anti-phishing recovery (`m/44'/501'/49177'/0'`)
> - **Air-Gapped Offline Seeker Signer** — Airplane Mode + animated multi-frame QR + Seed Vault signing + Vol Up/Down confirm
> - Seeker Genesis Token → **permanent free Zigs Pro** (HMAC-hashed, zero addresses stored)
> - `.skr` Seeker IDs, NFC tap-to-pair & tap-to-pay, Quick Settings tile, and sparkline privacy widget
>
> Native Kotlin + Jetpack Compose. Open-source (AGPL-3.0).
> Repo + APK: https://github.com/usezigs/zigs-seeker-submission
