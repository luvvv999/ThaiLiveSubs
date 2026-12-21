package com.example.thaisubs

object Whisper {
    init { System.loadLibrary("thaiwhisper") }
    external fun nativeLoad(path: String): Long
    external fun nativeRun(ctx: Long, audio: FloatArray, threads: Int): ByteArray
    external fun nativeFree(ctx: Long)
}
