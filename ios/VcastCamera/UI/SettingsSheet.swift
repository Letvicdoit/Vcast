import SwiftUI

struct SettingsSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.presentationMode) private var presentationMode

    private var caps: CameraCapabilities { model.caps }

    private var shutterRange: ClosedRange<Double> {
        let lo = max(caps.minShutter, 1e-6)
        return lo...max(caps.maxShutter, lo * 1.0001)
    }

    private var isoRange: ClosedRange<Float> {
        caps.minISO...max(caps.maxISO, caps.minISO + 1)
    }

    var body: some View {
        NavigationView {
            Form {
                Section(header: Text("Video")) {
                    Picker("Resolution", selection: $model.settings.resolution) {
                        ForEach(Resolution.allCases) { Text($0.label).tag($0) }
                    }
                    Picker("Frame rate", selection: $model.settings.fps) {
                        Text("30 fps").tag(30)
                        if caps.supports60 || model.settings.fps == 60 { Text("60 fps").tag(60) }
                    }
                    if model.settings.fps == 60 && !caps.supports60 {
                        Text("This camera can't do 60 fps at \(model.settings.resolution.label); 30 fps is used.")
                            .font(.footnote).foregroundColor(.orange)
                    }
                    Picker("Bitrate", selection: $model.settings.bitrate) {
                        ForEach(BitrateChoice.allCases) { Text($0.label).tag($0) }
                    }
                    Picker("Orientation", selection: $model.settings.orientation) {
                        ForEach(OrientationMode.allCases) { Text($0.label).tag($0) }
                    }
                    Text("Sending \(model.sendSize)").font(.footnote).foregroundColor(.secondary)
                    Toggle("Video stabilization", isOn: $model.settings.stabilization)
                        .disabled(!caps.stabilizationSupported)
                }

                Section(header: Text("Camera")) {
                    Picker("Camera", selection: $model.settings.frontCamera) {
                        Text("Back").tag(false)
                        Text("Front").tag(true)
                    }
                    .pickerStyle(.segmented)
                    VStack(alignment: .leading) {
                        HStack {
                            Text("Zoom")
                            Spacer()
                            Text(String(format: "%.1f×", model.settings.zoom)).foregroundColor(.secondary)
                        }
                        Slider(value: $model.settings.zoom, in: 1...max(caps.maxZoom, 1.01))
                    }
                    if caps.hasTorch {
                        Toggle("Torch", isOn: $model.settings.torch)
                    }
                    Toggle("Lock focus (AF lock)", isOn: $model.settings.focusLocked)
                    Toggle("Grid lines", isOn: $model.settings.grid)
                    Text("Tap the picture to focus and expose there. Pinch to zoom. Grid lines are only shown on the phone.")
                        .font(.footnote).foregroundColor(.secondary)
                }

                Section(header: Text("Exposure")) {
                    if caps.customExposure {
                        Toggle("Manual ISO and shutter", isOn: $model.settings.manualExposure)
                    }
                    if model.settings.manualExposure && caps.customExposure {
                        VStack(alignment: .leading) {
                            HStack {
                                Text("ISO")
                                Spacer()
                                Text(ExposureMath.formatISO(ExposureMath.clampISO(model.settings.iso, min: caps.minISO, max: caps.maxISO)))
                                    .foregroundColor(.secondary)
                            }
                            Slider(value: $model.settings.iso, in: isoRange)
                        }
                        VStack(alignment: .leading) {
                            HStack {
                                Text("Shutter")
                                Spacer()
                                Text(ExposureMath.formatShutter(ExposureMath.clampShutter(model.settings.shutterSeconds, range: shutterRange)))
                                    .foregroundColor(.secondary)
                            }
                            Slider(value: Binding(
                                get: { ExposureMath.slider(fromShutter: model.settings.shutterSeconds, range: shutterRange) },
                                set: { model.settings.shutterSeconds = ExposureMath.shutter(fromSlider: $0, range: shutterRange) }
                            ), in: 0...1)
                        }
                    } else {
                        VStack(alignment: .leading) {
                            HStack {
                                Text("Exposure")
                                Spacer()
                                Text(String(format: "%+.1f EV", model.settings.exposureBias)).foregroundColor(.secondary)
                            }
                            Slider(value: $model.settings.exposureBias, in: max(caps.minBias, -3)...min(caps.maxBias, 3), step: 0.1)
                        }
                    }
                }

                Section(header: Text("White balance")) {
                    Picker("White balance", selection: $model.settings.whiteBalance) {
                        ForEach(WhiteBalanceMode.allCases) { Text($0.label).tag($0) }
                    }
                    if model.settings.whiteBalance == .manual {
                        VStack(alignment: .leading) {
                            HStack {
                                Text("Temperature")
                                Spacer()
                                Text(ExposureMath.formatTemperature(model.settings.temperature)).foregroundColor(.secondary)
                            }
                            Slider(value: $model.settings.temperature, in: ExposureMath.temperatureRange, step: 50)
                        }
                    }
                    if !caps.customWhiteBalance && model.settings.whiteBalance != .auto {
                        Text("This camera doesn't support custom white balance.").font(.footnote).foregroundColor(.orange)
                    }
                }

                Section(header: Text("Audio")) {
                    Toggle("Microphone", isOn: $model.settings.mic)
                }

                Section {
                    HStack {
                        Text("Version")
                        Spacer()
                        Text(AppModel.appVersion).foregroundColor(.secondary)
                    }
                    Text("Vcast Camera · developed by Victor Abah")
                        .font(.footnote).foregroundColor(.secondary)
                }
            }
            .navigationTitle("Camera settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { presentationMode.wrappedValue.dismiss() }
                }
            }
        }
        .navigationViewStyle(.stack)
    }
}
