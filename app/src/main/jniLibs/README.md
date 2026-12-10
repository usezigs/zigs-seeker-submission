# Prebuilt Zigs core

These Android libraries are the Zigs wallet engine (Zcash and Solana threshold signing,
private Solana scanning and proving). The engine predates the hackathon and stays closed
source; everything that calls it, and all Seeker Edition code, is in this repository.

| Library | Contents |
| --- | --- |
| `libzigs_android.so` | Zcash FROST engine and JNI bridge |
| `libzigs_android_sol.so` | Solana FROST signer and transaction checks |
| `libzigs_android_sol_scan.so` | Private Solana note scanning |
| `libzigs_android_sol_prover.so` | Private Solana proving |

Built for `arm64-v8a` (Seeker and most phones) and `x86_64` (emulators) from Zigs core
revision `06ac32b`. Check them with:

```sh
cd app/src/main/jniLibs && sha256sum -c SHA256SUMS
```
