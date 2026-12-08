import XCTest

final class ProtocolTests: XCTestCase {
    func testHeaderLayoutIsBigEndian() {
        let h = VcastProtocol.header(type: 0x11, length: 5, ptsUs: 0x0102_0304_0506_0708)
        XCTAssertEqual([UInt8](h), [0x11, 0, 0, 0, 5, 1, 2, 3, 4, 5, 6, 7, 8])
        XCTAssertEqual(h.count, VcastProtocol.headerSize)
    }

    func testEncodeFrameRoundTrip() {
        let payload = Data([9, 8, 7])
        let f = VcastProtocol.encodeFrame(type: VcastProtocol.typeVideoKeyframe, payload: payload, ptsUs: 123_456_789)
        XCTAssertEqual(f.count, 16)
        XCTAssertEqual(VcastProtocol.parseHeader(f), .init(type: 0x12, length: 3, ptsUs: 123_456_789))
        XCTAssertEqual(f.suffix(3), payload)
    }

    func testNegativePts() {
        let f = VcastProtocol.encodeFrame(type: VcastProtocol.typePing, payload: Data(), ptsUs: -1)
        XCTAssertEqual(VcastProtocol.parseHeader(f)?.ptsUs, -1)
    }

    func testFrameTypesMatchAndroid() {
        XCTAssertEqual(VcastProtocol.typeHello, 0x01)
        XCTAssertEqual(VcastProtocol.typeVideoConfig, 0x10)
        XCTAssertEqual(VcastProtocol.typeVideoFrame, 0x11)
        XCTAssertEqual(VcastProtocol.typeVideoKeyframe, 0x12)
        XCTAssertEqual(VcastProtocol.typeAudioConfig, 0x20)
        XCTAssertEqual(VcastProtocol.typeAudioFrame, 0x21)
        XCTAssertEqual(VcastProtocol.typePing, 0x30)
        XCTAssertEqual(VcastProtocol.typeBye, 0x31)
        XCTAssertEqual(VcastProtocol.discoveryPort, 48689)
        XCTAssertEqual(VcastProtocol.defaultStreamPort, 48690)
        XCTAssertEqual(VcastProtocol.handshake, Data("VCAST/1\n".utf8))
        XCTAssertEqual(VcastProtocol.discoveryQuery, Data("VCAST?\n".utf8))
    }

    func testHelloPayload() throws {
        let p = VcastProtocol.helloPayload(device: "iPhone \"X\"", os: "iOS 17.2", app: "1.5.0")
        XCTAssertEqual(String(data: p, encoding: .utf8), "{\"device\":\"iPhone \\\"X\\\"\",\"os\":\"iOS 17.2\",\"app\":\"1.5.0\"}")
        XCTAssertNotNil(try JSONSerialization.jsonObject(with: p))
    }

    func testJsonQuoteEscapes() {
        XCTAssertEqual(VcastProtocol.jsonQuote("a\\b\n\t\u{1}"), "\"a\\\\b\\n\\t\\u0001\"")
        XCTAssertEqual(VcastProtocol.jsonQuote("Café 📷"), "\"Café 📷\"")
    }

    func testVideoConfigPayload() {
        let ps = Data([0, 0, 0, 1, 0x67, 0x42, 0, 0, 0, 1, 0x68, 0xce])
        let p = VcastProtocol.videoConfigPayload(codec: VcastProtocol.videoCodecH264, parameterSets: ps)
        XCTAssertEqual(p.first, 1)
        XCTAssertEqual(p.dropFirst(), ps)
    }

    func testAudioConfigPayload() {
        let p = VcastProtocol.audioConfigPayload(codec: VcastProtocol.audioCodecAAC, sampleRate: 48000, channels: 1, asc: Data([0x11, 0x88]))
        XCTAssertEqual([UInt8](p), [1, 0x00, 0x00, 0xBB, 0x80, 1, 0x11, 0x88])
    }

    func testDiscoveryReply() {
        let r = VcastProtocol.parseDiscoveryReply(Data("VCAST!\n{\"name\":\"Studio OBS\",\"port\":48700,\"version\":1}".utf8))
        XCTAssertEqual(r, .init(name: "Studio OBS", port: 48700, version: 1))
    }

    func testDiscoveryReplyDefaultsAndPadding() {
        let r = VcastProtocol.parseDiscoveryReply(Data("VCAST!\n{}\u{0}\u{0}".utf8))
        XCTAssertEqual(r, .init(name: "OBS", port: 48690, version: 1))
        let blank = VcastProtocol.parseDiscoveryReply(Data("VCAST!\n{\"name\":\"  \"}".utf8))
        XCTAssertEqual(blank?.name, "OBS")
    }

    func testDiscoveryReplyRejectsGarbage() {
        XCTAssertNil(VcastProtocol.parseDiscoveryReply(Data("VCAST?\n".utf8)))
        XCTAssertNil(VcastProtocol.parseDiscoveryReply(Data("VCAST!\nnot json".utf8)))
        XCTAssertNil(VcastProtocol.parseDiscoveryReply(Data("VCAST!\n{\"port\":70000}".utf8)))
        XCTAssertNil(VcastProtocol.parseDiscoveryReply(Data("VCAST!\n{\"port\":0}".utf8)))
        XCTAssertNil(VcastProtocol.parseDiscoveryReply(Data([0xff, 0xfe])))
    }

    func testHandshake() {
        XCTAssertEqual(VcastProtocol.parseHandshakeLine("VCAST/1 OK Living room\n"), .ok(receiverName: "Living room"))
        XCTAssertEqual(VcastProtocol.parseHandshakeLine("VCAST/1 OK"), .ok(receiverName: ""))
        XCTAssertEqual(VcastProtocol.parseHandshakeLine("VCAST/1 ERR busy\r\n"), .err(reason: "busy"))
        XCTAssertEqual(VcastProtocol.parseHandshakeLine("VCAST/1 ERR"), .err(reason: "refused"))
        if case .err(let reason) = VcastProtocol.parseHandshakeLine("HTTP/1.1 400") {
            XCTAssertTrue(reason.hasPrefix("unexpected reply"))
        } else {
            XCTFail("expected an error")
        }
    }

    func testHostPort() {
        XCTAssertEqual(VcastProtocol.parseHostPort("192.168.1.5"), .init(host: "192.168.1.5", port: 48690))
        XCTAssertEqual(VcastProtocol.parseHostPort(" 192.168.1.5:5000 "), .init(host: "192.168.1.5", port: 5000))
        XCTAssertEqual(VcastProtocol.parseHostPort("obs-pc.local:48690"), .init(host: "obs-pc.local", port: 48690))
        XCTAssertEqual(VcastProtocol.parseHostPort("[fe80::1]:6000"), .init(host: "fe80::1", port: 6000))
        XCTAssertEqual(VcastProtocol.parseHostPort("[fe80::1]"), .init(host: "fe80::1", port: 48690))
        XCTAssertEqual(VcastProtocol.parseHostPort("fe80::1"), .init(host: "fe80::1", port: 48690))
        XCTAssertNil(VcastProtocol.parseHostPort(""))
        XCTAssertNil(VcastProtocol.parseHostPort("1.2.3.4:0"))
        XCTAssertNil(VcastProtocol.parseHostPort("1.2.3.4:70000"))
        XCTAssertNil(VcastProtocol.parseHostPort("1.2.3.4:abc"))
        XCTAssertNil(VcastProtocol.parseHostPort(":5000"))
        XCTAssertNil(VcastProtocol.parseHostPort("a b"))
        XCTAssertNil(VcastProtocol.parseHostPort("[fe80::1]x"))
    }
}

final class SendQueueTests: XCTestCase {
    private func frame(_ n: Int) -> Data { Data(count: n) }

    func testDropsVideoUntilKeyframe() {
        let q = SendQueue(softLimitBytes: 100, hardLimitBytes: 300)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeVideoConfig, frame: frame(10)), .queued)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeVideoFrame, frame: frame(60)), .queued)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeVideoFrame, frame: frame(60)), .droppedNeedSync)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeVideoFrame, frame: frame(1)), .droppedNeedSync)
        // The keyframe evicts the stale P-frame but keeps the config.
        XCTAssertEqual(q.offer(type: VcastProtocol.typeVideoKeyframe, frame: frame(95)), .queued)
        XCTAssertEqual(q.count, 2)
        XCTAssertEqual(q.bytes, 105)
        XCTAssertEqual(q.droppedVideoFrames, 3)
        XCTAssertEqual(q.poll()?.count, 10)
        XCTAssertEqual(q.poll()?.count, 95)
        XCTAssertNil(q.poll())
        XCTAssertEqual(q.offer(type: VcastProtocol.typeVideoFrame, frame: frame(50)), .queued)
    }

    func testAudioOnlyDroppedAboveHardLimit() {
        let q = SendQueue(softLimitBytes: 100, hardLimitBytes: 300)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeAudioFrame, frame: frame(250)), .queued)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeAudioFrame, frame: frame(50)), .queued)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeAudioFrame, frame: frame(1)), .dropped)
        XCTAssertEqual(q.droppedAudioFrames, 1)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeAudioConfig, frame: frame(10)), .queued)
        XCTAssertEqual(q.offer(type: VcastProtocol.typePing, frame: frame(13)), .queued)
    }

    func testCloseAndBye() {
        let q = SendQueue()
        _ = q.offer(type: VcastProtocol.typeVideoFrame, frame: frame(10))
        q.clear()
        q.offerFinal(frame(13))
        XCTAssertTrue(q.isClosed)
        XCTAssertEqual(q.offer(type: VcastProtocol.typeAudioFrame, frame: frame(1)), .closed)
        XCTAssertEqual(q.poll()?.count, 13)
        XCTAssertNil(q.poll())
    }

    func testFifoOrderOverManyFrames() {
        let q = SendQueue(softLimitBytes: 1 << 20, hardLimitBytes: 8 << 20)
        for i in 0..<500 {
            XCTAssertEqual(q.offer(type: VcastProtocol.typeAudioFrame, frame: Data([UInt8(i & 0xff), 0])), .queued)
            if i % 3 == 0 { XCTAssertNotNil(q.poll()) }
        }
        var last = -1
        var n = 0
        while let f = q.poll() {
            let v = Int(f[0])
            if last >= 0 { XCTAssertEqual(v, (last + 1) & 0xff) }
            last = v
            n += 1
        }
        XCTAssertEqual(n, 500 - 167)
        XCTAssertEqual(q.bytes, 0)
    }
}
