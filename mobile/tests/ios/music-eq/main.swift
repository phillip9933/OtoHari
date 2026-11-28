import Foundation
let suite = "oto.music-eq.test." + UUID().uuidString
let prefs = UserDefaults(suiteName: suite)!
defer { prefs.removePersistentDomain(forName: suite) }
let eq = MusicEqualizer(defaults: prefs)
let music = [800, 600, 400, 200, 0, 0, 0, 0, 0, 0]
let headphones = [-200, 0, -800, -1200, -1100, 0, 0, 0, 0, 0]
eq.select(owner: "listener-A")
precondition(eq.save(owner: "listener-A", preset: "Bass Boost", levels: music))
precondition(eq.applying(to: headphones, enabled: true) == [0, 0, -1000, -1200, -1200, -600, -600, -600, -600, -600])
precondition(eq.applying(to: headphones, enabled: false) == music)
eq.select(owner: "listener-B")
precondition(!eq.enabled && eq.applying(to: headphones, enabled: true) == headphones)
precondition(!eq.save(owner: "listener-A", preset: "Jazz", levels: music))
let restored = MusicEqualizer(defaults: prefs)
restored.select(owner: "listener-A")
precondition(restored.state?["preset"] == "Bass Boost")
precondition(restored.save(owner: "listener-A", preset: "", levels: []))
precondition(!restored.enabled && restored.applying(to: headphones, enabled: true) == headphones)
