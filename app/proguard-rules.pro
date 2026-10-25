# Jarvis Mobile personal build
# Keep Android entry points; R8 can optimize the remaining implementation.
-keep class io.jarvis.mobile.MainActivity { *; }
-keep class io.jarvis.mobile.accessibility.JarvisAccessibilityService { *; }
