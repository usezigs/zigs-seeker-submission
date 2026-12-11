# Zigs for Solana Seeker

Zigs is a private neobank in your pocket. It is designed for someone who wants to
check their balance discreetly and require a second device to approve spending.
Choose 2-of-3 for that protection. Solo mode requires only one signer.

[YouTube showcase](https://youtu.be/GeTaw1I0nfc) · [Finalized demo receipt](https://explorer.solana.com/tx/4Qy4jY4GEhJ5r8bLz51zHZ3kBdm19BT6tPenNt4CeLwGKAPXFMe3XVKL4Exrrg4fwFEHLjSw4xsJgRn6349CutnQ?cluster=devnet)

## Try the app without funds

Install the [judge APK](https://github.com/usezigs/zigs-seeker-submission/releases/download/v1.0.10-seeker/zigs-seeker-v1.0.10-demo.apk), then add **Zigs prices** to the Android launcher. Tap a price to set an above or below target, or choose 5% from the current quote. The phone compares fresh CoinGecko observations locally and can notify you without opening your wallet. Tap **HIDE** on the widget to mask prices.

## Try a Devnet transfer

Follow the [judge quick-start](README.md#judge-quick-start). Select **Devnet · test SOL**
before connecting, review the SOL amount and its CoinGecko USD reference, then
approve in the connected wallet. The reference uses the public SOL market price.
Devnet SOL has no monetary value. The funding transfer itself is public on Solana.

## What the submission adds

The Kotlin client combines Seeker Connect, Seed Vault recovery, offline signed
requests, Genesis Token verification, and local valuation with the existing Zigs
wallet engine. The [scope statement](README.md#hackathon-scope--origin)
identifies the pre-existing native libraries.

| Feature | What the judge can verify |
| --- | --- |
| Fund from Seeker | External wallet authorization and signing, followed by Solana RPC confirmation and an Explorer receipt. |
| CoinGecko | The funding screen requests a timestamped SOL price without transmitting a wallet address or balance. The app computes the USD reference locally. |
| Private multisig | A physical Solana Saga and a separate Android emulator independently reviewed a synthetic shielded 0.2 SOL proposal. A single share failed. Both installations verified the same group signature. [Repeat the check](docs/evidence/README.md). |
| Price alerts | A market crossing triggers an Android notification. Targets remain on the device. Judges can exercise the crossing with two deterministic samples. |
| Offline signer | A second device can verify the signature on a Zigs request over QR. That signature alone does not settle a payment. |
| NFC | Read or write an invite or payment request on a compatible NFC tag, or display the QR fallback. |
| Earn | Explore six strategies and simulated outcomes. Deposit execution requires a verified route. |
| Genesis Token | Sign-In With Solana and token ownership are checked on mainnet. Fake Wallet is suitable for the separate Devnet funding flow. |
