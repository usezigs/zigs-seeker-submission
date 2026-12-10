#!/usr/bin/env bash
# Runs a real Android app and the Apple controllers against loopback-only synthetic services.
set -euo pipefail

network="${1:-testnet}"
case "$network" in
  testnet|mainnet|both|apple-interop|requests|security|network-messages|paired-zcash|paired-solana|private-solana|approval-rules|private-single-approval|website-payments|wallet-replacement|wallet-replacement-renewal|public-zec-max|zec-resend|zec-renewal|zec-names|zec-proof-and-send|zec-send-hold|zec-recovery|zec-deadline|zec-repropose) ;;
  *) echo 'Unknown mixed fixture. Use testnet, mainnet, both, apple-interop, requests, security, network-messages, paired-zcash, paired-solana, private-solana, approval-rules, private-single-approval, website-payments, wallet-replacement, wallet-replacement-renewal, public-zec-max, zec-resend, zec-renewal, zec-names, zec-proof-and-send, zec-send-hold, zec-recovery, zec-deadline, or zec-repropose.' >&2; exit 1 ;;
esac
if [[ "$network" == private-single-approval && ! -s "${ZIGS_TEST_PROVING_KEY:-}" ]]; then
  echo 'Set ZIGS_TEST_PROVING_KEY to the public 1×2 proving key for the private payment fixture.' >&2
  exit 1
fi
root="$(cd "$(dirname "$0")/../../.." && pwd)"
test_directory="$root/android/test/mixed"
work="$(mktemp -d)"
gradle="${ZIGS_GRADLE:-$root/android/gradlew}"
relay_forwarded=0
chain_forwarded=0
proof_staged=0
services_pid=
peer_pid=
private_wallet_test='PrivateSolanaWalletTest#androidAndWebAgreeOnThePrivateWallet'

cleanup() {
  if [[ -n "$peer_pid" ]]; then kill "$peer_pid" 2>/dev/null || true; fi
  if [[ -n "$services_pid" ]]; then kill "$services_pid" 2>/dev/null || true; fi
  if (( relay_forwarded )); then adb reverse --remove tcp:18787 >/dev/null 2>&1 || true; fi
  if (( chain_forwarded )); then adb reverse --remove tcp:18808 >/dev/null 2>&1 || true; fi
  if (( proof_staged )); then
    adb shell run-as app.zigs.android rm -f cache/synthetic-proving-key.zopro >/dev/null 2>&1 || true
  fi
  rm -rf "$work"
}
trap cleanup EXIT

cd "$root"
adb get-state >/dev/null
if adb reverse --list | awk '$2 == "tcp:18787" || $2 == "tcp:18808" { found = 1 } END { exit !found }'; then
  echo "The phone already uses one of the fixture's forwarding ports." >&2
  exit 1
fi

mkdir -p "$work/engine/examples" "$work/framework"
ln -s "$root/wasm/src" "$work/engine/src"
ln -s "$root/wasm-sol" "$work/wasm-sol"
ln -s "$root/ios/ZigsCore/include" "$work/framework/Headers"
ln -s "$work/cargo/release/libzigs_engine.a" "$work/framework/libzigs_engine.a"
cp wasm/Cargo.toml wasm/Cargo.lock "$work/engine/"
cp "$test_directory/chain_fixture.rs" "$work/engine/examples/android_lab.rs"
export CARGO_ENCODED_RUSTFLAGS
CARGO_ENCODED_RUSTFLAGS="$(printf '%s\037%s\037%s' \
  "--remap-path-prefix=$root=/zigs" "--remap-path-prefix=$work=/tests" "--remap-path-prefix=$HOME=/build")"
cargo build --manifest-path "$work/engine/Cargo.toml" --target-dir "$work/cargo" \
  --release --locked --lib --example android_lab > "$work/rust.log" 2>&1 || {
    echo 'Could not build the host Rust engine and synthetic chain fixture.' >&2
    rg '^error' "$work/rust.log" | sed -E 's#/Users/[^ /]+#[home]#g' >&2 || true
    exit 1
  }
unset CARGO_ENCODED_RUSTFLAGS

cargo build --manifest-path android/solana-scan/Cargo.toml --target-dir "$work/cargo" \
  --locked --example isolated_notes --example isolated_payment > "$work/scan.log" 2>&1 || {
    echo 'Could not build the isolated private Solana fixtures.' >&2
    rg '^error' "$work/scan.log" | sed -E 's#/Users/[^ /]+#[home]#g' >&2 || true
    exit 1
  }

if [[ "$network" == testnet || "$network" == both || "$network" == apple-interop || "$network" == zec-proof-and-send ]]; then
  python3 "$test_directory/prepare_apple.py" "$root" "$work"
  swiftc -swift-version 5 -enable-bare-slash-regex -module-name ZigsLab -target arm64-apple-macos14 \
    -module-cache-path "$work/swift-cache" -file-prefix-map "$work=/tests" -file-prefix-map "$HOME=/build" \
    -I "$work/framework/Headers" -L "$work/framework" -lzigs_engine -lc++ \
    "$work"/swift/*.swift "$test_directory/ApplePeer.swift" -o "$work/apple-peer" \
    > "$work/swift.log" 2>&1 || {
      echo 'Could not compile the headless Apple peer.' >&2
      rg 'error:' "$work/swift.log" | sed -E 's#/Users/[^ /]+#[home]#g' >&2 || true
      exit 1
    }

fi

"$gradle" -p android --console=plain :app:assembleDebug :app:assembleDebugAndroidTest \
  > "$work/gradle.log" 2>&1 || {
    echo 'Could not build the Android app or test APK.' >&2
    tail -30 "$work/gradle.log" | sed -E 's#/Users/[^ /]+#[home]#g' >&2
    exit 1
  }
adb install -r android/app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
if [[ -n "${ZIGS_TEST_PROVING_KEY:-}" ]]; then
  node --input-type=module - "$ZIGS_TEST_PROVING_KEY" <<'JS'
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
const catalog = JSON.parse(readFileSync("android/solana-prover/keys.json", "utf8"));
const data = readFileSync(process.argv[2]);
if (createHash("sha256").update(data).digest("hex") !== catalog.records[1].sha256) {
  throw new Error("The public proving key does not match the Android test catalog.");
}
JS
  proof_staged=1
  adb shell -T run-as app.zigs.android sh -c "'mkdir -p cache && cat > cache/synthetic-proving-key.zopro'" \
    < "$ZIGS_TEST_PROVING_KEY"
fi
adb reverse tcp:18787 tcp:18787 >/dev/null
relay_forwarded=1
adb reverse tcp:18808 tcp:18808 >/dev/null
chain_forwarded=1

run_case() {
  local case_network="$1" instrumentation="$2"
  local funding="${3:-}" zec_funding=0 sol_funding=0
  local swap_mode=""
  local synthetic_live_swap=0
  local apple_role=""
  case "$instrumentation" in
    'MixedWalletTest#androidAndAppleSignAnIsolatedPayment')
      apple_role=join
      swap_mode="android-initiated"
      ;;
    'MixedWalletTest#appleAndAndroidSignAnIsolatedPayment')
      apple_role=create
      swap_mode="apple-initiated"
      ;;
  esac
  local tracked_requests=0
  local network_message_send=0
  local wallet_security=0
  local approval_rules=0
  local single_private_approval=0
  local website_wallet=0
  local wallet_replacement=0
  local public_zec_max=0
  if [[ "$network" == approval-rules ]]; then approval_rules=1; fi
  if [[ "$network" == private-single-approval ]]; then single_private_approval=1; fi
  if [[ "$network" == website-payments ]]; then website_wallet=1; fi
  if [[ "$network" == wallet-replacement || "$network" == wallet-replacement-renewal ]]; then wallet_replacement=1; fi
  if [[ "$network" == public-zec-max || "$network" == zec-resend ]]; then public_zec_max=1; fi
  local private_swap="none"
  if [[ "$instrumentation" == SwapQuoteTest ]]; then
    swap_mode="swap-live"
    synthetic_live_swap=1
  fi
  if [[ -n "$funding" ]]; then swap_mode="swap-live"; fi
  if [[ "$funding" == zec ]]; then zec_funding=1; fi
  if [[ "$funding" == sol ]]; then sol_funding=1; fi
  if [[ "$funding" == private-zec || "$funding" == private-usdc ]]; then
    swap_mode="swap-private"
    private_swap="${funding#private-}"
  fi
  if [[ "$instrumentation" == 'MainnetWalletTest#trackedRequestsReuseOneProposalAndMatchAChainReceipt' ]]; then
    swap_mode="payment-requests"
    tracked_requests=1
    if [[ "$network" == network-messages ]]; then
      swap_mode="network-messages"
      network_message_send=1
    fi
  fi
  if [[ "$instrumentation" == 'MainnetWalletTest#recoveryChecksKeepTheShareAndPublishSignedProgress' ]]; then
    swap_mode="wallet-security"
    wallet_security=1
  fi
  if [[ "$network" == paired-zcash ]]; then swap_mode="paired-zcash"; fi
  if [[ "$network" == zec-resend ]]; then swap_mode="zec-resend"; fi
  if [[ "$network" == zec-renewal ]]; then swap_mode="zec-renewal"; fi
  if [[ "$network" == zec-send-hold || "$network" == zec-send-hold-all ]]; then swap_mode="$network"; fi
  if [[ "$network" == zec-recovery || "$network" == zec-deadline || "$network" == zec-repropose ]]; then
    swap_mode="$network"
  fi
  if [[ "$network" == zec-names ]]; then swap_mode="zec-names"; fi
  if [[ "$network" == wallet-replacement-renewal ]]; then swap_mode="wallet-replacement-renewal"; fi
  node "$test_directory/services.mjs" "$root" "$work" "$case_network" "$swap_mode" > "$work/services.log" 2>&1 &
  services_pid=$!
  for _ in {1..30}; do
    if rg -q '^Isolated relay and chain fixture ready$' "$work/services.log"; then break; fi
    if ! kill -0 "$services_pid" 2>/dev/null; then break; fi
    sleep 1
  done
  if ! rg -q '^Isolated relay and chain fixture ready$' "$work/services.log"; then
    echo 'Could not start the isolated relay or chain fixture.' >&2
    exit 1
  fi
  if [[ -n "$apple_role" ]]; then
    "$work/apple-peer" "$work/apple-chain" "$apple_role" > "$work/apple.log" 2>&1 &
    peer_pid=$!
  fi
  adb shell am instrument -w -e class "app.zigs.android.$instrumentation" -e mixedFixture 1 \
    -e fixtureNetwork "$case_network" -e syntheticPaymentProof "$proof_staged" \
    -e syntheticSinglePrivateApproval "$single_private_approval" \
    -e syntheticLiveSwap "$synthetic_live_swap" \
    -e syntheticZecSwapFunding "$zec_funding" -e syntheticSolSwapFunding "$sol_funding" \
    -e syntheticPrivateSwap "$private_swap" -e syntheticTrackedRequests "$tracked_requests" -e syntheticSecurity "$wallet_security" \
    -e syntheticNetworkMessageSending "$network_message_send" -e syntheticApprovalRules "$approval_rules" \
    -e syntheticWebsiteWallet "$website_wallet" -e syntheticWalletReplacement "$wallet_replacement" \
    -e syntheticPublicZecMax "$public_zec_max" -e syntheticZecOperation "${swap_mode:-none}" \
    app.zigs.android.test/androidx.test.runner.AndroidJUnitRunner > "$work/android.log" 2>&1

  if [[ -n "$apple_role" ]]; then awk '/^Apple peer: /{print}' "$work/apple.log"; fi
  local expected_tests='1 test'
  if [[ "$instrumentation" == SwapQuoteTest ]]; then expected_tests='2 tests'; fi
  if ! rg -q "^OK \($expected_tests\)$" "$work/android.log"; then
    awk '/^Time:|^Tests run:|^FAILURES|^INSTRUMENTATION_CODE:/{print}' "$work/android.log" >&2
    rg '^((java\.lang\.(AssertionError|IllegalArgumentException|IllegalStateException)|app\.zigs\.android\.(EngineError|WalletFlowError)|kotlinx\.coroutines\.TimeoutCancellationException)):'       "$work/android.log" | sed -E 's#/Users/[^ /]+#[home]#g' | head -3 >&2 || true
    rg '^Solana fixture:' "$work/services.log" | head -5 >&2 || true
    rg '^[[:space:]]+at app\.zigs\.android\.(SolanaSetup|PublicSolana|PublicZecPayments|MainnetWalletTest|PrivateSolanaWalletTest)' "$work/android.log" | head -5 >&2 || true
    echo "The synthetic $case_network payment did not finish." >&2
    exit 1
  fi
  if [[ -n "$peer_pid" ]]; then
    wait "$peer_pid"
    peer_pid=
    if [[ "$apple_role" == create ]]; then
      echo 'Apple submitted the isolated 2-of-2 payment. Android verified the incoming amount and exact transaction.'
    else
      echo 'Android named the verified Apple signing device and used general guidance when its check could not be verified.'
      echo 'Android submitted the isolated 2-of-2 payment. The Apple controllers confirmed the exact transaction.'
    fi
  elif (( network_message_send )); then
    echo 'Android proved and sent a fee-only message. After an interrupted response, it found the exact transaction and the recipient read its memo.'
  elif (( tracked_requests )); then
    echo 'Android and web agreed on the request proposal reference. Android reused the proposal and matched the confirmed receipt.'
  elif (( wallet_security )); then
    echo 'Android checked the saved file against the original share. A second signer and the browser verified its backup report.'
  elif [[ "$network" == paired-zcash ]]; then
    echo 'Two paired Android signers confirmed the same isolated Mainnet payment after an interrupted response.'
  elif [[ "$network" == paired-solana ]]; then
    echo 'Android and web agreed on the isolated paired wallet’s shielded Solana balances and verified the deposit after a lost response.'
  elif [[ "$network" == approval-rules ]]; then
    local rule="1-of-1"
    if [[ "$instrumentation" == *'#aSecondDeviceCanPayWithoutTheProposerApproving' ]]; then rule="1-of-2"; fi
    echo "Android checked setup, recovery and an isolated Zcash payment with the $rule rule on $case_network."
    if [[ "$case_network" == mainnet ]]; then echo "Android confirmed one public SOL payment using the same $rule rule."
    else echo "Android also verified its private Devnet wallet address and confirmed a deposit."
    fi
  elif [[ "$network" == private-single-approval ]]; then
    local rule="1-of-1"
    if [[ "$instrumentation" == *'#secondDeviceApprovesAndExecutesPrivateSolana' ]]; then rule="1-of-2"; fi
    echo "Android executed an isolated $rule private SOL payment on $case_network and recovered the exact receipt."
    echo 'The web verified the signed proposal, single approval, and transaction submitted by the executing device.'
  elif (( website_wallet )); then
    echo 'Android verified the dedicated website wallet, completed public Solana device setup and confirmed isolated SOL and USDC payments.'
  elif [[ "$network" == wallet-replacement-renewal ]]; then
    echo 'Android preserved the original inputs and verified destination of an expired replacement-wallet move, collected fresh approvals, and confirmed one exact receipt.'
  elif (( wallet_replacement )); then
    echo 'Android verified, approved and confirmed the isolated 2-of-3 ZEC replacement-wallet move.'
  elif [[ "$network" == zec-resend ]]; then
    echo 'Android resent the exact isolated 2-of-3 ZEC transaction after an interrupted submission and confirmed it once.'
    echo 'The sender and another signer verified the same raw receipt after rejecting altered or unconfirmed chain data.'
  elif [[ "$network" == zec-renewal ]]; then
    echo 'Android refused a five-minute-old Send review and recognized the same published proposal on retry.'
    echo 'Android preserved the original inputs and priority fee after expiry, collected new approvals, and confirmed the isolated 2-of-3 ZEC payment.'
    echo 'Building and sharing the proof sent nothing. The selected signer refused altered bytes and sent the checked payment once.'
  elif [[ "$network" == zec-send-hold ]]; then
    echo 'The local ZEC hold survived missing and cancelled payment records. A shared signature required explicit release or verified expiry.'
  elif [[ "$network" == zec-send-hold-all ]]; then
    echo 'After cancellation, a 2-of-2 wallet burned its unused matching approval and cleared the hold.'
  elif [[ "$network" == zec-recovery ]]; then
    echo 'Android refused a changed proposal. It waited for sufficient confirmations before marking the original funds spent and listed the confirmed outgoing transaction.'
  elif [[ "$network" == zec-deadline ]]; then
    echo 'Android allowed the last eligible ZEC submission attempt, refused late approval, submission and retry, and kept the outcome open until the expiry margin cleared.'
  elif [[ "$network" == zec-repropose ]]; then
    echo 'Another signer reviewed and reproposed an expired unsigned payment with current funds. Android remembered earlier signing and rejected a stale fresh review.'
  elif [[ "$network" == zec-names ]]; then
    echo 'Android confirmed its isolated Testnet name payment and refused to use a changed or stale registry before publishing and approving.'
  elif (( public_zec_max )); then
    echo 'Android approved and confirmed the maximum public-recipient ZEC payment with the exact fee.'
  elif [[ "$private_swap" != none ]]; then
    echo "Android and the web signer approved an isolated private SOL swap deposit and Android verified the $private_swap payout."
  elif [[ "$instrumentation" == "$private_wallet_test" ]]; then
    echo "Android and web checked the isolated $case_network private Solana wallet, balances, deposit and recovery."
    echo "Android and web combined and verified two shares for the same private Solana payment."
    echo "The web recognized the signed local-proving setting and the recovery readers preserved it."
    if (( proof_staged )); then
      echo 'Android created, coordinated, and executed a private payment that the web engine verified.'
      echo 'Android recovered the exact finalized receipt after the isolated submission response was lost.'
    fi
  elif [[ "$instrumentation" == SwapQuoteTest ]]; then
    echo 'Android obtained exact swap estimates through the isolated Worker and refused mismatched quote amounts.'
    echo 'Android verified signed live quote terms, restored the saved quote, and checked provider status.'
  elif (( zec_funding )); then
    echo 'Android approved and submitted an isolated 2-of-2 ZEC swap deposit and verified the finalized SOL payout.'
  elif (( sol_funding )); then
    echo 'Android approved and submitted an isolated 2-of-2 public SOL swap deposit and scanned the confirmed ZEC payout.'
  else
    echo 'Android confirmed the isolated Zcash batch, public ZEC move and payments, and automatic SOL and USDC payments.'
  fi
  kill "$services_pid"
  wait "$services_pid" || true
  services_pid=
}

run_apple_interop() {
  run_case testnet 'MixedWalletTest#androidAndAppleSignAnIsolatedPayment'
  run_case testnet 'MixedWalletTest#appleAndAndroidSignAnIsolatedPayment'
}

if [[ "$network" == zec-proof-and-send ]]; then
  network=zec-renewal run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  network=zec-resend run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  network=paired-zcash run_case mainnet 'FileWalletSetupTest#pairedDevicesRecoverTheExactMainnetPaymentAfterALostResponse'
  network=mainnet run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch' zec
  network=apple-interop run_apple_interop
  exit
fi
if [[ "$network" == zec-send-hold || "$network" == zec-recovery ]]; then
  run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  network=zec-send-hold-all run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  network=zec-renewal run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  exit
fi
if [[ "$network" == zec-deadline ]]; then
  run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  network=zec-renewal run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  exit
fi
if [[ "$network" == zec-repropose ]]; then
  run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  network=zec-renewal run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  network=wallet-replacement-renewal run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  exit
fi
if [[ "$network" == apple-interop ]]; then
  run_apple_interop
  exit
fi
if [[ "$network" == requests || "$network" == network-messages ]]; then
  run_case mainnet 'MainnetWalletTest#trackedRequestsReuseOneProposalAndMatchAChainReceipt'
  exit
fi
if [[ "$network" == security ]]; then
  run_case mainnet 'MainnetWalletTest#recoveryChecksKeepTheShareAndPublishSignedProgress'
  exit
fi
if [[ "$network" == zec-names ]]; then
  run_case testnet 'MainnetWalletTest#testnetNamePaymentChecksTheRegistryOnBothDevices'
  exit
fi
if [[ "$network" == website-payments || "$network" == wallet-replacement || "$network" == wallet-replacement-renewal || "$network" == public-zec-max || "$network" == zec-resend || "$network" == zec-renewal ]]; then
  run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch'
  exit
fi
if [[ "$network" == approval-rules ]]; then
  for case_network in mainnet testnet; do
    run_case "$case_network" 'MainnetWalletTest#oneDeviceCanSetUpPayAndRecover'
    run_case "$case_network" 'MainnetWalletTest#aSecondDeviceCanPayWithoutTheProposerApproving'
  done
  exit
fi
if [[ "$network" == private-single-approval ]]; then
  for case_network in mainnet testnet; do
    run_case "$case_network" 'PrivateSolanaWalletTest#oneDevicePaysWithPrivateSolana'
    run_case "$case_network" 'PrivateSolanaWalletTest#secondDeviceApprovesAndExecutesPrivateSolana'
  done
  exit
fi
if [[ "$network" == paired-zcash ]]; then
  run_case mainnet 'FileWalletSetupTest#pairedDevicesRecoverTheExactMainnetPaymentAfterALostResponse'
  exit
fi
if [[ "$network" == paired-solana ]]; then
  run_case mainnet 'FileWalletSetupTest#pairedSolanaBalancesAndDepositAgreeWithWeb'
  exit
fi
if [[ "$network" == private-solana ]]; then
  run_case mainnet "$private_wallet_test"
  run_case testnet "$private_wallet_test"
  exit
fi
if [[ "$network" != mainnet ]]; then
  run_apple_interop
  run_case testnet "$private_wallet_test"
fi
if [[ "$network" != testnet ]]; then
  run_case mainnet MainnetWalletTest
  run_case mainnet "$private_wallet_test"
  run_case mainnet SwapQuoteTest
  run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch' zec
  run_case mainnet 'MainnetWalletTest#mainnetRulesRequireTwoOfThreeForABatch' sol
  if (( proof_staged )); then
    run_case mainnet "$private_wallet_test" private-zec
    run_case mainnet "$private_wallet_test" private-usdc
  fi
fi
