# Private approvals and price alerts

## Check a private payment signature on a laptop

From the repository root, run the following command with Node.js. The command uses only local files and Node’s built-in cryptography.

```sh
node scripts/verify-private-approval.mjs
```

There are two samples, one from a [physical Solana Saga and an emulator](private-approval-saga.json) and one from [two emulators](private-approval.json). Each contains only the digest and its public Ed25519 signature. The independent runs signed the same proposal with fresh nonces and produced different valid signatures. The verifier derives the digest from the [synthetic proposal](../../app/src/androidTest/assets/seeker-private-approval.json), checks the signature and checks that changing the proposal body invalidates it. The signature alone does not identify which two participants signed.

## Repeat the two-device approval

Use two disposable Android installations, API level 33 or later. Two emulators work. No wallet setup, network funds, API key or Seed Vault permission is needed. The test uses predictable keys **only in the instrumentation APK** and a frozen, synthetic Devnet snapshot. Never send funds to a test fixture.

1. With JDK 21 and the Android SDK installed, build the judge APK and its instrumentation APK.

   ```sh
   ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PzigsJudgeInstall=true -PzigsVersionCode=109 -PzigsVersionName=1.0.9-seeker
   ```

2. On each test device, install both APKs. Replace `DEVICE` in these commands with its ADB serial.

   ```sh
   adb -s DEVICE install -r app/build/outputs/apk/debug/app-debug.apk
   adb -s DEVICE install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
   ```

3. Run the coordinator with Python 3 and ADB on your path. Replace the two example emulator serials with your test devices.

   ```sh
   python3 scripts/check-two-device-approval.py --first emulator-5554 --second emulator-5556
   ```

Each installation independently reviews the private recipient and exact amount with the native engine, generates fresh signing nonces, and checks that one share cannot produce an approval signature. The coordinator relays only public protocol messages over loopback and ADB. Both installations aggregate and verify the same signature. No chain RPC, customer wallets or chain submission are involved.

The [single-device test](../../app/src/androidTest/java/app/zigs/android/seeker/ThresholdApprovalTest.kt) also checks each of the three possible two-participant combinations and rejects missing or expired proposal evidence. The [enrollment test](../../app/src/androidTest/java/app/zigs/android/seeker/ThresholdEnrollmentTest.kt) separately exercises a fresh three-participant key ceremony with a two-approval threshold.

## Try prices without an external wallet

Add the **Zigs prices** widget to the Android home screen. Tap its price area to open the [native alert editor](price-alerts.png). Set a target for SOL, ZEC or USDC and enable notifications. A fresh quote can fill in an editable target 5% above or below the market. The screen shows the distance to your target and warns when the price is already on the selected side. Use the latest price and source timestamp to choose your target. You can edit your watches by removing and adding a target.

The phone checks public prices periodically. Background scheduling, connectivity and Android notification preferences affect delivery. It may miss a crossing between checks. Targets never go to the price service. The widget draws a line only after two real SOL observations and labels old prices.

To exercise delivery without waiting for markets to move, use the isolated emulator above. Grant notification permission only to the demo app, then run the test below. It injects an old sample, a duplicate, and a crossing into the actual Android notification path and checks attribution and lock-screen visibility.

```sh
adb -s DEVICE shell pm grant app.zigs.seeker.demo android.permission.POST_NOTIFICATIONS
adb -s DEVICE shell am instrument -w -e class app.zigs.android.seeker.MarketNotificationTest,app.zigs.android.seeker.MarketScreenTest app.zigs.seeker.demo.test/androidx.test.runner.AndroidJUnitRunner
```

## Release checks

For `v1.0.9-seeker`, 19 Android JVM tests and 10 Worker tests passed. Eleven applicable Android instrumentation cases passed on the first emulator, covering fresh threshold enrollment, private approvals, local notifications, the native editor, two-device setup and portfolio behavior. The opt-in cross-device case passed on both emulators, then passed again between a physical Saga and an emulator. The Saga ran the isolated demo package with the same public fixture. It did not open a saved wallet, access Seed Vault or send a transaction.

## Live Devnet preflight on December 11

Two independent Android emulator installations ran the v1.0.10 judge app and its matching test APK. Each obtained Devnet configuration from a loopback-only Zigs relay, read the live shielded indexer directly, verified the Solana programs, and stopped at the local prover’s deployment check. No transaction was signed or sent during this preflight.

The wallet pins Devnet pool deployment slot `520179383`. The finalized pool at slot `531722052` has executable SHA-256 `72618722e72514861048dccffffc3402311d5c3bb51162f70bb21b8cc5c4c45f` after trimming loader padding. It differs from the published v1.0.0 program and the upstream CI program from commit `1cbff59d`. The current two-device evidence therefore ends before shielded settlement.

The opt-in test uses a local development relay on port 18787 that serves Devnet configuration. With the judge APK and matching instrumentation installed, forward that port on each emulator and run:

```sh
adb -s DEVICE reverse tcp:18787 tcp:18787
adb -s DEVICE shell am instrument -w -e livePrivateDevnet 1 -e class app.zigs.android.PrivateSolanaHistoryRouteTest#liveDevnetSettlementPrerequisites app.zigs.seeker.demo.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE reverse --remove tcp:18787
```

The test passes only when the live indexer and pinned deployment both verify. The provider credential stays out of the command, source, and APK.

## Scope

The two-device run is a native signature approval against synthetic chain state. It does not demonstrate shielded settlement on a live chain, independently secure hardware key storage, or Seed Vault certification. The separate public Devnet funding receipt in the [submission](../../SUBMISSION.md) came from an external wallet and an earlier build.
