# Called from native code by name.
-keep class com.sultan.aiaagent.llama.LlamaBridge { native <methods>; }
-keep interface com.sultan.aiaagent.llama.TokenSink { *; }
-keepclassmembers class * implements com.sultan.aiaagent.llama.TokenSink { void onToken(byte[]); }
