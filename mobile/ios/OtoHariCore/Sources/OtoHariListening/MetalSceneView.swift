#if canImport(MetalKit)
import SwiftUI
import MetalKit
import OtoHariCore

/// Compile only the selected scene. The serial cache prevents the background and
/// foreground presentations from compiling the same shader at the same time.
final class ScenePipelines {
    static let device = MTLCreateSystemDefaultDevice()
    private static let compiler = DispatchQueue(label: "app.otohari.visuals.compiler", qos: .userInitiated)
    private static let cache: NSCache<NSNumber, ScenePipelines> = {
        let cache = NSCache<NSNumber, ScenePipelines>()
        cache.countLimit = 5
        return cache
    }()
    let draw: MTLRenderPipelineState
    let present: MTLRenderPipelineState

    init?(scene: Int) {
        guard let device = Self.device, Visualizer.activeSignals.indices.contains(scene),
              let url = Bundle.module.url(forResource: "scenes", withExtension: "msl", subdirectory: "VisualScenes"),
              let source = try? String(contentsOf: url, encoding: .utf8),
              let library = try? device.makeLibrary(source: "#define SCENE \(scene)\n" + source, options: nil),
              let vertex = library.makeFunction(name: "sceneVertex") else { return nil }
        func pipeline(_ name: String) -> MTLRenderPipelineState? {
            guard let shader = library.makeFunction(name: name) else { return nil }
            let descriptor = MTLRenderPipelineDescriptor()
            descriptor.vertexFunction = vertex
            descriptor.fragmentFunction = shader
            descriptor.colorAttachments[0].pixelFormat = .bgra8Unorm
            return try? device.makeRenderPipelineState(descriptor: descriptor)
        }
        guard let draw = pipeline("sceneFragment"), let present = pipeline("scenePresent") else { return nil }
        self.draw = draw
        self.present = present
    }

    static func load(scene: Int, completion: @escaping @MainActor (ScenePipelines?) -> Void) {
        compiler.async {
            let key = NSNumber(value: scene)
            let result = cache.object(forKey: key) ?? ScenePipelines(scene: scene)
            if let result { cache.setObject(result, forKey: key) }
            DispatchQueue.main.async { completion(result) }
        }
    }
}

#if os(iOS) || os(tvOS)
/// Separate feedback surfaces per view. The blurred background runs at a much
/// lower resolution and never shares a writable texture with the artwork.
struct MetalSceneView: UIViewRepresentable {
    let scene: Int
    let buffer: VisualLiveBuffer
    let accent: Color
    let palette: VisualPalette
    let speed: VisualSpeed
    let reduced: Bool
    let backdrop: Bool
    let onReady: () -> Void
    let onFailure: () -> Void

    static var available: Bool { ScenePipelines.device != nil }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> MTKView {
        let view = MTKView(frame: .zero, device: ScenePipelines.device)
        view.isUserInteractionEnabled = false
        view.isAccessibilityElement = false
        view.isPaused = true
        view.colorPixelFormat = .bgra8Unorm
        view.framebufferOnly = true
        view.delegate = context.coordinator
        context.coordinator.start(view, scene: scene)
        return view
    }

    func updateUIView(_ view: MTKView, context: Context) {
        view.preferredFramesPerSecond = reduced ? 2 : (backdrop ? 24 : 60)
        context.coordinator.configure(self)
    }

    static func dismantleUIView(_ view: MTKView, coordinator: Coordinator) {
        view.isPaused = true
        view.delegate = nil
        coordinator.stop()
    }

    @MainActor final class Coordinator: NSObject, MTKViewDelegate {
        private let slots = DispatchSemaphore(value: 2)
        private var commandQueue: MTLCommandQueue?
        private var pipelines: ScenePipelines?
        private var textures: [MTLTexture] = []
        private var previous = 0
        private var historyValid = false
        private var revision = -1
        private var lastTick: CFTimeInterval?
        private var frame = VisualSceneFrame()
        private var configured: MetalSceneView?
        private var tint = SIMD3<Float>(0.72, 0.94, 0.39)
        private var announced = false

        func configure(_ input: MetalSceneView) {
            if configured?.palette != input.palette || configured?.reduced != input.reduced {
                historyValid = false
            }
            if configured?.accent != input.accent {
                var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
                if UIColor(input.accent).getRed(&r, green: &g, blue: &b, alpha: &a) {
                    tint = SIMD3(Float(r), Float(g), Float(b))
                }
            }
            configured = input
        }

        func start(_ view: MTKView, scene: Int) {
            ScenePipelines.load(scene: scene) { [weak self, weak view] pipelines in
                guard let self, let view, self.configured != nil else { return }
                guard let pipelines, let queue = view.device?.makeCommandQueue() else {
                    self.fail(view)
                    return
                }
                self.commandQueue = queue
                self.pipelines = pipelines
                view.isPaused = false
            }
        }

        func stop() {
            configured = nil
            textures.removeAll()
            commandQueue = nil
            pipelines = nil
        }

        private func fail(_ view: MTKView) {
            view.isPaused = true
            let failure = configured?.onFailure
            stop()
            failure?()
        }

        func mtkView(_ view: MTKView, drawableSizeWillChange size: CGSize) {
            historyValid = false
        }

        private func prepareTextures(_ device: MTLDevice, size: CGSize, backdrop: Bool) -> Bool {
            let pixels = VisualSceneFrame.size(width: Int(size.width), height: Int(size.height),
                                               limit: backdrop ? 256 : (television ? 1024 : 768))
            if let current = textures.first, current.width == pixels.width, current.height == pixels.height { return true }
            let descriptor = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .bgra8Unorm,
                width: pixels.width, height: pixels.height, mipmapped: false)
            descriptor.storageMode = .private
            descriptor.usage = [.shaderRead, .renderTarget]
            guard let a = device.makeTexture(descriptor: descriptor),
                  let b = device.makeTexture(descriptor: descriptor) else { return false }
            textures = [a, b]
            previous = 0
            historyValid = false
            return true
        }

        func draw(in view: MTKView) {
            guard let input = configured, let device = view.device, let pipelines,
                  view.window != nil, view.drawableSize.width >= 2, view.drawableSize.height >= 2,
                  slots.wait(timeout: .now()) == .success else { return }
            var submitted = false
            defer { if !submitted { slots.signal() } }
            guard prepareTextures(device, size: view.drawableSize, backdrop: input.backdrop),
                  let commands = commandQueue?.makeCommandBuffer() else { fail(view); return }
            guard let drawable = view.currentDrawable else { return }
            if revision != input.buffer.revision {
                revision = input.buffer.revision
                frame = VisualSceneFrame()
                lastTick = nil
                historyValid = false
            }

            let read = textures[previous]
            let write = textures[1 - previous]
            let now = CACurrentMediaTime()
            frame.step(width: write.width, height: write.height, dt: Float(now - (lastTick ?? now - 1.0 / 60.0)),
                       samples: input.buffer.targetBands, palette: input.palette, accent: tint,
                       speed: input.speed, reduced: input.reduced, hasPrevious: historyValid)
            lastTick = now

            func encoder(_ target: MTLTexture, clear: Bool = false) -> MTLRenderCommandEncoder? {
                let pass = MTLRenderPassDescriptor()
                pass.colorAttachments[0].texture = target
                pass.colorAttachments[0].loadAction = clear ? .clear : .dontCare
                pass.colorAttachments[0].storeAction = .store
                return commands.makeRenderCommandEncoder(descriptor: pass)
            }
            if !historyValid {
                guard let clear = encoder(read, clear: true) else { fail(view); return }
                clear.endEncoding()
            }
            guard let render = encoder(write) else { fail(view); return }
            render.setRenderPipelineState(pipelines.draw)
            render.setFragmentTexture(read, index: 0)
            frame.uniforms.withUnsafeBytes { bytes in
                if let data = bytes.baseAddress { render.setFragmentBytes(data, length: bytes.count, index: 0) }
            }
            render.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            render.endEncoding()
            guard let present = encoder(drawable.texture) else { fail(view); return }
            present.setRenderPipelineState(pipelines.present)
            present.setFragmentTexture(write, index: 0)
            present.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            present.endEncoding()

            let initial = !announced
            announced = true
            commands.addCompletedHandler { [weak self, weak view, slots] completed in
                slots.signal()
                let ok = completed.status == .completed
                guard initial || !ok else { return }
                DispatchQueue.main.async {
                    guard let self, let view, self.configured != nil else { return }
                    if ok { self.configured?.onReady() } else { self.fail(view) }
                }
            }
            commands.present(drawable)
            commands.commit()
            submitted = true
            previous = 1 - previous
            historyValid = !input.reduced
        }
    }
}
#endif
#endif
