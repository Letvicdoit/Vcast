import SwiftUI
import AVFoundation

struct ContentView: View {
    @EnvironmentObject var model: AppModel
    @State private var showReceivers = false
    @State private var showSettings = false
    @State private var pinchStartZoom: Double = 1
    @State private var focusPoint: CGPoint?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            CameraPreview(
                session: model.camera.session,
                onTap: { devicePoint, viewPoint in
                    model.camera.focus(at: devicePoint)
                    focusPoint = viewPoint
                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) {
                        if focusPoint == viewPoint { focusPoint = nil }
                    }
                },
                onPinch: { scale, state in
                    if state == .began { pinchStartZoom = model.settings.zoom }
                    let z = ExposureMath.clampZoom(pinchStartZoom * Double(scale), maxZoom: model.caps.maxZoom)
                    if abs(z - model.settings.zoom) > 0.01 { model.settings.zoom = z }
                }
            )
            .ignoresSafeArea()

            if model.settings.grid {
                GridOverlay().ignoresSafeArea()
            }

            if let p = focusPoint {
                RoundedRectangle(cornerRadius: 4)
                    .stroke(Color.yellow, lineWidth: 1.5)
                    .frame(width: 70, height: 70)
                    .position(p)
                    .ignoresSafeArea()
                    .allowsHitTesting(false)
            }

            VStack(spacing: 0) {
                topBar
                Spacer()
                bottomBar
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
        }
        .preferredColorScheme(.dark)
        .statusBarHidden(false)
        .sheet(isPresented: $showReceivers) {
            ReceiverSheet().environmentObject(model)
        }
        .sheet(isPresented: $showSettings) {
            SettingsSheet().environmentObject(model)
        }
        .onAppear { model.onAppear() }
        .onChange(of: model.selected) { _ in model.updateNetworkLabel() }
    }

    private var topBar: some View {
        VStack(spacing: 4) {
            HStack(spacing: 8) {
                Circle()
                    .fill(stateColor)
                    .frame(width: 10, height: 10)
                Text(model.status)
                    .font(.subheadline.weight(.medium))
                    .foregroundColor(model.statusIsError ? .orange : .white)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                Spacer(minLength: 4)
                if !model.bitrateText.isEmpty {
                    Text(model.bitrateText)
                        .font(.caption.monospacedDigit())
                        .foregroundColor(.white.opacity(0.9))
                }
            }
            HStack {
                Text("\(model.networkLabel) · \(model.sendSize) · \(model.settings.orientation.label)")
                    .font(.caption2)
                    .foregroundColor(.white.opacity(0.75))
                Spacer()
            }
        }
        .padding(10)
        .background(.ultraThinMaterial)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    private var stateColor: Color {
        switch model.state {
        case .idle: return .gray
        case .connecting, .reconnecting: return .yellow
        case .sending: return .red
        }
    }

    private var bottomBar: some View {
        VStack(spacing: 10) {
            HStack(spacing: 10) {
                quickButton(model.settings.mic ? "mic.fill" : "mic.slash.fill", label: model.settings.mic ? "Mic on" : "Mic off",
                            active: model.settings.mic) { model.settings.mic.toggle() }
                quickButton("grid", label: "Grid", active: model.settings.grid) { model.settings.grid.toggle() }
                quickButton(orientationIcon, label: model.settings.orientation.label, active: model.settings.orientation != .auto) {
                    model.cycleOrientation()
                }
                if model.caps.hasTorch {
                    quickButton(model.settings.torch ? "flashlight.on.fill" : "flashlight.off.fill", label: "Torch",
                                active: model.settings.torch) { model.settings.torch.toggle() }
                }
                quickButton("arrow.triangle.2.circlepath.camera", label: "Flip", active: false) {
                    model.settings.frontCamera.toggle()
                    model.settings.torch = false
                }
                quickButton("slider.horizontal.3", label: "Settings", active: false) { showSettings = true }
            }

            HStack(spacing: 12) {
                Button {
                    showReceivers = true
                } label: {
                    HStack {
                        Image(systemName: "tv")
                        VStack(alignment: .leading, spacing: 1) {
                            Text(model.selected?.name ?? "Choose receiver")
                                .font(.subheadline.weight(.semibold))
                                .lineLimit(1)
                            if let s = model.selected {
                                Text(s.id).font(.caption2).foregroundColor(.white.opacity(0.7))
                            }
                        }
                        Spacer(minLength: 0)
                        Image(systemName: "chevron.up")
                            .font(.caption)
                    }
                    .foregroundColor(.white)
                    .padding(.horizontal, 12)
                    .frame(height: 56)
                    .background(.ultraThinMaterial)
                    .clipShape(RoundedRectangle(cornerRadius: 14))
                }
                .disabled(model.state != .idle)

                Button {
                    model.toggle()
                } label: {
                    Text(model.state == .idle ? "Start" : "Stop")
                        .font(.title3.weight(.bold))
                        .foregroundColor(.white)
                        .frame(width: 120, height: 56)
                        .background(model.state == .idle ? Color.accentColor : Color.red)
                        .clipShape(RoundedRectangle(cornerRadius: 14))
                }
            }

            Text("Vcast Camera · developed by Victor Abah")
                .font(.caption2)
                .foregroundColor(.white.opacity(0.6))
        }
    }

    private var orientationIcon: String {
        switch model.settings.orientation {
        case .auto: return "arrow.triangle.2.circlepath"
        case .portrait: return "rectangle.portrait"
        case .landscape: return "rectangle"
        }
    }

    private func quickButton(_ icon: String, label: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 18, weight: .semibold))
                .foregroundColor(active ? .yellow : .white)
                .frame(width: 44, height: 44)
                .background(.ultraThinMaterial)
                .clipShape(Circle())
        }
        .accessibilityLabel(label)
    }
}
