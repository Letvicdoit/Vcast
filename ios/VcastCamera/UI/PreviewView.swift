import SwiftUI
import AVFoundation
import UIKit

/// UIView whose layer is the capture preview. Follows the interface orientation.
final class PreviewUIView: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
    var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }

    var onTap: ((CGPoint, CGPoint) -> Void)?   // device point, view point
    var onPinch: ((CGFloat, UIGestureRecognizer.State) -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        previewLayer.videoGravity = .resizeAspect
        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapped(_:))))
        addGestureRecognizer(UIPinchGestureRecognizer(target: self, action: #selector(pinched(_:))))
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func layoutSubviews() {
        super.layoutSubviews()
        updateOrientation()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        updateOrientation()
    }

    func updateOrientation() {
        guard let c = previewLayer.connection, c.isVideoOrientationSupported,
              let io = window?.windowScene?.interfaceOrientation else { return }
        let raw = OrientationMath.captureVideoOrientationRaw(interfaceOrientationRaw: io.rawValue)
        if let o = AVCaptureVideoOrientation(rawValue: raw), c.videoOrientation != o {
            c.videoOrientation = o
        }
    }

    @objc private func tapped(_ g: UITapGestureRecognizer) {
        let p = g.location(in: self)
        onTap?(previewLayer.captureDevicePointConverted(fromLayerPoint: p), p)
    }

    @objc private func pinched(_ g: UIPinchGestureRecognizer) {
        onPinch?(g.scale, g.state)
    }
}

struct CameraPreview: UIViewRepresentable {
    let session: AVCaptureSession
    var onTap: (CGPoint, CGPoint) -> Void
    var onPinch: (CGFloat, UIGestureRecognizer.State) -> Void

    func makeUIView(context: Context) -> PreviewUIView {
        let v = PreviewUIView()
        v.previewLayer.session = session
        v.onTap = onTap
        v.onPinch = onPinch
        return v
    }

    func updateUIView(_ uiView: PreviewUIView, context: Context) {
        uiView.onTap = onTap
        uiView.onPinch = onPinch
        uiView.updateOrientation()
    }
}

/// Rule-of-thirds lines. A UI overlay only; never part of the sent video.
struct GridOverlay: View {
    var body: some View {
        GeometryReader { geo in
            Path { p in
                let w = geo.size.width, h = geo.size.height
                for i in 1...2 {
                    let x = w * CGFloat(i) / 3
                    let y = h * CGFloat(i) / 3
                    p.move(to: CGPoint(x: x, y: 0)); p.addLine(to: CGPoint(x: x, y: h))
                    p.move(to: CGPoint(x: 0, y: y)); p.addLine(to: CGPoint(x: w, y: y))
                }
            }
            .stroke(Color.white.opacity(0.55), lineWidth: 1)
            .shadow(color: .black.opacity(0.5), radius: 1)
        }
        .allowsHitTesting(false)
    }
}
