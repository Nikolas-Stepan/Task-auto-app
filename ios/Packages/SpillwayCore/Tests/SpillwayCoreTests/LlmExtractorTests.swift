import XCTest
@testable import SpillwayCore

final class FakeLlm: GenerativeLlm, @unchecked Sendable {
    let out: String
    var lastParams: GenerationParams?
    let info = EngineInfo("fake", "Fake LLM", .LLAMA_CPP, "fake")
    init(_ out: String) { self.out = out }
    func generate(_ prompt: String, _ params: GenerationParams) async throws -> Generation { lastParams = params; return Generation(out) }
}

/// Port of LlmExtractorTest.kt.
final class LlmExtractorTests: XCTestCase {
    let zone = ZoneId.of("Europe/Bratislava")
    var ctx: ExtractionContext { ExtractionContext(now: ZonedDateTime.of(LocalDate(2025, 12, 10), LocalTime(9, 30), zone).toInstant(), zone: zone) }

    func testHallucinatedDeadlinesPeopleAndMerchantsAreDropped() async throws {
        let llm = FakeLlm("""
        <think>
        </think>{"tasks":[{"title":"Order coffee","source":"order coffee","when":"tomorrow at 9","people":["Barista Bob"],"merchant":"Starbucks","questions":[]},
                    {"title":"Call Mum","source":"call Mum today","when":"today","people":["Mum"],"questions":[]}]}
        """)
        let r = try await LlmExtractor(llm).extract("Order coffee, call Mum today.", ctx)
        XCTAssertEqual(r.extractor.kind, .LOCAL_LLM)
        XCTAssertNotNil(llm.lastParams?.grammar, "output is grammar-constrained")
        guard r.tasks.count == 2 else { return XCTFail("got \(r.tasks.map(\.title))") }
        let coffee = r.tasks[0]
        XCTAssertNil(coffee.deadline, "'tomorrow at 9' was never said")
        XCTAssertTrue(coffee.people.isEmpty)
        XCTAssertNil(coffee.purchase, "merchant was invented")
        XCTAssertTrue(r.warnings.contains { $0.contains("tomorrow at 9") })
        let mum = r.tasks[1]
        XCTAssertEqual(mum.deadline?.value.date, LocalDate(2025, 12, 10))
        XCTAssertEqual(mum.deadline?.provenance, .USER_STATED)
        XCTAssertEqual(mum.people.map(\.value), ["Mum"])
    }

    func testUnreadableOutputFallsBackToTheLabelledBasicParser() async throws {
        let r = try await LlmExtractor(FakeLlm("sorry I can't")).extract("Order coffee, call Mum today.", ctx)
        XCTAssertEqual(r.extractor.kind, .RULES)
        XCTAssertEqual(r.warnings.count, 1)
        XCTAssertTrue(r.warnings.first?.contains("basic parser") ?? false)
        XCTAssertEqual(r.tasks.count, 2)
    }

    func t(_ title: String, _ source: String) -> String {
        "{\"title\":\"\(title)\",\"source\":\"\(source)\",\"when\":null,\"repeat\":null,\"people\":[],\"merchant\":null,\"recipient\":null,\"amount\":null,\"quantity\":null,\"constraints\":[],\"questions\":[]}"
    }
    let seven = "I need to call the dentist I have to renew my passport also pick up the dry cleaning and pay the electricity bill " +
        "then email Martin about the invoice don't forget to get groceries for the weekend and book a table for Saturday"

    func testOutputRoomGrowsWithTheDictation() async throws {
        let llm = FakeLlm("{\"tasks\":[\(t("Call the dentist", "call the dentist"))]}")
        _ = try await LlmExtractor(llm).extract(seven, ctx)
        XCTAssertGreaterThanOrEqual(llm.lastParams?.maxTokens ?? 0, 7 * 90)
    }

    func testAnAnswerCutOffPartWayKeepsTheFinishedTasksAndAddsTheRest() async throws {
        let cut = "{\"tasks\":[\(t("Call the dentist", "call the dentist")),\(t("Renew passport", "renew my passport")),{\"title\":\"Pick up dry cl"
        let r = try await LlmExtractor(FakeLlm(cut)).extract(seven, ctx)
        XCTAssertEqual(r.extractor.kind, .LOCAL_LLM)
        XCTAssertEqual(r.tasks.count, 7, "\(r.tasks.map(\.title))")
        XCTAssertEqual(r.tasks.first?.title, "Call the dentist")
        XCTAssertTrue(r.warnings.contains { $0.contains("missed") })
    }

    func testSeparateActionsMergedByTheModelAreSplitAgain() async throws {
        let merged = "{\"tasks\":[\(t("Errands", "call the bank and pay the rent")),\(t("Gift cards", "buy two gift cards, one for Anna and one for Peter"))]}"
        let r = try await LlmExtractor(FakeLlm(merged)).extract("Call the bank and pay the rent. Buy two gift cards, one for Anna and one for Peter.", ctx)
        XCTAssertEqual(r.tasks.map(\.title), ["Call the bank", "Pay the rent", "Gift cards"])
    }

    func testNothingSaidIsDroppedWhenTheModelSkipsAnItem() async throws {
        let r = try await LlmExtractor(FakeLlm("{\"tasks\":[\(t("Call Mum", "call Mum"))]}")).extract("Call Mum. Renew the car insurance.", ctx)
        XCTAssertEqual(r.tasks.count, 2)
        XCTAssertTrue(r.tasks.last?.title.hasPrefix("Renew the car insurance") ?? false)
    }

    func testLongDictationsAreSentInPiecesThatFit() {
        let long = (1...40).map { "Call person number \($0) about the project update." }.joined(separator: " ")
        let chunks = LlmExtractor.chunks(long)
        XCTAssertTrue(chunks.count > 1 && chunks.allSatisfy { $0.count <= LlmExtractor.chunkChars })
        XCTAssertEqual(chunks.joined(separator: " "), long)
    }

    func testThePromptCarriesTheLocalDate() {
        XCTAssertTrue(LlmExtractionPrompt.prompt("x", ctx.now, zone).contains("Today is Wednesday 10 December 2025, 09:30."))
    }
}
