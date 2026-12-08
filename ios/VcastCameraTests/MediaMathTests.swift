import XCTest

final class H264Tests: XCTestCase {
    func testAvccToAnnexB() {
        let avcc = Data([0, 0, 0, 2, 0x65, 0x88, 0, 0, 0, 1, 0x41])
        let out = H264.avccToAnnexB(avcc)
        XCTAssertEqual(out.map { [UInt8]($0) }, [0, 0, 0, 1, 0x65, 0x88, 0, 0, 0, 1, 0x41])
        XCTAssertEqual(H264.nalTypes(annexB: out!), [5, 1])
    }

    func testTwoByteLengths() {
        let avcc = Data([0, 3, 0x06, 0xAA, 0xBB])
        XCTAssertEqual(H264.avccToAnnexB(avcc, nalLengthSize: 2).map { [UInt8]($0) }, [0, 0, 0, 1, 0x06, 0xAA, 0xBB])
    }

    func testMalformed() {
        XCTAssertNil(H264.avccToAnnexB(Data([0, 0, 0, 9, 0x65])))
        XCTAssertNil(H264.avccToAnnexB(Data([0, 0, 0])))
        XCTAssertNil(H264.avccToAnnexB(Data([0, 0, 0, 0])))
        XCTAssertNil(H264.avccToAnnexB(Data([0, 1, 0x65]), nalLengthSize: 5))
        XCTAssertEqual(H264.avccToAnnexB(Data()), Data())
    }

    func testParameterSets() {
        let sps = Data([0x67, 0x64, 0x00, 0x28])
        let pps = Data([0x68, 0xEE, 0x3C, 0x80])
        let ps = H264.annexB(parameterSets: [sps, Data(), pps])
        XCTAssertEqual([UInt8](ps), [0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0, 0, 0, 1, 0x68, 0xEE, 0x3C, 0x80])
        XCTAssertEqual(H264.nalTypes(annexB: ps), [7, 8])
    }
}

final class AACTests: XCTestCase {
    func testAudioSpecificConfig() {
        XCTAssertEqual(AAC.audioSpecificConfig(sampleRate: 48000, channels: 1).map { [UInt8]($0) }, [0x11, 0x88])
        XCTAssertEqual(AAC.audioSpecificConfig(sampleRate: 48000, channels: 2).map { [UInt8]($0) }, [0x11, 0x90])
        XCTAssertEqual(AAC.audioSpecificConfig(sampleRate: 44100, channels: 2).map { [UInt8]($0) }, [0x12, 0x10])
        XCTAssertNil(AAC.audioSpecificConfig(sampleRate: 47000, channels: 1))
        XCTAssertNil(AAC.audioSpecificConfig(sampleRate: 48000, channels: 0))
    }

    func testFramePts() {
        XCTAssertEqual(AAC.framePts(baseUs: 1_000_000, frameIndex: 0, sampleRate: 48000), 1_000_000)
        XCTAssertEqual(AAC.framePts(baseUs: 0, frameIndex: 1, sampleRate: 48000), 21_333)
        XCTAssertEqual(AAC.framePts(baseUs: 0, frameIndex: 375, sampleRate: 48000), 8_000_000)
    }
}

final class OrientationTests: XCTestCase {
    func testAutoFollowsDevice() {
        XCTAssertEqual(OrientationMath.sendRotation(mode: .auto, device: .landscapeRight, previous: .portrait), .landscapeRight)
        XCTAssertEqual(OrientationMath.sendRotation(mode: .auto, device: .portrait, previous: .landscapeLeft), .portrait)
        XCTAssertEqual(OrientationMath.sendRotation(mode: .auto, device: nil, previous: .landscapeLeft), .landscapeLeft)
        XCTAssertTrue(OrientationMath.encodedSize(resolution: .p1080, mode: .auto, device: .landscapeLeft, previous: .portrait) == (1920, 1080))
        XCTAssertTrue(OrientationMath.encodedSize(resolution: .p1080, mode: .auto, device: .portrait, previous: .portrait) == (1080, 1920))
        XCTAssertTrue(OrientationMath.encodedSize(resolution: .p720, mode: .auto, device: .portraitUpsideDown, previous: .portrait) == (720, 1280))
    }

    func testPortraitLock() {
        for d: DeviceRotation? in [.portrait, .portraitUpsideDown, .landscapeLeft, .landscapeRight, nil] {
            XCTAssertEqual(OrientationMath.sendRotation(mode: .portrait, device: d, previous: .landscapeLeft), .portrait)
            XCTAssertTrue(OrientationMath.encodedSize(resolution: .p1080, mode: .portrait, device: d, previous: .landscapeLeft) == (1080, 1920))
        }
    }

    func testLandscapeLock() {
        XCTAssertEqual(OrientationMath.sendRotation(mode: .landscape, device: .landscapeRight, previous: .portrait), .landscapeRight)
        XCTAssertEqual(OrientationMath.sendRotation(mode: .landscape, device: .portrait, previous: .landscapeRight), .landscapeRight)
        XCTAssertEqual(OrientationMath.sendRotation(mode: .landscape, device: .portrait, previous: .portrait), .landscapeLeft)
        XCTAssertEqual(OrientationMath.sendRotation(mode: .landscape, device: nil, previous: .portrait, lastLandscape: .landscapeRight), .landscapeRight)
        for d: DeviceRotation? in [.portrait, .portraitUpsideDown, .landscapeLeft, .landscapeRight, nil] {
            XCTAssertTrue(OrientationMath.encodedSize(resolution: .p1080, mode: .landscape, device: d, previous: .portrait) == (1920, 1080))
            XCTAssertTrue(OrientationMath.encodedSize(resolution: .p720, mode: .landscape, device: d, previous: .portrait) == (1280, 720))
        }
    }

    func testCaptureOrientationMapping() {
        // AVCaptureVideoOrientation: portrait 1, upside down 2, landscapeRight 3, landscapeLeft 4.
        XCTAssertEqual(OrientationMath.captureVideoOrientationRaw(.portrait), 1)
        XCTAssertEqual(OrientationMath.captureVideoOrientationRaw(.portraitUpsideDown), 2)
        XCTAssertEqual(OrientationMath.captureVideoOrientationRaw(.landscapeLeft), 3)
        XCTAssertEqual(OrientationMath.captureVideoOrientationRaw(.landscapeRight), 4)
        XCTAssertEqual(OrientationMath.captureVideoOrientationRaw(interfaceOrientationRaw: 4), 4)
        XCTAssertEqual(OrientationMath.captureVideoOrientationRaw(interfaceOrientationRaw: 0), 1)
    }

    func testInterfaceMasks() {
        XCTAssertEqual(OrientationMath.interfaceMaskRaw(mode: .auto, isPad: false), 2 | 8 | 16)
        XCTAssertEqual(OrientationMath.interfaceMaskRaw(mode: .auto, isPad: true), 2 | 4 | 8 | 16)
        XCTAssertEqual(OrientationMath.interfaceMaskRaw(mode: .portrait, isPad: true), 2)
        XCTAssertEqual(OrientationMath.interfaceMaskRaw(mode: .landscape, isPad: false), 8 | 16)
    }

    func testCycle() {
        XCTAssertEqual(OrientationMode.auto.next, .portrait)
        XCTAssertEqual(OrientationMode.portrait.next, .landscape)
        XCTAssertEqual(OrientationMode.landscape.next, .auto)
    }

    func testAutoBitrate() {
        XCTAssertEqual(BitrateChoice.autoBitrate(width: 1280, height: 720, fps: 30), 4_000_000)
        XCTAssertEqual(BitrateChoice.autoBitrate(width: 1920, height: 1080, fps: 30), 8_000_000)
        XCTAssertEqual(BitrateChoice.autoBitrate(width: 1920, height: 1080, fps: 60), 12_000_000)
        XCTAssertEqual(BitrateChoice.m12.bitsPerSecond(width: 1, height: 1, fps: 30), 12_000_000)
        XCTAssertEqual(BitrateChoice.autoBitrate(width: 160, height: 120, fps: 30), 2_000_000)
    }
}

final class ExposureTests: XCTestCase {
    func testTemperature() {
        XCTAssertEqual(ExposureMath.clampTemperature(1000), 2500)
        XCTAssertEqual(ExposureMath.clampTemperature(9000), 8000)
        XCTAssertEqual(ExposureMath.clampTemperature(5600), 5600)
        XCTAssertEqual(ExposureMath.clampTemperature(.nan), 5600)
        XCTAssertNil(ExposureMath.temperature(for: .auto, manual: 4000))
        XCTAssertEqual(ExposureMath.temperature(for: .daylight, manual: 4000), 5500)
        XCTAssertEqual(ExposureMath.temperature(for: .cloudy, manual: 4000), 6500)
        XCTAssertEqual(ExposureMath.temperature(for: .indoor, manual: 4000), 3200)
        XCTAssertEqual(ExposureMath.temperature(for: .fluorescent, manual: 4000), 4000)
        XCTAssertEqual(ExposureMath.temperature(for: .manual, manual: 12000), 8000)
        XCTAssertEqual(ExposureMath.formatTemperature(5600), "5600 K")
    }

    func testGains() {
        let g = ExposureMath.clampGains(red: 0.5, green: 2, blue: 9, maxGain: 4)
        XCTAssertEqual(g.red, 1)
        XCTAssertEqual(g.green, 2)
        XCTAssertEqual(g.blue, 4)
        XCTAssertEqual(ExposureMath.clampGains(red: .infinity, green: 1, blue: 1, maxGain: 4).red, 1)
    }

    func testISO() {
        XCTAssertEqual(ExposureMath.clampISO(20, min: 32, max: 3072), 32)
        XCTAssertEqual(ExposureMath.clampISO(400, min: 32, max: 3072), 400)
        XCTAssertEqual(ExposureMath.clampISO(9000, min: 32, max: 3072), 3072)
        XCTAssertEqual(ExposureMath.formatISO(400), "ISO 400")
    }

    func testShutterLimits() {
        let r30 = ExposureMath.shutterRange(minSeconds: 1.0 / 8000, maxSeconds: 1.0, fps: 30)
        XCTAssertEqual(r30.lowerBound, 1.0 / 8000, accuracy: 1e-12)
        XCTAssertEqual(r30.upperBound, 1.0 / 30, accuracy: 1e-12)
        let r60 = ExposureMath.shutterRange(minSeconds: 1.0 / 8000, maxSeconds: 1.0, fps: 60)
        XCTAssertEqual(r60.upperBound, 1.0 / 60, accuracy: 1e-12)
        let short = ExposureMath.shutterRange(minSeconds: 1.0 / 8000, maxSeconds: 1.0 / 100, fps: 30)
        XCTAssertEqual(short.upperBound, 1.0 / 100, accuracy: 1e-12)
        XCTAssertEqual(ExposureMath.clampShutter(0.5, range: r30), 1.0 / 30, accuracy: 1e-12)
        XCTAssertEqual(ExposureMath.clampShutter(1e-6, range: r30), 1.0 / 8000, accuracy: 1e-12)
    }

    func testShutterSlider() {
        let r = ExposureMath.shutterRange(minSeconds: 1.0 / 8000, maxSeconds: 1.0, fps: 30)
        XCTAssertEqual(ExposureMath.shutter(fromSlider: 0, range: r), r.lowerBound, accuracy: 1e-9)
        XCTAssertEqual(ExposureMath.shutter(fromSlider: 1, range: r), r.upperBound, accuracy: 1e-9)
        XCTAssertEqual(ExposureMath.shutter(fromSlider: 2, range: r), r.upperBound, accuracy: 1e-9)
        for s in [1.0 / 4000, 1.0 / 500, 1.0 / 60] {
            let t = ExposureMath.slider(fromShutter: s, range: r)
            XCTAssertEqual(ExposureMath.shutter(fromSlider: t, range: r), s, accuracy: s * 1e-6)
        }
        XCTAssertEqual(ExposureMath.formatShutter(1.0 / 60), "1/60 s")
        XCTAssertEqual(ExposureMath.formatShutter(1.0 / 8000), "1/8000 s")
        XCTAssertEqual(ExposureMath.formatShutter(1.5), "1.5 s")
    }

    func testZoom() {
        XCTAssertEqual(ExposureMath.clampZoom(0.5, maxZoom: 10), 1)
        XCTAssertEqual(ExposureMath.clampZoom(20, maxZoom: 10), 10)
        XCTAssertEqual(ExposureMath.clampZoom(3, maxZoom: 0.5), 1)
    }
}

final class SettingsTests: XCTestCase {
    func testDecodeToleratesMissingAndBadValues() throws {
        let s = try JSONDecoder().decode(CameraSettings.self, from: Data("{}".utf8))
        XCTAssertEqual(s, CameraSettings())
        let t = try JSONDecoder().decode(CameraSettings.self, from: Data(
            "{\"fps\":45,\"temperature\":99999,\"orientation\":\"sideways\",\"grid\":true,\"resolution\":\"p720\"}".utf8))
        XCTAssertEqual(t.fps, 30)
        XCTAssertEqual(t.temperature, 8000)
        XCTAssertEqual(t.orientation, .auto)
        XCTAssertTrue(t.grid)
        XCTAssertEqual(t.resolution, .p720)
    }

    func testRoundTripThroughDefaults() {
        let suite = "vcast-tests-\(UUID().uuidString)"
        let d = UserDefaults(suiteName: suite)!
        defer { d.removePersistentDomain(forName: suite) }
        var s = CameraSettings()
        s.orientation = .landscape
        s.whiteBalance = .manual
        s.temperature = 4300
        s.manualExposure = true
        s.iso = 800
        s.fps = 60
        s.save(to: d)
        XCTAssertEqual(CameraSettings.load(from: d), s)
    }
}
