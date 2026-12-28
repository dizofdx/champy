# The gomobile AAR ships its own consumer rules; these are the same, restated in case
# the local-AAR path ever stops applying them.
-keep class go.** { *; }
-keep class libv2ray.** { *; }
-keep class chumpycore.** { *; }

# The subscription logos' SVG renderer; it reads its own classes reflectively.
-keep class com.caverock.androidsvg.** { *; }

# App widgets, Quick Settings tile, VPN service, trampoline activity, and network auto-switch.
-keep public class slop.miho.chumpy.widget.OrbWidget { *; }
-keep public class slop.miho.chumpy.widget.CompactWidget { *; }
-keep public class slop.miho.chumpy.widget.StripWidget { *; }
-keep public class slop.miho.chumpy.widget.ExpandedWidget { *; }
-keep public class slop.miho.chumpy.widget.BaseInfoWidget { *; }
-keep public class slop.miho.chumpy.widget.ChumpyWidgets { *; }
-keep public class slop.miho.chumpy.widget.WidgetActionActivity { *; }
-keep public class slop.miho.chumpy.widget.WidgetTelemetryStore { *; }
-keep public class slop.miho.chumpy.widget.WidgetTelemetry { *; }
-keep public class slop.miho.chumpy.widget.WidgetSnapshot { *; }
-keep public class slop.miho.chumpy.core.QuickTileService { *; }
-keep public class slop.miho.chumpy.core.ChumpyVpnService { *; }
-keep public class slop.miho.chumpy.core.NetworkAutoSwitch { *; }
-keep public class slop.miho.chumpy.core.CoreConfigFile { *; }
-keep public class slop.miho.chumpy.data.SettingsStore { *; }
-keep public class slop.miho.chumpy.data.ConnectionStore { *; }

# Room entities and database schema classes.
-keep class slop.miho.chumpy.db.** { *; }
