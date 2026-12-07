# Klasy wołane z kodu natywnego po nazwie (JNI) muszą zachować nazwy.
-keep class pl.drpatroleum.protokolant.whisper.** { *; }
-keep class pl.drpatroleum.protokolant.llama.** { *; }
-keepclassmembers class * implements pl.drpatroleum.protokolant.whisper.WhisperProgress { *; }
-keepclassmembers class * implements pl.drpatroleum.protokolant.llama.LlamaProgress { *; }
