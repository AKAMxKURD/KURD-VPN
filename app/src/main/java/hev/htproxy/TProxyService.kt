package hev.htproxy

/**
 * JNI contract of hev-socks5-tunnel (MIT, heiher), official AAR 2.21.0.
 * The native library registers these methods on exactly this class name in
 * JNI_OnLoad, so it must not be renamed, and the methods are STATIC and
 * return Boolean in the current AAR (v2 declared them instance/void, which
 * threw UnsatisfiedLinkError and silently killed every tunnel).
 * The .so is downloaded at build time from the official GitHub release AAR.
 */
class TProxyService {
    companion object {
        @Volatile var loaded: Boolean = false
            private set
        @Volatile var loadError: String = ""
            private set

        init {
            try {
                System.loadLibrary("hev-socks5-tunnel")
                loaded = true
            } catch (t: Throwable) {
                loaded = false
                loadError = "${t.javaClass.simpleName}: ${t.message}"
            }
        }

        @JvmStatic external fun TProxyStartService(configPath: String, fd: Int): Boolean
        @JvmStatic external fun TProxyStopService(): Boolean
        @JvmStatic external fun TProxyIsRunning(): Boolean
        @JvmStatic external fun TProxyGetStats(): LongArray?
    }
}
