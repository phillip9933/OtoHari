import Foundation

public struct TileAppearance: Equatable, Sendable, Decodable {
    public var buttonColor: String?
    public var buttonIconColor: String?
    public var buttonOrientation: String?
    public var iconMode: String?
    public var labelName: String?
    public var labelPosition: String?
    public var showLabel: Bool?
    public var faderOpacity: Int?
    public var textSize: String?
    public var vAlign: String?
    public var textOrientation: String?
    public var reserveLines: Bool?
    public var buttonHaptics: String?
    public var controlColorMode: String?
    public var controlFaceColor: String?
    public var controlIndicatorColor: String?
    public init() {}

    static func validColor(_ value: String) -> Bool {
        value.utf8.count == 7 && value.hasPrefix("#") && value.dropFirst().allSatisfy { $0.isASCII && $0.isHexDigit }
    }

    func valid(_ field: PlayerField) -> Bool {
        if !field.button && (buttonColor != nil || buttonIconColor != nil || buttonOrientation != nil ||
            labelName != nil || labelPosition != nil || showLabel != nil) { return false }
        for color in [buttonColor, buttonIconColor, controlFaceColor, controlIndicatorColor].compactMap({ $0 }) {
            if !Self.validColor(color) { return false }
        }
        if let buttonOrientation, !["horizontal", "vertical"].contains(buttonOrientation) { return false }
        if let iconMode, (!field.button && !field.adjustable) || !["fill", "fixed"].contains(iconMode) { return false }
        if let labelPosition, !["above", "below"].contains(labelPosition) { return false }
        if let labelName, labelName.utf16.count > 64 { return false }
        if let faderOpacity, !field.progress || !(0...100).contains(faderOpacity) { return false }
        if let textSize, !field.metadata || !["small", "normal", "large"].contains(textSize) { return false }
        if let textOrientation, !field.metadata || !["horizontal", "vertical"].contains(textOrientation) { return false }
        if reserveLines != nil && !field.metadata { return false }
        if let buttonHaptics, (!field.button && !field.adjustable && field != .artwork) ||
            !["off", "soft", "firm"].contains(buttonHaptics) { return false }
        if !field.adjustable && (controlColorMode != nil || controlFaceColor != nil || controlIndicatorColor != nil) { return false }
        if let controlColorMode, !["theme", "custom"].contains(controlColorMode) { return false }
        if let vAlign, !["start", "center", "end"].contains(vAlign) { return false }
        return true
    }

    static let keys: Set<String> = ["buttonColor", "buttonIconColor", "buttonOrientation", "iconMode", "labelName", "labelPosition", "showLabel", "faderOpacity", "textSize", "vAlign",
        "textOrientation", "reserveLines", "buttonHaptics", "controlColorMode", "controlFaceColor", "controlIndicatorColor"]
    func encode(into row: inout [String: Any]) {
        row["buttonColor"] = buttonColor
        row["buttonIconColor"] = buttonIconColor
        row["buttonOrientation"] = buttonOrientation
        row["iconMode"] = iconMode
        row["labelName"] = labelName
        row["labelPosition"] = labelPosition
        row["showLabel"] = showLabel
        row["faderOpacity"] = faderOpacity
        row["textSize"] = textSize
        row["textOrientation"] = textOrientation
        row["reserveLines"] = reserveLines
        row["buttonHaptics"] = buttonHaptics
        row["controlColorMode"] = controlColorMode
        row["controlFaceColor"] = controlFaceColor
        row["controlIndicatorColor"] = controlIndicatorColor
        row["vAlign"] = vAlign
    }
}
