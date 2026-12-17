package com.rudariflow.voice.text

/** Swiss spelling of Standard German: ss in place of ß. */
object SwissSpelling {
    fun apply(text: String): String = text.replace("ß", "ss").replace("ẞ", "SS")
}
