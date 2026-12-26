package www.xdyl.hygge.com.appearance;

/**
 * Tiny Java entrypoint intentionally has no Kotlin stdlib calls.
 * The debug-only implementation is optimized together with the target APK,
 * avoiding stale Kotlin facade references when testing the R8-shrunk build.
 */
public final class AppearanceInstrumentation extends AppearanceDeviceChecks {
}
