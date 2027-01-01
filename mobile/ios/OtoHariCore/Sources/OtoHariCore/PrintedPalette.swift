extension Palette {
    /// Only the album track list changes stock. Check every ink used by its
    /// rows, including the currently playing accent and secondary metadata.
    package var printedPaper: Int {
        let isDark = dark
        let tint = isDark ? text : canvas
        let weight = isDark ? 8 : 12
        for amount in stride(from: weight, through: 1, by: -1) {
            var paper = 0
            for shift in [0, 8, 16] {
                let base = (surface >> shift) & 255
                let target = (tint >> shift) & 255
                let value = (base * (100 - amount) + target * amount + 50) / 100
                paper |= value << shift
            }
            let candidate = Palette(paper, paper, text, muted, accent)
            if candidate.dark == isDark && candidate.readable { return paper }
        }
        return surface
    }
}
