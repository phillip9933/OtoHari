# Keep these component boundaries visible to the signed upgrade verifier.
# Their methods and the rest of the app can still be optimized.
-keep class app.otohari.phone.MainActivity
-keep class app.otohari.phone.PlayerWidget
-if class app.otohari.phone.DirectActivity
-keep class app.otohari.phone.DirectActivity

# Google Cast obtains this name from manifest metadata.
-keep,allowoptimization class app.droppedneedle.mobile.GoogleCastOptions {
    public <init>();
}
