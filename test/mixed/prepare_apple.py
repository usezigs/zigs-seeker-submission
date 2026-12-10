"""Prepare the Apple controllers for a headless synthetic fixture, outside the checkout."""
import sys
from pathlib import Path

source = Path(sys.argv[1]) / "ios" / "Zigs"
work = Path(sys.argv[2])
output = work / "swift"
output.mkdir()
(work / "apple-chain").mkdir()

for name in (
    "Engine", "Store", "RelayWriteAuth", "Signed", "GroupSigned", "GroupModel",
    "Vault", "Backup", "Chain", "Lightwalletd", "Chat", "ChatModel", "RecipientBook",
):
    text = (source / f"{name}.swift").read_text()
    if name == "Vault":
        text = text[:text.index("    /// Returns nil if the item does not exist")]
        text += """    private static var testRecords: [String: Data] = [:]
    private static func read(_ account: String) throws -> Data? { testRecords[account] }
    private static func write(_ account: String, _ data: Data) -> Bool {
        testRecords[account] = data
        return true
    }
    private static func delete(_ account: String) { testRecords[account] = nil }
}
"""
    if name == "Backup":
        text = text[:text.index("private struct SeatRef:")]
    if name == "Chain":
        start = text.index("        servers: [", text.index("static let testnet"))
        end = text.index("\n", start)
        text = text[:start] + '        servers: [URL(string: "http://127.0.0.1:18808")!],' + text[end:]
        start = text.index("URL.applicationSupportDirectory")
        end = text.index("\n", text.index('.appendingPathComponent("chain", isDirectory: true)', start))
        text = text[:start] + 'fixtureChainDirectory' + text[end:]
    text = text.replace("UserDefaults.standard", "fixtureDefaults")
    (output / f"{name}.swift").write_text(text)
