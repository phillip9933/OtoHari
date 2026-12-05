package app.droppedneedle.mobile;

/** Native dispatch for the command names sent by the mobile PlaybackBridge. */
enum PlaybackCommand {
    TOGGLE("toggle"),
    SEEK("seek"),
    SKIP_TO("skipTo"),
    NEXT("next"),
    PREVIOUS("previous"),
    CLEAR("clear"),
    MOVE("move"),
    PRIORITIZE("prioritize"),
    REMOVE("remove"),
    CLEAR_UPCOMING("clearUpcoming"),
    SHUFFLE_UPCOMING("shuffleUpcoming"),
    RESTORE_PREVIOUS_QUEUE("restorePreviousQueue"),
    SET_PLAYING("setPlaying"),
    SET_AUTOPLAY("setAutoplay"),
    RETRY_AUTOPLAY("retryAutoplay"),
    CYCLE_REPEAT("cycleRepeat"),
    SET_SLEEP_MINUTES("setSleepMinutes"),
    SLEEP_AFTER_TRACK("sleepAfterTrack"),
    CANCEL_SLEEP_TIMER("cancelSleepTimer"),
    RETRY_LIBRARY_WINDOW("retryLibraryWindow"),
    UNKNOWN("");

    private final String wireName;

    PlaybackCommand(String wireName) { this.wireName = wireName; }

    static PlaybackCommand from(String name) {
        for (PlaybackCommand action : values())
            if (action.wireName.equals(name)) return action;
        return UNKNOWN;
    }
}
