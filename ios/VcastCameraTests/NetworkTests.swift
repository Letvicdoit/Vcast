import XCTest

final class NetworkTests: XCTestCase {
    private func ip(_ s: String) -> UInt32 { Subnet.parseIPv4(s)! }

    private func raw(_ name: String, _ addr: String, _ mask: String, up: Bool = true, loopback: Bool = false) -> NetworkSelection.RawInterface {
        .init(name: name, address: ip(addr), netmask: ip(mask), isUp: up, isLoopback: loopback)
    }

    func testParseAndFormat() {
        XCTAssertEqual(Subnet.parseIPv4("192.168.1.10"), 0xC0A8_010A)
        XCTAssertEqual(Subnet.format(0xC0A8_010A), "192.168.1.10")
        XCTAssertNil(Subnet.parseIPv4("192.168.1"))
        XCTAssertNil(Subnet.parseIPv4("192.168.1.256"))
        XCTAssertNil(Subnet.parseIPv4("a.b.c.d"))
        XCTAssertNil(Subnet.parseIPv4("1..2.3"))
        XCTAssertNil(Subnet.parseIPv4("obs-pc.local"))
        XCTAssertEqual(Subnet.prefixLength(netmask: ip("255.255.255.0")), 24)
        XCTAssertEqual(Subnet.prefixLength(netmask: ip("255.255.255.240")), 28)
    }

    func testBroadcast() {
        XCTAssertEqual(Subnet.broadcast(address: ip("192.168.1.10"), prefix: 24), ip("192.168.1.255"))
        XCTAssertEqual(Subnet.broadcast(address: ip("172.20.10.1"), prefix: 28), ip("172.20.10.15"))
        XCTAssertEqual(Subnet.broadcast(address: ip("10.1.2.3"), prefix: 16), ip("10.1.255.255"))
        XCTAssertNil(Subnet.broadcast(address: ip("10.1.2.3"), prefix: 31))
        XCTAssertNil(Subnet.broadcast(address: ip("10.1.2.3"), prefix: 32))
    }

    func testScanHosts() {
        let h24 = Subnet.scanHosts(address: ip("192.168.1.10"), prefix: 24)
        XCTAssertEqual(h24.count, 253)
        XCTAssertEqual(h24.first, ip("192.168.1.1"))
        XCTAssertEqual(h24.last, ip("192.168.1.254"))
        XCTAssertFalse(h24.contains(ip("192.168.1.10")))
        // Big subnets are limited to the /24 around our address.
        let h16 = Subnet.scanHosts(address: ip("10.1.2.3"), prefix: 16)
        XCTAssertEqual(h16.count, 253)
        XCTAssertEqual(h16.first, ip("10.1.2.1"))
        // Personal Hotspot is a /28.
        let hs = Subnet.scanHosts(address: ip("172.20.10.1"), prefix: 28)
        XCTAssertEqual(hs.count, 13)
        XCTAssertEqual(hs.first, ip("172.20.10.2"))
        XCTAssertEqual(hs.last, ip("172.20.10.14"))
    }

    private var sample: [NetworkSelection.RawInterface] {
        [
            raw("lo0", "127.0.0.1", "255.0.0.0", loopback: true),
            raw("pdp_ip0", "10.64.12.7", "255.255.255.255"),
            raw("en0", "192.168.1.10", "255.255.255.0"),
            raw("utun3", "10.8.0.2", "255.255.255.0"),
            raw("awdl0", "192.168.5.5", "255.255.255.0"),
            raw("bridge100", "172.20.10.1", "255.255.255.240"),
            raw("en2", "169.254.10.20", "255.255.0.0"),
            raw("en1", "192.168.50.2", "255.255.255.0", up: false),
        ]
    }

    func testUsableInterfacesKeepWifiAndHotspot() {
        let ifs = NetworkSelection.usable(sample)
        XCTAssertEqual(ifs.map { $0.name }, ["en0", "bridge100"])
        XCTAssertEqual(ifs[0].prefix, 24)
        XCTAssertEqual(ifs[1].prefix, 28)
        XCTAssertTrue(ifs[1].isHotspot)
        XCTAssertFalse(ifs[0].isHotspot)
    }

    func testBroadcastTargetsCoverEveryInterface() {
        let ifs = NetworkSelection.usable(sample)
        XCTAssertEqual(NetworkSelection.broadcastTargets(ifs), [ip("255.255.255.255"), ip("192.168.1.255"), ip("172.20.10.15")])
        XCTAssertEqual(NetworkSelection.broadcastTargets([]), [ip("255.255.255.255")])
    }

    func testScanTargetsIncludeHotspot() {
        let ifs = NetworkSelection.usable(sample)
        let t = NetworkSelection.scanTargets(ifs)
        XCTAssertEqual(t.count, 253 + 13)
        XCTAssertTrue(t.contains(ip("172.20.10.2")))
        XCTAssertTrue(t.contains(ip("192.168.1.20")))
        XCTAssertFalse(t.contains(ip("172.20.10.1")))
    }

    func testHotspotOnly() {
        let ifs = NetworkSelection.usable([raw("bridge100", "172.20.10.1", "255.255.255.240"), raw("pdp_ip0", "10.1.1.1", "255.255.255.255")])
        XCTAssertEqual(ifs.map { $0.name }, ["bridge100"])
        XCTAssertEqual(NetworkSelection.kind(interfaces: ifs, target: nil, internetViaWifi: false), .hotspot)
        XCTAssertEqual(NetworkSelection.kind(interfaces: ifs, target: "172.20.10.3", internetViaWifi: false), .hotspot)
    }

    func testNetworkKind() {
        let ifs = NetworkSelection.usable(sample)
        XCTAssertEqual(NetworkSelection.kind(interfaces: ifs, target: "172.20.10.3", internetViaWifi: true), .hotspot)
        XCTAssertEqual(NetworkSelection.kind(interfaces: ifs, target: "192.168.1.20", internetViaWifi: true), .wifi)
        XCTAssertEqual(NetworkSelection.kind(interfaces: ifs, target: "192.168.1.20", internetViaWifi: false), .wifiNoInternet)
        XCTAssertEqual(NetworkSelection.kind(interfaces: ifs, target: "10.0.0.5", internetViaWifi: true), .unknown)
        XCTAssertEqual(NetworkSelection.kind(interfaces: ifs, target: nil, internetViaWifi: false), .wifiNoInternet)
        XCTAssertEqual(NetworkSelection.kind(interfaces: [], target: nil, internetViaWifi: false), .none)
        XCTAssertEqual(NetworkSelection.Kind.hotspot.label, "This iPhone's hotspot")
        XCTAssertEqual(NetworkSelection.Kind.wifiNoInternet.label, "Wi-Fi (no internet)")
        XCTAssertEqual(NetworkSelection.Kind.wifi.label, "Wi-Fi")
    }

    func testInterfaceContains() {
        let i = LocalInterface(name: "en0", address: ip("192.168.1.10"), prefix: 24)
        XCTAssertTrue(i.contains(ip("192.168.1.200")))
        XCTAssertFalse(i.contains(ip("192.168.2.1")))
    }
}
