#if canImport(AVFoundation)
import AVFoundation
import UniformTypeIdentifiers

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
    let asset = AVURLAsset(url: URL(string: "otohari-stream://library/" + UUID().uuidString)!)
    private let request: URLRequest
    let capture: PlaybackCapture?
    private var conversion: ConvertedTrack?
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

    init(request: URLRequest, converted: URLRequest? = nil, opusSupported: Bool = true, capture: PlaybackCapture? = nil) {
        self.opusSupported = opusSupported
        self.capture = capture
        self.request = request
        reader = StreamReader(capture: capture)
        super.init()
        if let converted, let original = request.url {
            response = nil
            conversion = ConvertedTrack(original: original, converted: converted, capture: capture, staged: { [weak self] converted in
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
        // All delegate-visible state is fixed before the first request. Each
        // reader serializes its own close and rejects late requests.
        asset.resourceLoader.setDelegate(self, queue: reader.worker)
    }

    func close() {
        asset.resourceLoader.setDelegate(nil, queue: nil)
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
