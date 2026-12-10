import Foundation

let deviceName = "Apple test signer"
let fixtureChainDirectory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let fixtureSuite = "app.zigs.synthetic-interoperability." + UUID().uuidString
let fixtureDefaults = UserDefaults(suiteName: fixtureSuite)!
func zec(_ amount: Int?) -> String { String(amount ?? 0) + " zat" }
func short(_ text: String, _ count: Int = 12) -> String { String(text.prefix(count)) }

@main struct AppleLab {
    @MainActor static func main() async throws {
        defer { fixtureDefaults.removePersistentDomain(forName: fixtureSuite) }
        fixtureDefaults.set("http://127.0.0.1:18787", forKey: "zf-server")
        fixtureDefaults.set("Synthetic Apple signer", forKey: "zf-name")
        let role = CommandLine.arguments[2]
        guard ["create", "join"].contains(role) else { throw ZigsError("Unknown synthetic Apple role") }
        let creates = role == "create"
        let seat = creates ? 1 : 2
        let model = GroupModel()
        try await openWallet(model, creates: creates)
        let number = try await waitFor { model.safetyNumber ?? "" }
        _ = try await fixture("number", number)
        model.confirmSafetyNumber(shown: number)
        report("safety number available")
        let address = try await waitFor {
            (model.myVerified && model.localSeats == [seat]) ? model.state.wallet?.str("address") ?? "" : ""
        }
        _ = try await fixture("apple-address", address)
        report("address verified")
        if creates { try await proposePayment(model) }
        else { _ = try await waitFor { try await fixture("android-approval-checked") } }
        try await settle(model, seat: seat, sends: creates)
    }

    @MainActor private static func openWallet(_ model: GroupModel, creates: Bool) async throws {
        if creates {
            try await model.createGroup(name: "Synthetic Apple-created wallet", n: 2, t: 2)
            let group = try await waitFor { model.localSeats.contains(1) ? model.gid ?? "" : "" }
            guard let fragment = URL(string: model.inviteLink(group))?.fragment else {
                throw ZigsError("Apple could not make the synthetic invitation")
            }
            _ = try await fixture("invite", "zigs://join#" + fragment)
            report("created 2-of-2 wallet")
        } else {
            let invite = try await waitFor { try await fixture("invite") }
            model.join(invite)
            report("joined")
        }
    }

    @MainActor private static func proposePayment(_ model: GroupModel) async throws {
        let recipient = try await waitFor { try await fixture("android-recipient") }
        _ = try await waitFor {
            await model.chain?.sync()
            return model.chain?.balance?.int("spendable") == 1_000_000 ? "ready" : ""
        }
        try await model.propose(payees: [(to: recipient, amount: 100_000)], note: "Synthetic Apple payment")
        report("proposed payment to Android")
    }

    @MainActor private static func settle(_ model: GroupModel, seat: Int, sends: Bool) async throws {
        var approved = Set<String>()
        var startedProof = false
        var sent = false
        for _ in 0..<1200 {
            for session in model.state.sessions where session.amount == 100_000 {
                if model.pendingApprovals(session).contains(seat), !approved.contains(session.id),
                   case .success(let inspected) = model.inspect(session),
                   inspected.int("fee") == session.doc.int("fee") {
                    model.approve(session, seat)
                    approved.insert(session.id)
                    report("checked terms and approved")
                }
                if sends && !startedProof && model.canProve(session) {
                    model.prove(session)
                    startedProof = true
                    report("started native proof")
                }
                if sends && !sent && session.doc.doc("final") != nil {
                    model.broadcast(session)
                    sent = true
                    report("requested direct chain submission")
                }
                if session.status == "broadcast", let transaction = session.doc.str("broadcastTxid") {
                    await model.chain?.sync()
                    if model.chain?.sent.contains(transaction) == true {
                        _ = try await fixture("apple-confirmed", transaction)
                        report("confirmed synthetic settlement")
                        return
                    }
                }
            }
            try await Task.sleep(for: .milliseconds(300))
        }
        throw ZigsError("Apple peer timed out before confirmation")
    }

    private static func report(_ status: String) {
        print("Apple peer: " + status)
        fflush(stdout)
    }

    private static func fixture(_ path: String, _ value: String? = nil) async throws -> String {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:18808/" + path)!)
        if let value {
            request.httpMethod = "POST"
            request.httpBody = Data(value.utf8)
        }
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw ZigsError("The synthetic fixture rejected " + path)
        }
        return String(decoding: data, as: UTF8.self)
    }

    @MainActor private static func waitFor(_ value: () async throws -> String) async throws -> String {
        for _ in 0..<150 {
            let text = try await value()
            if !text.isEmpty { return text }
            try await Task.sleep(for: .milliseconds(500))
        }
        throw ZigsError("Apple peer timed out waiting for setup")
    }
}
func payTitle(_ ss: Session) -> String {
    let payees = ss.doc["payees"] as? [Doc] ?? []
    if let note = ss.doc.str("note") { return note }
    if payees.count > 1 { return "Payment to \(payees.count) recipients" }
    return payees.first?.str("to").map { "Payment to \(short($0, 6))" } ?? "Payment"
}
