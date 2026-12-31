# hev-socks5-tunnel JNI registers natives on this exact class name.
-keep class hev.htproxy.TProxyService { *; }
-keep class com.kurd.vpn.** { *; }
# URnetwork SDK (gomobile): JNI registers natives on these names.
-keep class com.bringyour.sdk.** { *; }
-keep class go.** { *; }
