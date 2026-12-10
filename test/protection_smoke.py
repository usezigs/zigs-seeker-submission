"""Verify Android credential protection on a fresh, disposable emulator."""

import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET


PACKAGE = "app.zigs.android"
RUNNER = f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner"
FIXTURE = f"{PACKAGE}.WalletProtectionTest#seedLegacyWalletForCredentialSmokeTest"
XML_PATH = "/data/local/tmp/zigs-protection-smoke.xml"
WALLET = "Example protected wallet"
TEST_PIN = "452183"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial", help="Serial of the dedicated ZigsParityTest emulator")
    args = parser.parse_args()

    def adb(*command):
        return subprocess.check_output(
            ["adb", "-s", args.serial, *command], stderr=subprocess.DEVNULL, timeout=25
        ).decode()

    def shell(*command):
        return adb("shell", *command)

    def nodes():
        shell("uiautomator", "dump", XML_PATH)
        return ET.fromstring(adb("exec-out", "cat", XML_PATH))

    def wait(label, package=PACKAGE, action=False):
        for _ in range(10):
            root = nodes()
            parents = {child: parent for parent in root.iter() for child in parent}
            for node in root.iter("node"):
                if node.get("package") != package or label not in (
                    node.get("text"), node.get("content-desc"), node.get("resource-id")
                ):
                    continue
                owner = node
                while action and owner is not None and owner.get("clickable") != "true":
                    owner = parents.get(owner)
                if owner is not None and owner.get("enabled") == "true":
                    return owner
            time.sleep(0.3)
        raise RuntimeError(f"Missing expected screen control: {label}")

    def tap(label, package=PACKAGE):
        node = wait(label, package, action=True)
        x0, y0, x1, y1 = map(int, re.findall(r"\d+", node.get("bounds")))
        shell("input", "tap", str((x0 + x1) // 2), str((y0 + y1) // 2))

    def start():
        shell("am", "force-stop", PACKAGE)
        shell("am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")

    def enter_pin():
        wait("com.android.systemui:id/lockPassword", "com.android.systemui")
        shell("input", "text", TEST_PIN)
        shell("input", "keyevent", "KEYCODE_ENTER")

    if not args.serial.startswith("emulator-") or adb("emu", "avd", "name").splitlines()[0] != "ZigsParityTest":
        raise RuntimeError("Use the disposable ZigsParityTest emulator.")

    if "OK (1 test)" not in shell("am", "instrument", "-w", "-e", "class", FIXTURE,
                                  "-e", "seedWalletProtection", "true", RUNNER):
        raise RuntimeError("Install the test APK and start with a fresh wallet on the emulator.")
    if "Pin set" not in shell("locksettings", "set-pin", TEST_PIN):
        raise RuntimeError("The disposable emulator needs an unset screen lock.")
    try:
        start()
        wait(WALLET)
        tap("Create another")
        tap("Skip for now")
        tap("Go back")
        tap("Skip for now")
        tap("Continue setup")
        wait("Who is this wallet for?")
        tap("Back")
        tap("Protect this device")
        wait("com.android.systemui:id/lockPassword", "com.android.systemui")
        shell("input", "keyevent", "KEYCODE_BACK")
        if any(node.get("resource-id") == "com.android.systemui:id/lockPassword"
               for node in nodes().iter("node")):
            shell("input", "keyevent", "KEYCODE_BACK")
        wait("Skip for now")

        tap("Protect this device")
        enter_pin()
        wait("Who is this wallet for?")
        tap("Back")
        wait(WALLET)

        start()
        wait("Unlock saved wallets")
        assert all(node.get("text") != WALLET for node in nodes().iter("node"))
        tap("Unlock saved wallets")
        enter_pin()
        wait(WALLET)

        tap("Menu")
        tap("Device protection")
        tap("Lock Zigs")
        wait("Unlock saved wallets")
        print("Android PIN enrollment, cancellation, legacy wallet migration, restart unlock and manual lock passed.")
    finally:
        shell("rm", "-f", XML_PATH)


if __name__ == "__main__":
    main()
