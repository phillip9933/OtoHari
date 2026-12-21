import OtoHariCore

/// A waveform replaces the visible number on the current song. Keep the
/// absolute position available to VoiceOver even when the same song repeats.
struct QueueAccessibility {
    let label: String
    let value: String
    let actionValue: String

    init(_ song: Track, index: Int, start: Int, language: AppLanguage, marker: InterfaceLabel? = nil) {
        label = song.artistName.isEmpty ? song.title : song.title + " · " + song.artistName
        let position = language[.queuePositionField] + " " + String(start + index + 1)
        value = marker.map { language[$0] + " · " + position } ?? position
        actionValue = song.title + " · " + value
    }
}
