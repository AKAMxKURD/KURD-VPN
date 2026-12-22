package hev.htproxy

/**
 * JNI contract of hev-socks5-tunnel (MIT, heiher). The native library registers
 * these methods on exactly this class name in JNI_OnLoad, so it must not be renamed.
 * The .so is downloaded at build time from the official GitHub release AAR by Gradle.
 */
class TProxyService {
    external fun TProxyStartService(configPath: String, fd: Int)
    external fun TProxyStopService()
    external fun TProxyGetStats(): LongArray?

    companion object {
        @Volatile var loaded: Boolean = false
            private set
        init {
            loaded = try { System.loadLibrary("hev-socks5-tunnel"); true }
                     catch (_: Throwable) { false }
        }
    }
}
