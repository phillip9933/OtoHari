# Media3 discovers this optional renderer by name. JNI calls the decoder by signature.
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { public <init>(...); }
-keepclassmembers,includedescriptorclasses class androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder {
    java.nio.ByteBuffer growOutputBuffer(androidx.media3.decoder.SimpleDecoderOutputBuffer, int);
}
