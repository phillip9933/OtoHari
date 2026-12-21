#if canImport(AVFoundation)
import AVFoundation
import UniformTypeIdentifiers

// Zero seek tolerance alone cannot supply a missing time index. Request
// precise timing for audible items, including the deck promoted by Smart Fade.
// Keep the first pass and waveform lightweight. Only a failed outgoing
// edge read can request a fresh index matching the audible timeline.
enum AudioAssetUse {
    case playback, analysis, preciseTail

    func asset(at url: URL) -> AVURLAsset {
        switch self {
        case .playback, .preciseTail:
            return AVURLAsset(url: url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        case .analysis:
            return AVURLAsset(url: url)
        }
    }
}

extension AVAssetResourceLoadingRequest: StreamSink {
    var window: StreamWindow? {
        guard let data = dataRequest else { return nil }
        return StreamWindow(requested: data.requestedOffset, current: data.currentOffset,
                            length: data.requestedLength, throughEnd: data.requestsAllDataToEndOfResource)
    }

    func describe(mime: String, length: Int64, seekable: Bool) {
        guard let info = contentInformationRequest else { return }
        let audioType = mime == "application/flac" ? "audio/flac" : mime
        info.contentType = UTType(mimeType: audioType)?.identifier ?? UTType.audio.identifier
        info.contentLength = length
        info.isByteRangeAccessSupported = seekable
    }

    func receive(_ data: Data) { dataRequest?.respond(with: data) }

    func finish(_ error: Error?) {
        if let error { finishLoading(with: error) }
        else { finishLoading() }
    }
}

/// Keep authentication on the original DN request, outside the AVAsset URL.
final class LibraryStream: NSObject, AVAssetResourceLoaderDelegate {
    private let reader: StreamReader
    @MainActor private let assets = NSHashTable<AVURLAsset>.weakObjects()
    private let request: URLRequest
    let capture: PlaybackCapture?
    private var conversion: ConvertedTrack?
    var validatedSize: Int64? { reader.validatedSize }
    func readAhead(_ enabled: Bool) { reader.readAhead(enabled) }
    var bufferedInFull: Bool { reader.stagedInFull }
    var bufferedAudio: CapturedAudio? { conversion?.bufferedAudio ?? reader.bufferedAudio }
    var canFill: Bool { reader.canFill }
    @MainActor private(set) var stagedInFull = false
    var retryable: Bool? { conversion?.failure.retryable ?? reader.failure.retryable }
    let opusSupported: Bool
    private(set) var response: StreamDelivery.Response? = .direct
    var playbackSource: String {
        switch response {
        case .converted: return "Converted stream"
        case .direct, .declined: return "Original stream"
        case nil: return "DN stream"
        }
    }

    @MainActor init(request: URLRequest, converted: URLRequest? = nil, opusSupported: Bool = true, capture: PlaybackCapture? = nil) {
        self.opusSupported = opusSupported
        self.capture = capture
        self.request = request
        reader = StreamReader(capture: capture, stage: true)
        super.init()
        if let converted, let original = request.url {
            response = nil
            conversion = ConvertedTrack(original: original, converted: converted, capture: capture, staged: { [weak self] converted in
                self?.stagedInFull = true
                self?.response = converted ? .converted : nil
            }) { [weak self] url, loading in
                guard let self else { loading.finish(URLError(.cancelled)); return }
                // Only the 409 retry removes the conversion query. A compatible file keeps it.
                self.response = url == original ? .declined : .direct
                var query = self.request
                query.url = url
                self.reader.start(loading, request: query)
            }
        }
    }

    /// Independent AVFoundation cursors, one authenticated source. A scan or
    /// standby seek must never reposition the decoder currently feeding audio.
    /// ConvertedTrack still stages the conversion just once.
    @MainActor func makeAsset(for use: AudioAssetUse) -> AVURLAsset {
        let asset = use.asset(at: URL(string: "otohari-stream://library/" + UUID().uuidString)!)
        asset.resourceLoader.setDelegate(self, queue: reader.worker)
        assets.add(asset)
        return asset
    }

    @MainActor func close() {
        for asset in assets.allObjects { asset.resourceLoader.setDelegate(nil, queue: nil) }
        assets.removeAllObjects()
        capture?.close()
        conversion?.close()
        reader.close()
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader,
                        shouldWaitForLoadingOfRequestedResource loading: AVAssetResourceLoadingRequest) -> Bool {
        guard loading.dataRequest == nil || loading.window != nil else { return false }
        if let conversion { conversion.request(loading) }
        else { reader.start(loading, request: request) }
        return true
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel loading: AVAssetResourceLoadingRequest) {
        conversion?.cancel(loading)
        reader.cancel(loading)
    }
}
#endif
