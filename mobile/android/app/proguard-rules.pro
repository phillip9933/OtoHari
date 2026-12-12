# Cast reads this fully qualified name from manifest metadata and creates it by reflection.
-keep,allowoptimization class app.droppedneedle.mobile.GoogleCastOptions {
    public <init>();
}

# Capacitor's consumer rules retain plugin classes and annotated bridge methods.
# Keep the FFmpeg JNI class name and exact argument types even in optimized builds.
-keepclassmembers,includedescriptorclasses class androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder {
    java.nio.ByteBuffer growOutputBuffer(androidx.media3.decoder.SimpleDecoderOutputBuffer, int);
}
