# ART rejected WeeklyPicks after R8 merged it with unrelated player code
# and reused a Compose register for a PastAnswer. Loading the service then
# failed even outside Discover. Keep this composable as a separate boundary
# in all minified listeners, including the Direct and Play phone variants.
-keep class app.otohari.listening.WeeklyPicksKt {
    static *** WeeklyPicks(...);
}
