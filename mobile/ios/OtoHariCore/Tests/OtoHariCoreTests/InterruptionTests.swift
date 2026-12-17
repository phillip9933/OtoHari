import XCTest
#if os(iOS) || os(tvOS)
import AVFoundation
#endif
@testable import OtoHariPlayback

final class InterruptionTests: XCTestCase {
    func testRouteDisconnectOverridesSystemResumeRecommendation() {
        var state = Interruption()
        state.begin(wasPlaying: true, routeDisconnected: true)
        XCTAssertFalse(state.end(permitted: true))
        state.begin(wasPlaying: true)
        XCTAssertTrue(state.end(permitted: true))
    }

    #if os(iOS) || os(tvOS)
    @MainActor func testFirstLookupSurvivesNewOutputButNotDisconnectOrInterruption() async {
        let player = LibraryPlayer()
        defer { player.stop() }
        func post(_ name: Notification.Name, key: String, value: UInt) async {
            NotificationCenter.default.post(name: name, object: AVAudioSession.sharedInstance(), userInfo: [key: value])
            await withCheckedContinuation { completion in
                DispatchQueue.main.async { completion.resume() }
            }
        }
        let first = player.requestPlay()
        await post(AVAudioSession.routeChangeNotification, key: AVAudioSessionRouteChangeReasonKey,
                   value: AVAudioSession.RouteChangeReason.newDeviceAvailable.rawValue)
        XCTAssertTrue(player.acceptPlay(first))
        let next = player.requestPlay()
        await post(AVAudioSession.routeChangeNotification, key: AVAudioSessionRouteChangeReasonKey,
                   value: AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue)
        XCTAssertFalse(player.acceptPlay(next))
        let pending = player.requestPlay()
        await post(AVAudioSession.interruptionNotification, key: AVAudioSessionInterruptionTypeKey,
                   value: AVAudioSession.InterruptionType.began.rawValue)
        XCTAssertFalse(player.acceptPlay(pending))
        await post(AVAudioSession.interruptionNotification, key: AVAudioSessionInterruptionTypeKey,
                   value: AVAudioSession.InterruptionType.ended.rawValue)
        XCTAssertFalse(player.playing)
        XCTAssertTrue(player.acceptPlay(player.requestPlay()))
    }
    #endif

    func testOnlyResumeInterruptedPlaybackOnce() {
        var state = Interruption()
        state.begin(wasPlaying: true)
        XCTAssertTrue(state.end(permitted: true))
        XCTAssertFalse(state.end(permitted: true))
        state.begin(wasPlaying: false)
        XCTAssertFalse(state.end(permitted: true))
        state.begin(wasPlaying: true)
        XCTAssertFalse(state.end(permitted: false))
        XCTAssertFalse(state.end(permitted: true))
        state.begin(wasPlaying: true)
        state.cancel()
        XCTAssertFalse(state.end(permitted: true))
    }
}
