import Foundation

/// Everything the user can set, persisted as JSON in UserDefaults.
struct CameraSettings: Codable, Equatable {
    var resolution: Resolution = .p1080
    var fps: Int = 30
    var bitrate: BitrateChoice = .auto
    var zoom: Double = 1
    var torch: Bool = false
    var focusLocked: Bool = false
    var exposureBias: Float = 0
    var whiteBalance: WhiteBalanceMode = .auto
    var temperature: Double = 5600
    var manualExposure: Bool = false
    var iso: Float = 400
    var shutterSeconds: Double = 1.0 / 60
    var stabilization: Bool = true
    var grid: Bool = false
    var orientation: OrientationMode = .auto
    var mic: Bool = true
    var frontCamera: Bool = false

    init() {}

    private enum CodingKeys: String, CodingKey {
        case resolution, fps, bitrate, zoom, torch, focusLocked, exposureBias, whiteBalance, temperature
        case manualExposure, iso, shutterSeconds, stabilization, grid, orientation, mic, frontCamera
    }

    /// Tolerates missing or unknown values so older saved settings still load.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        func v<T: Decodable>(_ key: CodingKeys, _ fallback: T) -> T {
            ((try? c.decodeIfPresent(T.self, forKey: key)) ?? nil) ?? fallback
        }
        let d = CameraSettings()
        resolution = v(.resolution, d.resolution)
        fps = v(.fps, d.fps)
        bitrate = v(.bitrate, d.bitrate)
        zoom = v(.zoom, d.zoom)
        torch = v(.torch, d.torch)
        focusLocked = v(.focusLocked, d.focusLocked)
        exposureBias = v(.exposureBias, d.exposureBias)
        whiteBalance = v(.whiteBalance, d.whiteBalance)
        temperature = v(.temperature, d.temperature)
        manualExposure = v(.manualExposure, d.manualExposure)
        iso = v(.iso, d.iso)
        shutterSeconds = v(.shutterSeconds, d.shutterSeconds)
        stabilization = v(.stabilization, d.stabilization)
        grid = v(.grid, d.grid)
        orientation = v(.orientation, d.orientation)
        mic = v(.mic, d.mic)
        frontCamera = v(.frontCamera, d.frontCamera)
        if fps != 30 && fps != 60 { fps = 30 }
        temperature = ExposureMath.clampTemperature(temperature)
    }

    static let defaultsKey = "cameraSettings"

    static func load(from defaults: UserDefaults, key: String = defaultsKey) -> CameraSettings {
        guard let data = defaults.data(forKey: key),
              let s = try? JSONDecoder().decode(CameraSettings.self, from: data) else {
            return CameraSettings()
        }
        return s
    }

    func save(to defaults: UserDefaults, key: String = defaultsKey) {
        if let data = try? JSONEncoder().encode(self) {
            defaults.set(data, forKey: key)
        }
    }
}

/// A receiver the user can connect to.
struct ReceiverInfo: Codable, Equatable, Hashable, Identifiable {
    var name: String
    var host: String
    var port: UInt16
    var id: String { "\(host):\(port)" }
}
