# Plugin scripts call these bridge methods by their JavaScript-visible names.
-keepclassmembers,allowoptimization class tv.prism.sources.PluginService$* {
    @android.webkit.JavascriptInterface <methods>;
}

# Room instantiates this generated WorkManager database by reflection.
-keep class androidx.work.impl.WorkDatabase_Impl {
    public <init>();
}

# SnakeYAML's TypeDescription.<clinit> calls TypeDescription.class.getPackage().getName(),
# which throws NullPointerException if R8 repackages the class into the default package.
-keep class org.yaml.snakeyaml.** { *; }
# SnakeYAML's optional MethodProperty references desktop JDK java.beans.* (absent on Android);
# we only use SafeConstructor and SnakeYAML guards bean introspection at runtime.
-dontwarn java.beans.**
